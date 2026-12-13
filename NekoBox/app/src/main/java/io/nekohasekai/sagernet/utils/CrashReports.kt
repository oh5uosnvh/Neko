package io.nekohasekai.sagernet.utils

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Process
import android.util.AtomicFile
import androidx.annotation.RequiresApi
import androidx.core.content.FileProvider
import io.nekohasekai.sagernet.BuildConfig
import io.nekohasekai.sagernet.R
import java.io.File
import java.io.IOException

class CrashReportFileProvider : FileProvider()

internal object CrashReports {
    private const val HISTORY = 12
    private const val CRASH_DIR = "crash-reports"
    private const val SHARE_DIR = "crash-share"
    private const val SHARE_MAX_AGE_MS = 7 * 24 * 60 * 60 * 1000L
    @Volatile private var activeLatencySummary: String? = null

    // A short allowlisted marker, never a node name, URL, resolver or payload.
    fun setLatencyDiagnostic(context: Context, tcp: Boolean?) {
        val marker = when (tcp) {
            true -> "neko.latency.v1.tcp"
            false -> "neko.latency.v1.url"
            null -> null
        }
        activeLatencySummary = marker
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) runCatching {
            val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            manager.setProcessStateSummary(marker?.encodeToByteArray())
        }
    }

    fun recordJavaCrash(context: Context, process: String, thread: Thread, error: Throwable): String {
        val now = System.currentTimeMillis()
        val report = header(now, process) + "kind=java\n" + latencyLine(activeLatencySummary) +
            "threadId=${thread.id}\n" + CrashTrace.format(error)
        val name = "crash-$now-${Process.myPid()}-java.log"
        write(context, name, report)
        return name
    }

    @Synchronized
    fun collectSystemCrashes(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) runCatching { collectExitHistory(context) }
        val ordered = reports(context)
        val newestUi = ordered.firstOrNull { isUiReport(context, it) }
        CrashReportSelection.excess(ordered, HISTORY, newestUi).forEach {
            AtomicFile(it).delete()
            shownMarker(it).delete()
        }
    }

    fun latest(context: Context): File? = reports(context).firstOrNull()

    @Synchronized
    fun shareIntent(context: Context, name: String, fromLatencyNotice: Boolean = false): Intent? {
        val id = CrashReportSelection.parse(name) ?: return null
        val report = reportNamed(context, name)?.takeIf { isUiReport(context, it) } ?: return null
        if (fromLatencyNotice) {
            // 只放行带 duringLatencyTest 标记的最近崩溃；无标记的无关退出保持静默
            if (!CrashReportSelection.isRecent(id, System.currentTimeMillis())) return null
            if (id.kind != "java" && id.kind != "native") return null
            if (!hasLatencyContext(report)) return null
        } else if (id.kind != "java") return null
        return runCatching {
            val shareDir = File(context.cacheDir, SHARE_DIR)
            shareDir.mkdirs()
            val cutoff = System.currentTimeMillis() - SHARE_MAX_AGE_MS
            shareDir.listFiles()?.filter { it.lastModified() < cutoff }?.forEach { it.delete() }
            val shared = report.copyTo(File(shareDir, name), overwrite = true)
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.crash-files", shared)
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/x-log"
                putExtra(Intent.EXTRA_STREAM, uri)
                clipData = ClipData.newRawUri(name, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            Intent.createChooser(send, context.getString(R.string.abc_shareactionprovider_share_with))
        }.getOrNull()
    }

    fun exportTo(context: Context, name: String, destination: Uri): Boolean {
        return try {
            val report = reportNamed(context, name) ?: return false
            report.inputStream().use { input ->
                val output = context.contentResolver.openOutputStream(destination) ?: return false
                output.use { input.copyTo(it) }
            }
            true
        } catch (_: IOException) {
            false
        } catch (_: SecurityException) {
            false
        } catch (_: IllegalArgumentException) {
            false
        }
    }

    private fun reportNamed(context: Context, name: String): File? = CrashReportSelection.parse(name)?.let {
        File(directory(context), it.name).takeIf(File::isFile)
    }

    private fun shownMarker(report: File) = File(report.parentFile, "${report.name}.shown")

    private fun latencyLine(summary: String?) = CrashReportSelection.latencyMethod(summary)
        ?.let { "duringLatencyTest=$it\n" }.orEmpty()

    private fun hasLatencyContext(report: File) = runCatching {
        report.bufferedReader().use { lines ->
            repeat(5) { lines.readLine() }
            lines.readLine() in setOf("duringLatencyTest=TCP", "duringLatencyTest=URL")
        }
    }.getOrDefault(false)

    @Synchronized
    fun pendingLatencyExit(context: Context): String? {
        collectSystemCrashes(context)
        val now = System.currentTimeMillis()
        return reports(context).firstOrNull { report ->
            val id = CrashReportSelection.parse(report.name) ?: return@firstOrNull false
            CrashReportSelection.isRecent(id, now) && !shownMarker(report).exists() &&
                isUiReport(context, report) && hasLatencyContext(report)  // 须发生在延迟测试期间
        }?.name
    }

    fun acknowledge(context: Context, name: String) {
        reportNamed(context, name)?.let { runCatching { shownMarker(it).createNewFile() } }
    }

    private fun isUiReport(context: Context, report: File) = reportProcess(report) == context.packageName

    private fun reportProcess(report: File): String? = try {
        // Older reports use the same four-line header. Do not consult settings or exception text.
        report.bufferedReader().use {
            repeat(3) { _ -> it.readLine() }
            it.readLine()?.takeIf { line -> line.startsWith("process=") }?.removePrefix("process=")
        }
    } catch (_: IOException) {
        null
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun collectExitHistory(context: Context) {
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val exits = manager.getHistoricalProcessExitReasons(context.packageName, 0, HISTORY)
        val existing = reports(context)
        val reportNames = existing.mapTo(HashSet()) { it.name }
        val javaReports = existing.mapNotNull { file ->
            CrashReportSelection.parse(file.name)?.takeIf { it.kind == "java" }?.let { id ->
                reportProcess(file)?.let { id to it }
            }
        }
        for (exit in exits) {
            val process = exit.processName
            if (process == "${context.packageName}:crash_report" || process == "${context.packageName}:phoenix") continue
            val kind = when (exit.reason) {
                ApplicationExitInfo.REASON_CRASH -> "java-system"
                ApplicationExitInfo.REASON_CRASH_NATIVE -> "native"
                ApplicationExitInfo.REASON_ANR -> "anr"
                ApplicationExitInfo.REASON_LOW_MEMORY -> if (process == context.packageName) "low-memory" else continue
                // Android can report even LMK as SIGKILL on some devices; signal alone does not identify the cause.
                ApplicationExitInfo.REASON_SIGNALED -> if (process == context.packageName) "signal" else continue
                else -> continue
            }
            // Phoenix and the Java handler itself can terminate the already-recorded process with SIGKILL.
            if (CrashReportSelection.isRedundantJavaExit(kind, exit.status, process, exit.pid, exit.timestamp, javaReports)) continue
            val name = "crash-${exit.timestamp}-${exit.pid}-$kind.log"
            // Match by event, not only timestamp: Android may publish older records after newer ones.
            if (!reportNames.add(name)) continue
            val tombstone = if (kind == "native") {
                runCatching {
                    exit.traceInputStream?.use(NativeCrashTrace::format)
                        ?: "Android did not supply a native tombstone"
                }.getOrDefault("Android tombstone unreadable")
            } else null
            val text = header(exit.timestamp, process) +
                "kind=$kind\n" + latencyLine(exit.processStateSummary?.decodeToString()) +
                "androidExitReason=${exit.reason}\nstatus=${exit.status}\nimportance=${exit.importance}\n" +
                "pssKiB=${exit.pss}\nrssKiB=${exit.rss}\n" +
                if (tombstone != null) "\n--- Native Tombstone ---\n$tombstone\n" else ""
            write(context, name, text)
        }
    }

    private fun directory(context: Context) = File(context.noBackupFilesDir, CRASH_DIR)

    private fun reports(context: Context): List<File> = directory(context).listFiles().orEmpty()
        .mapNotNull { file ->
            CrashReportSelection.parse(file.name)?.takeIf { file.isFile }?.let { it to file }
        }.sortedWith(compareByDescending<Pair<CrashReportSelection.Id, File>> { it.first.timestamp }
            .thenByDescending { it.first.name }).map { it.second }

    private fun header(timestamp: Long, process: String) =
        "NekoPro ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})\n" +
            "timeEpochMs=$timestamp\nsdk=${Build.VERSION.SDK_INT}\nprocess=$process\n"

    private fun write(context: Context, name: String, text: String) {
        val directory = directory(context)
        if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) {
            throw IOException("Crash report directory unavailable")
        }
        val target = File(directory, name)
        val file = AtomicFile(target)
        val output = file.startWrite()
        try {
            output.write(text.toByteArray(Charsets.UTF_8))
            file.finishWrite(output)
        } catch (error: Throwable) {
            file.failWrite(output)
            throw error
        }
        // AtomicFile.finishWrite can log a rename failure without throwing it.
        if (!target.isFile) throw IOException("Crash report was not finalized")
    }
}
