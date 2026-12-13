package io.nekohasekai.sagernet.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.random.Random

class NodeMembershipChangesTest {
    @Test fun deletionAndUndoPreservePositionsInBothDirections() {
        fun assertUpdate(before: List<Long>, after: List<Long>) {
            val changes = NodeMembershipChanges.between(before, after)
            assertNotNull(changes)
            val working = before.toMutableList()
            changes!!.removals.asReversed().forEach { working.subList(it.first, it.last + 1).clear() }
            changes.insertions.forEach { working.addAll(it.first, after.subList(it.first, it.last + 1)) }
            assertEquals(after, working)
        }
        val random = Random(42)
        val all = (1L..80L).toList()
        repeat(250) {
            val before = all.filter { random.nextBoolean() }
            val after = all.filter { random.nextBoolean() }
            assertUpdate(before, after)
            assertUpdate(after, before)
        }
        assertUpdate(all, emptyList())
        assertUpdate(emptyList(), all)
        assertUpdate(all, all)
    }

    @Test fun reorderAndHighlyFragmentedMutationsUseFullRefresh() {
        assertNull(NodeMembershipChanges.between(listOf(1L, 3L, 2L), listOf(2L, 1L, 3L)))
        val all = (1L..1000L).toList()
        assertNull(NodeMembershipChanges.between(all, all.filter { it % 2L == 0L }))
    }
}
