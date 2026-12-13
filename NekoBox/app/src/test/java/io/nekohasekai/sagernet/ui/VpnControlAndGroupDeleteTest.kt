package io.nekohasekai.sagernet.ui

import io.nekohasekai.sagernet.database.groupAfterRemoval
import io.nekohasekai.sagernet.widget.formatVpnRate
import io.nekohasekai.sagernet.widget.vpnLatencyBand
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class VpnControlAndGroupDeleteTest {
    @Test fun ratesTruncateToThreeDigitsAndSwitchUnitsAtExactMultiples() {
        val samples = listOf(
            null to "-- kB/s", -1L to "0 kB/s", 0L to "0 kB/s",
            9L to "0 kB/s", 850L to "0.85 kB/s", 9_429L to "9.42 kB/s", 9_999L to "9.99 kB/s",
            10_099L to "10 kB/s", 42_699L to "42.6 kB/s", 99_999L to "99.9 kB/s",
            100_999L to "100 kB/s", 128_400L to "128 kB/s", 999_900L to "999 kB/s",
            999_999L to "999 kB/s", 1_000_000L to "1 MB/s", 1_250_000L to "1.25 MB/s",
            12_500_000L to "12.5 MB/s", 999_999L to "999 kB/s", 2_500_000_000L to "2.5 GB/s",
            Long.MAX_VALUE to "9.22 EB/s",
        )
        for ((bytes, expected) in samples) {
            assertEquals("$bytes B/s", expected, formatVpnRate(bytes, Locale.US).toString())
        }
        assertEquals("1,25 MB/s", formatVpnRate(1_250_000L, Locale.FRANCE).toString())
    }

    @Test fun delayThresholdsMatchTheControlBarDesign() {
        assertEquals(listOf(0, 0, 1, 1, 2, 2, 3),
            listOf(null, -1, 0, 300, 301, 800, 801).map(::vpnLatencyBand))
    }

    @Test fun deletionUsesVisibleOrderAndPreservesAnUnaffectedSelection() {
        val groups = listOf(23L, 11L, 75L)
        assertEquals(23L, groupAfterRemoval(groups, 11L, 11L))
        assertEquals(11L, groupAfterRemoval(groups, 23L, 23L))
        assertEquals(75L, groupAfterRemoval(groups, 11L, 75L))
        assertEquals(null, groupAfterRemoval(listOf(11L), 11L, 11L))
    }
}
