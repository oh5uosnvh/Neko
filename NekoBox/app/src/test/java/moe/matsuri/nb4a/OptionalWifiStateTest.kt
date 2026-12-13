package moe.matsuri.nb4a

import org.junit.Assert.assertEquals
import org.junit.Test

class OptionalWifiStateTest {
    @Test fun deniedOrUnavailableMetadataDoesNotAbortNetworkStartup() {
        assertEquals("", optionalWifiState { throw SecurityException("ACCESS_WIFI_STATE") })
        assertEquals("", optionalWifiState { null })
        assertEquals("", optionalWifiState { "<unknown ssid>" to "02:00:00:00:00:00" })
    }

    @Test fun availableMetadataIsPassedToTheCore() {
        assertEquals("office,01:23:45:67:89:ab", optionalWifiState { "office" to "01:23:45:67:89:ab" })
        assertEquals("office,", optionalWifiState { "office" to null })
    }
}
