package io.nekohasekai.sagernet.utils

import org.junit.Assert.*
import org.junit.Test

class CrashTraceTest {
    @Test fun includesCauseAndStackWithoutExceptionMessages() {
        val cause = IllegalStateException("private token")
        val error = IllegalArgumentException("subscription URL", cause).apply {
            stackTrace = arrayOf(StackTraceElement("Probe", "fail", "Probe.kt", 17))
        }
        val report = CrashTrace.format(error)
        assertTrue(report.contains("Probe.fail(Probe.kt:17)"))
        assertTrue(report.contains("Caused by: java.lang.IllegalStateException"))
        assertFalse(report.contains("private token"))
        assertFalse(report.contains("subscription URL"))
    }

    @Test fun capsStackSizeAndTerminatesOnCauseCycles() {
        val first = IllegalStateException().apply {
            stackTrace = Array(200) { StackTraceElement("Probe", "fail", "Probe.kt", it) }
        }
        val second = RuntimeException(first)
        first.initCause(second)
        val report = CrashTrace.format(first)
        assertEquals(96, report.lineSequence().count { it.contains("Probe.fail") })
        assertEquals(1, report.lineSequence().count { it.startsWith("Caused by:") })
    }
}
