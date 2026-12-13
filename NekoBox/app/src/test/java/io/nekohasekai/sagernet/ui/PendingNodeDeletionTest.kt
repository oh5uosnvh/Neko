package io.nekohasekai.sagernet.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PendingNodeDeletionTest {
    @Test fun individualAndCrossGroupDeletesAccumulateAndUndoReturnsEveryUniqueId() {
        val pending = PendingNodeDeletion<Long>()
        assertEquals(setOf(2L), pending.stage(mapOf(2L to 1L)))
        assertEquals(setOf(3L, 4L), pending.stage(mapOf(2L to 1L, 3L to 1L, 4L to 5L)))
        assertEquals(3, pending.count)
        assertEquals(setOf(2L, 3L, 4L), pending.hiddenIds)
        assertEquals(mapOf(2L to 1L, 3L to 1L, 4L to 5L), pending.undo())
        assertFalse(pending.hasHiddenIds())
        assertTrue(pending.beginCommit().isEmpty())
    }

    @Test fun previouslyDismissedIdsStayHiddenAndAreNotRestoredByNewerUndo() {
        val pending = PendingNodeDeletion<Long>()
        pending.stage(mapOf(1L to 9L, 2L to 9L))
        val commit = pending.beginCommit()
        assertEquals(0, pending.count)
        assertEquals(setOf(1L, 2L), pending.hiddenIds)
        assertEquals(setOf(3L), pending.stage(mapOf(2L to 9L, 3L to 8L)))
        assertEquals(setOf(3L), pending.undo().keys)
        assertEquals(setOf(1L, 2L), pending.hiddenIds)
        pending.finishCommit(commit.keys)
        assertFalse(pending.hasHiddenIds())
    }
}
