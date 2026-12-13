package io.nekohasekai.sagernet.ktx

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.PrintStream

class LogsTest {
    @Test
    fun everyLevelRetainsDiagnosticsWithoutAndroidGoLibrary() {
        val original = System.err
        val bytes = ByteArrayOutputStream()
        val capture = PrintStream(bytes, true, "UTF-8")
        try {
            System.setErr(capture)
            val failure = IllegalArgumentException("fixture-error")
            Logs.d("debug")
            Logs.d("debug-exception", failure)
            Logs.i("info")
            Logs.i("info-exception", failure)
            Logs.w("warning")
            Logs.w("warning-exception", failure)
            Logs.w(failure)
            Logs.e("error")
            Logs.e("error-exception", failure)
            Logs.e(failure)
        } finally {
            System.setErr(original)
            capture.close()
        }
        val output = bytes.toString("UTF-8")
        for (level in listOf("Debug", "Info", "Warning", "Error")) {
            assertTrue(output, output.contains("[$level] [LogsTest]"))
        }
        for (message in listOf("debug", "debug-exception", "info", "info-exception",
            "warning", "warning-exception", "error", "error-exception", "fixture-error")) {
            assertTrue(output, output.contains(message))
        }
    }
}
