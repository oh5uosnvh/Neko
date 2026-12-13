package io.nekohasekai.sagernet.bg

import android.os.Build
import android.os.SystemClock
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import androidx.annotation.MainThread
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.ktx.Logs
import io.nekohasekai.sagernet.utils.Commandline
import kotlinx.coroutines.*
import libcore.Libcore
import java.io.File
import java.io.IOException
import java.io.InputStream
import kotlin.concurrent.thread

class GuardedProcessPool(private val onFatal: suspend (IOException) -> Unit) : CoroutineScope {
    companion object {
        private val androidProcessPid = Regex("^Process\\[pid=([1-9][0-9]*)(?=[, \\]])")
        private val legacyPid by lazy {
            Class.forName("java.lang.ProcessManager\$ProcessImpl").getDeclaredField("pid")
                .apply { isAccessible = true }
        }
    }

    private inner class Guard(
        private val cmd: List<String>,
        private val env: Map<String, String> = mapOf()
    ) {
        private lateinit var process: Process
        private var exit = CompletableDeferred<Int>()

        private fun streamLogger(input: InputStream, logger: (String) -> Unit) = try {
            input.bufferedReader().forEachLine(logger)
        } catch (_: IOException) {
        }    // ignore

        fun start() {
            process = ProcessBuilder(cmd).directory(SagerNet.application.noBackupFilesDir).apply {
                environment().putAll(env)
            }.start()
            val child = process
            val exited = CompletableDeferred<Int>()
            exit = exited
            thread(name = "wait-${File(cmd.first()).nameWithoutExtension}", isDaemon = true) {
                try { exited.complete(child.waitFor()) }
                catch (e: Exception) { exited.completeExceptionally(e) }
            }
        }

        /** Terminates an already-started process immediately if the pool closed mid-start. */
        fun destroyImmediately() {
            if (!::process.isInitialized) return
            val child = process
            runCatching {
                synchronized(child) {
                    // Android's Process.destroyForcibly can delegate to SIGTERM.
                    // Query only this Process, and do not signal it once reaped.
                    val running = try { child.exitValue(); false }
                        catch (_: IllegalThreadStateException) { true }
                    if (!running) return
                    val pid = androidProcessPid.find(child.toString())?.groupValues?.get(1)?.toIntOrNull()
                        ?: if (Build.VERSION.SDK_INT < 24) legacyPid.get(child) as Int else null
                    if (pid == null) {
                        if (Build.VERSION.SDK_INT >= 26) child.destroyForcibly() else child.destroy()
                    } else {
                        try { Os.kill(pid, OsConstants.SIGKILL) }
                        catch (e: ErrnoException) { if (e.errno != OsConstants.ESRCH) throw e }
                    }
                }
            }.onFailure { Logs.w(it) }
        }

        @DelicateCoroutinesApi
        suspend fun looper(onRestartCallback: (suspend () -> Unit)?) {
            var running = true
            val cmdName = File(cmd.first()).nameWithoutExtension
            try {
                while (true) {
                    val exited = exit
                    val child = process
                    thread(name = "stderr-$cmdName", isDaemon = true) {
                        streamLogger(child.errorStream) { Libcore.nekoLogPrintln("[$cmdName] $it") }
                    }
                    thread(name = "stdout-$cmdName", isDaemon = true) {
                        streamLogger(child.inputStream) { Libcore.nekoLogPrintln("[$cmdName] $it") }
                    }
                    // Reaping is started with the child and is independent of log EOF.
                    val startTime = SystemClock.elapsedRealtime()
                    val exitCode = exited.await()
                    running = false
                    when {
                        SystemClock.elapsedRealtime() - startTime < 1000 -> throw IOException(
                            "$cmdName exits too fast (exit code: $exitCode)"
                        )

                        exitCode == 128 + OsConstants.SIGKILL -> Logs.w("$cmdName was killed")
                        else -> Logs.w(IOException("$cmdName unexpectedly exits with code $exitCode"))
                    }
                    Logs.i("restart process: ${Commandline.toString(cmd)} (last exit code: $exitCode)")
                    start()
                    running = true
                    onRestartCallback?.invoke()
                }
            } catch (e: IOException) {
                Logs.w("error occurred. stop guard: ${Commandline.toString(cmd)}")
                GlobalScope.launch(Dispatchers.Main) { onFatal(e) }
            } finally {
                if (running) withContext(NonCancellable) {
                    destroyImmediately()
                    if (withTimeoutOrNull(2000) { exit.await() } == null) {
                        cleanupFailure = IOException("Plugin process did not exit after forced termination")
                    }
                }
            }
        }
    }

    override val coroutineContext = Dispatchers.Main.immediate + Job()
    private val stateLock = Any()
    @Volatile
    private var isClosed = false
    @Volatile
    private var cleanupFailure: IOException? = null
    @Volatile
    var processCount = 0

    /**
     * Spawns and supervises an external plugin process unless this pool has already been
     * closed or cancelled. Thread-safe against concurrent [close] calls from test cancellation.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun start(
        cmd: List<String>,
        env: MutableMap<String, String> = mutableMapOf(),
        onRestartCallback: (suspend () -> Unit)? = null
    ) {
        synchronized(stateLock) {
            if (isClosed || !isActive) return
        }
        Logs.i("start process: ${Commandline.toString(cmd)}")
        val guard = Guard(cmd, env)
        guard.start() // if start fails, IOException will be thrown directly
        val launched = synchronized(stateLock) {
            if (isClosed || !isActive) {
                false
            } else {
                // The process is already running. Let its guard enter cleanup
                // even if the pool is cancelled before this dispatch runs.
                launch(start = CoroutineStart.ATOMIC) { guard.looper(onRestartCallback) }
                processCount += 1
                true
            }
        }
        if (!launched) {
            // Pool closed concurrently with ProcessBuilder.start(): kill immediately to avoid orphans.
            guard.destroyImmediately()
        }
    }

    private fun stop(): Job {
        synchronized(stateLock) {
            isClosed = true
            cancel()
        }
        return coroutineContext[Job]!!
    }

    /** Marks the pool closed, cancels all supervisor coroutines, and joins cleanup on [scope]. */
    fun close(scope: CoroutineScope) {
        val job = stop()
        scope.launch { job.join() }
    }

    suspend fun closeAndJoin() {
        stop().join()
        cleanupFailure?.let { throw it }
    }
}
