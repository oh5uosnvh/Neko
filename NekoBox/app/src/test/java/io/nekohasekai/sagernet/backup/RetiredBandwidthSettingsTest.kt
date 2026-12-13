package io.nekohasekai.sagernet.backup

import org.junit.Assert.assertEquals
import org.junit.Test

class RetiredBandwidthSettingsTest {
    @Test
    fun onlyHistoricalBandwidthKeysAreFiltered() {
        val mixed = listOf("speedTestMode", "connectionTestURL", "speedTestTimeoutMs", "speedInterval",
            "speedTestServerListURL", "profileTrafficStatistics", "speedTestFallbackServerListURL",
            "hideTopologyInformation", "simpleDownloadURL")
        assertEquals(listOf("connectionTestURL", "speedInterval", "profileTrafficStatistics", "hideTopologyInformation"),
            mixed.filterNot(RetiredBandwidthSettings::contains))
    }
}
