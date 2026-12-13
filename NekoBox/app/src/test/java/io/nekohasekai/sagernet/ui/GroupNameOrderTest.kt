package io.nekohasekai.sagernet.ui

import io.nekohasekai.sagernet.ui.GroupNameOrder.Search
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupNameOrderTest {
    private val labels = listOf("无关", "花云 A", "鸡哥甲", "鸡哥/花云", "花云 B", "鸡哥甲", "[未完成", "iKuuu", "A|B")
    private fun sections(query: String) = GroupNameOrder.searchClusters(labels.indices.toList(), query, labels::get)

    @Test fun alternativesClusterInQueryOrderKeepSnapshotOrderAndDoNotDuplicateOverlaps() {
        val shown = sections("鸡哥|花云")
        assertEquals(listOf("鸡哥", "花云"), shown.map { it.label })
        assertEquals(listOf(listOf(2, 3, 5), listOf(1, 4)), shown.map { it.members })
        assertEquals(listOf(1, 3, 4), sections("花云").single().members)
        assertEquals(listOf("花云", "鸡哥"), sections("花云|鸡哥").map { it.label })
        assertEquals(shown, sections(" 鸡哥 || 花云 | 鸡哥 |"))
        assertTrue(sections("||").isEmpty())
    }

    @Test fun regexSupportsAnchorsGroupsCharacterClassesEscapesAndLiteralFallback() {
        assertEquals(listOf(7), sections("^ik[u]+$").single().members)
        assertEquals(listOf(listOf(1, 4), listOf(8)), sections("^花云 (A|B)$|A\\|B").map { it.members })
        assertEquals(listOf(listOf(8), listOf(2, 3, 5)), sections("[|]|鸡哥").map { it.members })
        assertEquals(listOf(listOf(8), listOf(2, 3, 5)), sections("\\QA|B\\E|鸡哥").map { it.members })
        assertEquals(listOf(6), sections("[未完成").single().members)
    }

    @Test fun persistingRegexSectionsDoesNotDropOrReorderNonmatches() {
        val source = labels.indices.toList()
        val ordered = GroupNameOrder.stackMatches(source, sections("鸡哥|花云"))
        assertEquals(listOf(0, 2, 3, 5, 1, 4, 6, 7, 8), ordered)
        assertEquals(source, GroupNameOrder.stackMatches(source, sections("does not match")))
        assertEquals(source.toSet(), ordered.toSet())
    }

    @Test fun exhaustingTheRegexBudgetDoesNotPreventOrdinaryMatches() {
        val source = listOf("a".repeat(1000) + "!", "short")
        val matches = GroupNameOrder.searchClusters(source, "^(a+)+$|^short$", { it })
        assertEquals(listOf(GroupNameOrder.Cluster("^short$", listOf("short"))), matches)
    }

    @Test fun pre26FamiliesUseDirectSharedBrandsAndDecorativeLatinVariants() {
        val names = listOf("其他", "ik", "飞猪云", "iKuuu_V2", "飞猪聚合", "甲机场", "乙机场",
            "蓝猫检测", "中间·蓝猫", "蓝猫直连B", "飞猪云", "鸡哥网络", "鸡哥VPN")
        val source = names.indices.toList()
        val families = GroupClassification.namedClusters(source, names::get)
        assertEquals(listOf("ik", "飞猪", "蓝猫", "鸡哥"), families.map { it.label })
        assertEquals(listOf(listOf(1, 3), listOf(2, 4, 10), listOf(7, 8, 9), listOf(11, 12)), families.map { it.members })
        assertEquals(listOf(0, 1, 3, 2, 4, 10, 5, 6, 7, 8, 9, 11, 12),
            GroupClassification.stableClusterOrder(source, families))
    }

    @Test fun automaticClassifierDoesNotTransitivelyMergeDistinctBrands() {
        val names = listOf("黑石", "黑石蓝猫", "蓝猫", "甲机场", "乙机场")
        val clusters = GroupClassification.namedClusters(names.indices.toList(), names::get)
        assertEquals(listOf("黑石"), clusters.map { it.label })
        assertEquals(listOf(0, 1), clusters.single().members)
    }

    @Test fun latinBrandMatchingScansPastModifiersAndNormalizesSeparators() {
        val names = listOf("viewTurbo", "[机场] VIEW_TURBO Cloud", "订阅-view Turbo VPN", "view-Turbo", "other")
        val clusters = GroupClassification.namedClusters(names.indices.toList(), names::get)
        assertEquals(listOf(listOf(0, 1, 2, 3)), clusters.map { it.members })
    }

    @Test fun latinVersionSuffixesAndFullWidthNamesNormalize() {
        val names = listOf("fastup", "魔改·ｆａｓｔｕｐ-v2", "FASTUP_2026", "other")
        val clusters = GroupClassification.namedClusters(names.indices.toList(), names::get)
        assertEquals(listOf(listOf(0, 1, 2)), clusters.map { it.members })
    }

    @Test fun explicitPrefixVariantsAreGroupedAsOneIntentionalFamily() {
        val names = listOf("魔改·黑石/非", "魔改-黑石VPN", "【魔改】viewTurbo", "魔 改/fastup")
        val clusters = GroupClassification.namedClusters(names.indices.toList(), names::get)
        assertEquals(listOf(listOf(0, 1, 2, 3)), clusters.map { it.members })
    }

    @Test fun genericNetDoesNotBridgeBitzAndDualNet() {
        val names = listOf("Bitz+Net(1)", "bitznet·admin", "bitznet-400测活", "Dual Net")
        val clusters = GroupClassification.namedClusters(names.indices.toList(), names::get)
        assertEquals(listOf(listOf(0, 1, 2)), clusters.map { it.members })
    }

    @Test fun repeatedLeadingHanBrandWinsOverLongerOverlappingTerms() {
        val names = listOf("花系·西数", "花系·花云TR", "花系·LinkCube", "花系·西数测活", "樱花云")
        val clusters = GroupClassification.namedClusters(names.indices.toList(), names::get)
        assertEquals(listOf(listOf(0, 1, 2, 3)), clusters.map { it.members })
    }

    @Test fun searchPreservesExactInputAndIdleClosedCallbacksCannotReopenIt() {
        assertEquals(" [a] ", Search.ByName().type(" [a] ").query)
        assertTrue(Search.ByName().isOpen)
        assertFalse(Search.Closed.isOpen)
        assertEquals(Search.Closed, Search.Closed.type("late callback"))
    }

    @Test fun dragAndClassificationLeaveTheHiddenSlotInPlace() {
        assertEquals(listOf(3L, 2L, 4L, 1L), GroupNameOrder.replaceVisibleSlots(listOf(1L, 2L, 3L, 4L), listOf(3L, 4L, 1L)))
    }

    @Test fun sameNameGroupsStayAdjacentInsideTheirOriginalCategories() {
        val names = listOf("Luckin 加速器", "盼盼加速", "Luckin 加速器", "168vip专线网络", "瞬云-TikTok直播专线", "168vip专线网络")
        val ids = names.indices.toList()
        val first = GroupClassification.namedClusters(ids, names::get)
        val refined = GroupClassification.refineSections(first, names::get)
        assertEquals(first.map { it.label to it.members.toSet() }, refined.map { it.label to it.members.toSet() })
        assertEquals(listOf(0, 2, 1, 3, 5, 4), GroupClassification.stableClusterOrder(ids, refined))
    }

    @Test fun querySectionsStackNumberedVariantsWithoutCrossingBoundaries() {
        val names = listOf("before", "A 加速 02", "B 加速", "Ａ-加速01", "A加速02", "A 专线01", "after")
        val ids = names.indices.toList()
        val first = GroupNameOrder.searchClusters(ids, "加速|专线", names::get)
        val refined = GroupClassification.refineSections(first, names::get)
        assertEquals(listOf(0, 1, 4, 3, 2, 5, 6), GroupNameOrder.stackMatches(ids, refined))
        assertEquals(refined, GroupClassification.refineSections(refined, names::get))
    }

    @Test fun sixRetainedCardsHaveIndividualFiftyMillisecondStartOffsets() {
        assertEquals(listOf(0L, 50L, 100L, 150L, 200L, 250L), (0..5).map(GroupNameOrder::retainedMoveDelay))
    }
}
