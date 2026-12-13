package io.nekohasekai.sagernet.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupScreenshotRegressionTest {
    private val coke = "𝘾𝙤𝙠𝙚𝘾𝙡𝙤𝙪𝙙"

    @Test fun explicitMagicPrefixGroupsDifferentProviderVariantsTogether() {
        val names = listOf("独角兽", "魔改·365VPN", "魔改-fastup", "魔 改/黑石非", "【魔改】viewTurbo", "魔改·viewTurbo")
        val ids = names.indices.toList()
        val sections = GroupClassification.refineSections(GroupClassification.namedClusters(ids, names::get), names::get)
        assertEquals(listOf("魔改·365VPN"), sections.map { it.label })
        assertEquals(listOf(listOf(1, 2, 3, 4, 5)), sections.map { it.members })
        assertEquals(listOf(0, 1, 2, 3, 4, 5), GroupClassification.stableClusterOrder(ids, sections))
    }

    @Test fun shortMixedNamesUseExactEvidenceAndExplicitPrefix() {
        val names = listOf("易X", "易Y", "魔改·饿饭✘BB", "魔改·蓝猫", "饿饭CC云", "蓝猫", "易Ｘ", "机场", "机场")
        val sections = GroupClassification.namedClusters(names.indices.toList(), names::get)
        assertEquals(listOf(listOf(0, 6), listOf(2, 3)), sections.map { it.members })
    }

    @Test fun groupSearchAndQueryClassificationKeepRawRowsAndRegexSyntax() {
        val rows = listOf("else", coke, "co|op")
        for (query in listOf("coke", "co", "^c[oO]keCLOUD$", "^\\p{Lu}[a-z]+Cloud$", "^[𝘾]𝙤", "^\\Q𝘾𝙤\\E")) {
            val sections = GroupNameOrder.searchClusters(rows, query, { it })
            assertTrue(query, sections.single().members.contains(coke))
            assertEquals(query, sections.single().label)
        }
        assertTrue(GroupNameOrder.searchClusters(rows, "^c[xyz]ke", { it }).isEmpty())
        assertEquals(listOf(listOf(coke), listOf("co|op")),
            GroupNameOrder.searchClusters(rows, "coke|[|]", { it }).map { it.members })
    }

    @Test fun previewHeadingsFollowMembershipAtTheExactSavedPositions() {
        val names = listOf("开头", "蓝猫 A", "魔改", "蓝猫 B", "易X", "末尾", "易X")
        val ids = names.indices.toList()
        val sections = GroupClassification.refineSections(GroupClassification.namedClusters(ids, names::get), names::get)
        val ordered = GroupClassification.stableClusterOrder(ids, sections)
        assertEquals("未归类\n  · 开头\n\n蓝猫\n  · 蓝猫 A\n  · 蓝猫 B\n\n未归类\n  · 魔改\n\n易X\n  · 易X\n  · 易X\n\n未归类\n  · 末尾",
            GroupNameOrder.previewText(ordered, sections, "未归类", names::get))
        val root = listOf(0L, 1L, 77L, 2L, 3L, 4L, 5L, 6L)
        assertEquals(listOf(0L, 1L, 77L, 3L, 2L, 4L, 6L, 5L),
            GroupNameOrder.replaceVisibleSlots(root, ordered.map(Int::toLong)))
    }

    @Test fun foldedSubjectsRespectClassSyntaxFallbackAndBudget() {
        val rows = listOf(coke, "[𝘾𝙤", "*")
        assertEquals(listOf("[𝘾𝙤"), GroupNameOrder.searchClusters(rows, "[co", { it }).single().members)
        // Normalizing the query itself would turn the full-width star into regex syntax.
        assertTrue(GroupNameOrder.searchClusters(rows, "^＊$", { it }).isEmpty())
        val long = "𝙖".repeat(1000) + "!"
        val query = "^(a+)+$|^cokecloud$"
        assertEquals(listOf(coke), GroupNameOrder.searchClusters(listOf(long, coke), query, { it }).single().members)
        assertFalse(NodeNameSearch.compile(query)(listOf(long)))
    }

    @Test fun nodeSearchMatchesTheSameDisplaySpellingAndQuotedNameRequirements() {
        for (query in listOf("co", "^c[oO]keCloud$", "^𝘾𝙤", "Cloud\"coke\"")) {
            assertTrue(query, NodeNameSearch.compile(query)(listOf(coke)))
        }
        assertFalse(NodeNameSearch.compile("Cloud\"coke\"")(listOf("other", coke)))
    }
}
