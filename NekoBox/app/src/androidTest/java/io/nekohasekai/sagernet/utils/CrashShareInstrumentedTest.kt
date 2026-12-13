package io.nekohasekai.sagernet.utils

import android.Manifest.permission.POST_NOTIFICATIONS
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.nekohasekai.sagernet.BuildConfig
import io.nekohasekai.sagernet.ui.MainActivity
import java.io.File
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CrashShareInstrumentedTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext

    @Before fun requireDebugApi35Emulator() {
        assumeTrue("Requires a disposable API 35 emulator and debug APK",
            BuildConfig.DEBUG && Build.VERSION.SDK_INT == 35 &&
                (Build.HARDWARE == "ranchu" || Build.HARDWARE == "goldfish"))
    }

    @Test fun privateJavaReportUsesScopedReadOnlySend() {
        val authority = "${context.packageName}.crash-files"
        val provider = checkNotNull(context.packageManager.resolveContentProvider(authority, 0))
        assertEquals(context.packageName, provider.packageName)
        assertEquals("${context.packageName}:crash_report", provider.processName)
        assertFalse(provider.exported)
        assertTrue(provider.grantUriPermissions)

        val name = CrashReports.recordJavaCrash(context, context.packageName, Thread.currentThread(),
            RuntimeException(FAKE_SECRET, IllegalStateException("cause-$FAKE_SECRET")))
        try {
            val chooser = checkNotNull(CrashReports.shareIntent(context, name))
            assertEquals(Intent.ACTION_CHOOSER, chooser.action)
            val send = checkNotNull(chooser.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java))
            assertEquals(Intent.ACTION_SEND, send.action)
            assertEquals("text/x-log", send.type)
            assertNull("No preselected recipient", send.component)
            assertNull("No preselected recipient package", send.`package`)
            val uri = checkNotNull(send.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java))
            assertEquals("content", uri.scheme)
            assertEquals(authority, uri.authority)
            assertEquals(name, uri.lastPathSegment)
            for (intent in listOf(chooser, send)) {
                assertReadOnlyGrant(intent)
                val clip = checkNotNull(intent.clipData)
                assertEquals(1, clip.itemCount)
                assertEquals(uri, clip.getItemAt(0).uri)
            }
            val report = checkNotNull(context.contentResolver.openInputStream(uri)).bufferedReader()
                .use { it.readText() }
            assertTrue(report.lineSequence().any { it == "process=${context.packageName}" })
            assertTrue(report.lineSequence().any { it == "kind=java" })
            assertTrue(report.contains("java.lang.RuntimeException"))
            assertTrue(report.contains("java.lang.IllegalStateException"))
            assertFalse("Exception messages must not be shared", report.contains(FAKE_SECRET))
            assertNull(CrashReports.shareIntent(context, "../$name"))
            assertNull(CrashReports.shareIntent(context, "crash-1-0-java.log"))
            val source = File(context.noBackupFilesDir, "crash-reports/$name")
            assertTrue("Attachment must match the private source", report == source.readText())
            assertOutsideProvider(authority, source)
            val sibling = File.createTempFile("crash-share-unrelated-", ".txt", context.cacheDir)
            try {
                assertOutsideProvider(authority, sibling)
            } finally {
                sibling.delete()
            }
        } finally {
            File(context.noBackupFilesDir, "crash-reports/$name").delete()
            File(context.cacheDir, "crash-share/$name").delete()
        }
    }

    @Test fun normalLaunchLeavesUnacknowledgedHistoricalReportAlone() {
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, POST_NOTIFICATIONS)
        val timestamp = System.currentTimeMillis() - 86_400_000L
        val dir = File(context.noBackupFilesDir, "crash-reports").apply { mkdirs() }
        val fixture = File(dir, "crash-$timestamp-1-native.log")
        val shown = File(dir, "${fixture.name}.shown")
        val body = "NekoPro older build\ntimeEpochMs=$timestamp\nsdk=35\n" +
            "process=${context.packageName}\nkind=native\nstatus=6\nimportance=100\n"
        assertTrue(fixture.createNewFile())
        try {
            fixture.writeText(body)
            assertNull("Historical summaries are for manual export only", CrashReports.shareIntent(context, fixture.name))
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                awaitFocus(scenario)
                // Old code dispatched history recovery to IO on resume; observe beyond that window.
                repeat(12) {
                    assertEquals(Lifecycle.State.RESUMED, scenario.state)
                    scenario.onActivity { assertTrue("MainActivity lost foreground", it.hasWindowFocus()) }
                    assertFalse("Startup acknowledged historical report", shown.exists())
                    SystemClock.sleep(250)
                }
            }
            assertTrue("Startup must preserve old report bytes", fixture.readText() == body)
        } finally {
            shown.delete()
            fixture.delete()
        }
    }

    @Test fun recentTestExitIsShareableFromNoticeButHistoricalAndUnrelatedExitsStayQuiet() {
        val dir = File(context.noBackupFilesDir, "crash-reports").apply { mkdirs() }
        val now = System.currentTimeMillis()
        fun fixture(time: Long, pid: Int, extra: String) = File(dir, "crash-$time-$pid-native.log").apply {
            writeText("NekoPro test\ntimeEpochMs=$time\nsdk=35\nprocess=${context.packageName}\nkind=native\n$extra")
        }
        val recent = fixture(now - 1_000, 401, "duringLatencyTest=TCP\n")
        val unrelated = fixture(now, 402, "status=6\n")
        val old = fixture(now - 3_600_000, 403, "duringLatencyTest=URL\n")
        try {
            assertNull(CrashReports.shareIntent(context, recent.name))
            assertNull(CrashReports.shareIntent(context, unrelated.name, fromLatencyNotice = true))
            assertNull(CrashReports.shareIntent(context, old.name, fromLatencyNotice = true))
            assertEquals(recent.name, CrashReports.pendingLatencyExit(context))
            assertEquals(Intent.ACTION_CHOOSER, CrashReports.shareIntent(context, recent.name, fromLatencyNotice = true)?.action)
            CrashReports.acknowledge(context, recent.name)
            assertNull(CrashReports.pendingLatencyExit(context))
            assertTrue(recent.isFile)
        } finally {
            for (file in listOf(recent, unrelated, old)) {
                file.delete()
                File(dir, "${file.name}.shown").delete()
                File(context.cacheDir, "crash-share/${file.name}").delete()
            }
        }
    }

    private fun assertReadOnlyGrant(intent: Intent) {
        assertTrue(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        val disallowed = Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
        assertEquals(0, intent.flags and disallowed)
    }

    private fun assertOutsideProvider(authority: String, file: File) {
        try {
            FileProvider.getUriForFile(context, authority, file)
            fail("Crash FileProvider exposes a file outside its staging directory")
        } catch (_: IllegalArgumentException) {
            // Not below a configured path.
        }
    }

    private fun awaitFocus(scenario: ActivityScenario<MainActivity>) {
        val deadline = SystemClock.elapsedRealtime() + 10_000
        do {
            var focused = false
            scenario.onActivity { focused = it.hasWindowFocus() }
            if (focused && scenario.state == Lifecycle.State.RESUMED) return
            SystemClock.sleep(100)
        } while (SystemClock.elapsedRealtime() < deadline)
        fail("MainActivity did not become resumed and focused")
    }

    private companion object {
        const val FAKE_SECRET = "synthetic-crash-share-secret.invalid"
    }
}
