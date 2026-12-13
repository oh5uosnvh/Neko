package io.nekohasekai.sagernet.bg

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GuardedProcessPoolInstrumentedTest {
    @Test fun stopKillsTermIgnoringPluginWithoutWaitingForInheritedLogPipes() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = File(context.cacheDir, "plugin-stop-${SystemClock.elapsedRealtimeNanos()}").apply { mkdirs() }
        val ready = File(dir, "ready")
        val child = File(dir, "child")
        val parent = File(dir, "parent")
        var fatal = false
        val pool = GuardedProcessPool { fatal = true }
        try {
            withContext(Dispatchers.Main) {
                pool.start(listOf("/system/bin/sh", "-c",
                    "trap '' TERM; echo \u0024\u0024 > '${parent.path}'; sleep 30 & echo \u0024! > '${child.path}'; echo ready > '${ready.path}'; wait"))
            }
            withTimeout(5000) { while (!ready.exists()) delay(10) }
            val started = SystemClock.elapsedRealtime()
            withTimeout(5000) { pool.closeAndJoin() }
            assertTrue("Plugin shutdown kept the old one-second grace period",
                SystemClock.elapsedRealtime() - started < 900)
            assertFalse("Explicit close must not report a fatal plugin exit", fatal)
        } finally {
            pool.closeAndJoin()
            for (file in listOf(child, parent)) {
                file.takeIf { it.isFile }?.readText()?.trim()?.toIntOrNull()?.let { pid ->
                    ProcessBuilder("/system/bin/kill", "-9", pid.toString()).start().waitFor()
                }
            }
            dir.deleteRecursively()
        }
    }
}
