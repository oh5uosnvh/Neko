package io.nekohasekai.sagernet.group

import org.junit.Assert.assertEquals
import org.junit.Test

class SubscriptionUserAgentPolicyTest {
    private val policy = SubscriptionUserAgentPolicy
    private val appUa = "NekoPro/Android/fixture"
    private val expected = listOf("clash-verge/v2.4.2",
        "NekoBox/Android/1.4.2 (Prefer ClashMeta Format)")

    @Test fun orderedPresetsHaveFixedBitsLabelsAndWireValues() {
        assertEquals(listOf(2, 8), policy.presets.map { it.bit })
        assertEquals(listOf("clash-verge/v2.4.2", "NekoBox 1.4.2 官方 UA"),
            policy.presets.map { it.label })
        assertEquals(expected, policy.presets.map { it.userAgent })
    }

    @Test fun everyMaskKeepsOriginalWaveSlotsWithoutUnselectedPresets() {
        for (mask in 0..15) {
            val selected = listOf(2, 8).zip(expected).filter { (bit, _) -> mask and bit != 0 }.map { it.second }
            assertEquals("mask $mask", listOf(selected.ifEmpty { listOf(appUa) }),
                policy.waves(mask, null, 15, "unused-global", appUa))
        }
    }

    @Test fun nullDefaultsToAllAndInheritedGroupsUseGlobalConfiguration() {
        assertEquals(listOf(expected),
            policy.waves(null, null, null, null, appUa))
        assertEquals(listOf(listOf(expected[0])),
            policy.waves(-1, "  ", 0b0110, "unused", appUa))
        assertEquals(listOf(listOf("global-custom")), policy.waves(-1, null, 0, " global-custom ", appUa))
    }

    @Test fun legacyCustomOverridesGlobalAndAnExplicitGroupSuppliesItsOwnCustom() {
        assertEquals(listOf(listOf("legacy-custom")), policy.waves(-1, " legacy-custom ", 15, null, appUa))
        assertEquals(listOf(listOf("group-custom")), policy.waves(0, " group-custom ", 0, "global-custom", appUa))
        assertEquals(listOf(listOf(expected[1])), policy.waves(8, "ignored-custom", 0, "global-custom", appUa))
    }

    @Test fun allOffWithBlankEffectiveCustomUsesOnlyExistingAppUa() {
        assertEquals(listOf(listOf(appUa)), policy.waves(-1, null, 0, "  ", appUa))
        assertEquals(listOf(listOf(appUa)), policy.waves(0, "  ", 0, "not-inherited", appUa))
    }
}
