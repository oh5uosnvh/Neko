package io.nekohasekai.sagernet.utils

import org.junit.Assert.*
import org.junit.Test

class CrashReportSelectionTest {
    @Test fun notificationCannotNameAnyFileOutsideTheReportSet() {
        assertNotNull(CrashReportSelection.parse("crash-14502-27-java.log"))
        assertNotNull(CrashReportSelection.parse("crash-14502-27-java-system.log"))
        assertNotNull(CrashReportSelection.parse("crash-14502-27-native.log"))
        assertNotNull(CrashReportSelection.parse("crash-14502-27-anr.log"))
        assertEquals("low-memory", CrashReportSelection.parse("crash-14502-27-low-memory.log")?.kind)
        for (invalid in listOf("../crash-14502-27-java.log", "/crash-14502-27-java.log",
            "crash-14502-27-java.log.new", "crash-14502-27-java.log.shown", "crash-1-999999999999-java.log")) {
            assertNull(invalid, CrashReportSelection.parse(invalid))
        }
    }

    @Test fun pruningKeepsTheNewestUiReportEvenAfterMultipleVpnCrashes() {
        val ordered = listOf("vpn-newest", "vpn-2", "vpn-3", "ui-latest", "ui-older")
        assertEquals(listOf("vpn-3", "ui-older"), CrashReportSelection.excess(ordered, 3, "ui-latest"))
        assertEquals(listOf("ui-latest", "ui-older"), CrashReportSelection.excess(ordered, 3, null))
    }

    @Test fun onlyKnownLatencyMarkersAndRecentExitTimesQualify() {
        assertEquals("TCP", CrashReportSelection.latencyMethod("neko.latency.v1.tcp"))
        assertEquals("URL", CrashReportSelection.latencyMethod("neko.latency.v1.url"))
        assertNull(CrashReportSelection.latencyMethod("https://example.test"))
        val event = CrashReportSelection.parse("crash-1000000-27-signal.log")!!
        assertTrue(CrashReportSelection.isRecent(event, 1_100_000))
        assertFalse(CrashReportSelection.isRecent(event, 1_900_001))
        assertFalse(CrashReportSelection.isRecent(event, 900_000))
    }

    @Test fun synchronousJavaReportWinsOverCorrespondingExitHistoryOnly() {
        val now = 145_002L
        val java = CrashReportSelection.parse("crash-$now-27-java.log")!!
        val process = "io.app"
        val reports = listOf(java to process)
        fun redundant(kind: String, status: Int = 0, name: String = process, pid: Int = 27,
                      time: Long = now + 2_000) =
            CrashReportSelection.isRedundantJavaExit(kind, status, name, pid, time, reports)
        assertTrue(redundant("java-system"))
        assertTrue(redundant("signal", status = 9))
        assertFalse(redundant("signal", status = 11))
        assertFalse(redundant("native"))
        assertFalse(redundant("low-memory"))
        assertFalse(redundant("java-system", name = "io.app:bg"))
        assertFalse(redundant("java-system", pid = 28))
        assertFalse(redundant("signal", status = 9, time = now + 60_001))
        assertFalse(CrashReportSelection.isRedundantJavaExit("signal", 9, process, 27, now, emptyList()))
        assertEquals("signal", CrashReportSelection.parse("crash-$now-27-signal.log")?.kind)
    }
}
