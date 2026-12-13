package io.nekohasekai.sagernet.ipinfo

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Covers the compatibility helper retained with the historical preference. */
class TopologyDisplayPolicyTest {
    @Test fun explicitNewPreferenceWinsOverLegacyMaskDuringOneTimeMigration() {
        assertFalse(TopologyDisplayPolicy.migratedHidden(null, false))
        assertTrue(TopologyDisplayPolicy.migratedHidden(null, true))
        for (legacy in listOf(false, true)) {
            assertFalse(TopologyDisplayPolicy.migratedHidden(false, legacy))
            assertTrue(TopologyDisplayPolicy.migratedHidden(true, legacy))
        }
    }
}
