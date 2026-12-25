package io.nekohasekai.sagernet.group

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupNodeFilterTest {
    private val nodes = listOf("Tokyo", "HK (Premium)+", "US exit", "hk backup", "東京")

    @Test fun allModeTruthTableUsesIncludeFirstAndExcludeWins() {
        val expected = mapOf(
            GroupNodeFilterMode.NONE to nodes,
            GroupNodeFilterMode.EXCLUDE to listOf("Tokyo", "US exit", "hk backup", "東京"),
            GroupNodeFilterMode.INCLUDE to listOf("HK (Premium)+", "hk backup"),
            GroupNodeFilterMode.INCLUDE_AND_EXCLUDE to listOf("hk backup"),
        )
        for ((mode, visible) in expected) {
            val policy = GroupNodeFilter(mode, "(?i)hk", "Premium")
            policy.validate()
            assertEquals("mode=$mode", visible, policy.filter(nodes) { it })
        }
    }

    @Test fun disabledModeRestoresOriginalRowsWithoutCopyOrMutation() {
        val source = nodes.toMutableList()
        val narrowed = GroupNodeFilter(GroupNodeFilterMode.INCLUDE, "(?i)hk").filter(source) { it }
        assertEquals(listOf("HK (Premium)+", "hk backup"), narrowed)
        assertNotSame(source, narrowed)
        val restored = GroupNodeFilter().filter(source) { it }
        assertTrue(restored === source)
        assertEquals(nodes, source)
    }

    @Test fun scopesAreIndependentAndDoNotFallBackAcrossEachOther() {
        val subscription = GroupNodeFilter(GroupNodeFilterMode.INCLUDE, "hk")
        val configuration = GroupNodeFilter(GroupNodeFilterMode.EXCLUDE, "", "US")
        assertEquals(listOf("HK (Premium)+", "hk backup"), subscription.filter(nodes) { it })
        assertEquals(listOf("Tokyo", "HK (Premium)+", "hk backup", "東京"), configuration.filter(nodes) { it })
        assertEquals(nodes, GroupNodeFilter().filter(nodes) { it })
    }

    @Test fun quotedRegexFragmentsMatchRegexPunctuationLiterally() {
        val literal = Regex.escape("HK (Premium)+")
        assertEquals(listOf("HK (Premium)+"), GroupNodeFilter(GroupNodeFilterMode.INCLUDE, literal).filter(nodes) { it })
    }

    @Test fun invalidOrMissingActiveRegexFailsValidationAndFailsOpenForDisplay() {
        for (policy in listOf(
            GroupNodeFilter(GroupNodeFilterMode.INCLUDE, "["),
            GroupNodeFilter(GroupNodeFilterMode.EXCLUDE, "("),
            GroupNodeFilter(GroupNodeFilterMode.INCLUDE_AND_EXCLUDE, "HK", "["),
            GroupNodeFilter(GroupNodeFilterMode.INCLUDE, ""),
        )) {
            assertTrue(runCatching(policy::validate).isFailure)
            assertEquals(nodes, policy.filter(nodes) { it })
        }
        assertFalse(GroupNodeFilter().isEnabled())
        assertEquals(GroupNodeFilterMode.NONE, GroupNodeFilterMode.fromCode(999))
    }
}
