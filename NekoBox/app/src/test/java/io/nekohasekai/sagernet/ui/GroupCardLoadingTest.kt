package io.nekohasekai.sagernet.ui

import io.nekohasekai.sagernet.ui.GroupCardLoading.Stage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupCardLoadingTest {
    @Test fun coldGroupsPublishThirtyThenThirtyThenTheRemainder() {
        assertEquals(listOf(Stage(0, 0)), GroupCardLoading.plan(0, cold = true))
        assertEquals(listOf(Stage(30, 30)), GroupCardLoading.plan(30, cold = true))
        assertEquals(listOf(Stage(30, 30), Stage(31, 31)), GroupCardLoading.plan(31, cold = true))
        assertEquals(listOf(Stage(30, 30), Stage(60, 60)), GroupCardLoading.plan(60, cold = true))
        assertEquals(listOf(Stage(30, 30), Stage(60, 60), Stage(72, 72)), GroupCardLoading.plan(72, cold = true))
    }

    @Test fun largeColdGroupsOnlyHydrateThreeBatchesButExposeEveryOrderedId() {
        val ids = (1L..100_001L).toList()
        var from = 0
        val reads = GroupCardLoading.plan(ids.size, cold = true).map { stage ->
            val rows = ids.subList(from, stage.hydrateThrough)
            assertTrue(rows.size <= GroupCardLoading.BATCH_SIZE)
            from = stage.visibleThrough
            rows
        }
        assertEquals(listOf(30, 30, 30), reads.map { it.size })
        assertEquals(ids.take(90), reads.flatten())
        assertEquals(ids.size, from)
    }

    @Test fun hotGroupsPublishThePrehydratedFrontWindowAndAllIdsAtOnce() {
        assertEquals(listOf(Stage(200, 90)), GroupCardLoading.plan(200, cold = false))
        assertEquals(listOf(Stage(12, 12)), GroupCardLoading.plan(12, cold = false))
    }
}
