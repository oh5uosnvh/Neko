package io.nekohasekai.sagernet.bg.proto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LatencySettingsTest {
    @Test fun configuredConcurrencyIsPreserved() {
        for (configured in 1..64) assertEquals(configured, LatencySettings.concurrency(configured))
    }
    @Test fun presetsUse204PathsAndBlankSelectsCloudflare() {
        val fallback = LatencySettings.addressOnSave(null, "   ")!!
        assertEquals(LatencySettings.Preset.CLOUDFLARE, fallback.preset)
        assertEquals("http://cp.cloudflare.com/generate_204", fallback.url)
        assertEquals(fallback, LatencySettings.readAddress("http://cp.cloudflare.com/"))
        assertEquals("http://www.gstatic.com/generate_204",
            LatencySettings.addressOnSave(LatencySettings.Preset.GSTATIC, "http://fixture.invalid")!!.url)
    }

    @Test fun legacyCustomAndExplicitPresetLikeCustomArePreserved() {
        for (url in listOf("http://cp.cloudflare.com/health?q=1", "http://www.gstatic.com/", "https://fixture.invalid/ping?q=a")) {
            val actual = LatencySettings.readAddress(url)
            assertNull(actual.preset)
            assertEquals(url, actual.url)
        }
        val custom = LatencySettings.addressOnSave(null, " http://cp.cloudflare.com/ ")!!
        assertEquals(custom, LatencySettings.readAddress(custom.url, LatencySettings.explicitCustomMarker(custom)))
        assertNull(LatencySettings.addressOnSave(null, "invalid"))
    }

    @Test fun timeoutAndConcurrencyHaveIndependentBounds() {
        assertEquals(3500, LatencySettings.timeout(null))
        assertEquals(3500, LatencySettings.timeout("0"))
        assertEquals(3500, LatencySettings.timeout("60001"))
        assertEquals(725, LatencySettings.timeout("725"))
        assertEquals(45, LatencySettings.concurrency(45))
        assertEquals(64, LatencySettings.concurrency(Int.MAX_VALUE))
    }

    @Test fun groupOverrideWinsAndBlankRestoresTheGlobalUrl() {
        val global = "https://global.example/check"
        val preset = LatencySettings.Address(LatencySettings.Preset.GSTATIC, "")
        val custom = LatencySettings.Address(null, preset.url)
        for (address in listOf(preset, custom)) {
            val stored = LatencySettings.writeGroupAddress(address)
            assertEquals(address, LatencySettings.readGroupAddress(stored))
            assertEquals(address.url, LatencySettings.resolveUrl(stored) { global })
        }
        assertNull(LatencySettings.groupAddressOnSave(null, " "))
        assertEquals(global, LatencySettings.resolveUrl(null) { global })
        assertEquals(global, LatencySettings.resolveUrl("preset:obsolete") { global })
    }
}
