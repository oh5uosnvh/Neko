package io.nekohasekai.sagernet.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PageTransitionTimingTest {
    @Test fun acceptsEverySupportedDurationAndMapsZeroToTheMinimum() {
        for (ms in 300..1000 step 25) {
            assertEquals(ms, PageTransitionTiming.parse("  $ms "))
        }
        assertEquals(300, PageTransitionTiming.parse("0"))
        for (invalid in listOf("", "-25", "1001", "1025", "1", "275", "300.5", "350 ms", "2147483650")) {
            assertNull(invalid, PageTransitionTiming.parse(invalid))
        }
    }

    @Test fun migratesZeroAndLegacyDurationsWithoutResettingValidChoices() {
        assertEquals(300, PageTransitionTiming.durationMs(0) { error("Do not read legacy") })
        assertEquals(1000, PageTransitionTiming.durationMs(1000) { error("Do not read legacy") })
        assertEquals(375, PageTransitionTiming.durationMs(null) { null })
        assertEquals(300, PageTransitionTiming.durationMs(275) { error("Do not read legacy") })
        assertEquals(375, PageTransitionTiming.durationMs(1025) { "NaN" })
        assertEquals(300, PageTransitionTiming.durationMs(null) { "1.0" })
        assertEquals(300, PageTransitionTiming.durationMs(null) { "5.5" })
        assertEquals(350, PageTransitionTiming.durationMs(null) { "10.0" })
    }

    @Test fun platformMotionSettingOverrideDoesNotChangeTheSavedDuration() {
        assertEquals(0, PageTransitionTiming.enabledDurationMs(1000, platformEnabled = false))
        assertEquals(0, PageTransitionTiming.enabledDurationMs(0, platformEnabled = true))
        assertEquals(1000, PageTransitionTiming.enabledDurationMs(1000, platformEnabled = true))
    }
}
