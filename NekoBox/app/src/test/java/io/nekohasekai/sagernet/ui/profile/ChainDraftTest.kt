package io.nekohasekai.sagernet.ui.profile

import org.junit.Assert.assertEquals
import org.junit.Test

class ChainDraftTest {
    @Test fun oldChainsRoundTripWithoutReorderingOrTruncation() {
        for (ids in listOf(emptyList(), listOf(8L), listOf(8L, 3L), listOf(8L, 5L, 3L), listOf(8L, 5L, 1L, 3L, 11L))) {
            val draft = ChainDraft.fromSaved(ids)
            assertEquals(ids, draft.profileIds)
            assertEquals(ids, ChainDraft.restore(draft.snapshot()).profileIds)
        }
    }

    @Test fun newChainsOnlyHaveFrontAndExitSlots() {
        val empty = ChainDraft.fromSaved(emptyList())
        assertEquals(listOf(null, null), empty.slots)
        val draft = empty.add(8).add(3)
        assertEquals(listOf(8L, 3L), draft.slots)
        assertEquals(listOf(8L, 3L), draft.profileIds)
        assertEquals(draft.slots, draft.add(5).slots)
    }

    @Test fun removalAndRestorationOnlyAffectTheDraft() {
        val original = ChainDraft.fromSaved(listOf(8L, 5L, 1L, 3L))
        val draft = ChainDraft.restore(original.remove(1).remove(1).snapshot())
        assertEquals(listOf(8L, 3L), draft.slots)
        assertEquals(listOf(8L, null), draft.remove(1).slots)
        assertEquals(listOf(8L, 7L), draft.remove(1).add(7).profileIds)
        assertEquals(listOf(8L, 5L, 1L, 3L), original.profileIds)
        assertEquals(listOf(3L, 8L), draft.swap(0, 1).slots)
    }

    @Test fun oldActivityStateKeepsEndpointPositionsAndOmitsEmptyRelays() {
        assertEquals(listOf(null, 5L, null), ChainDraft.restore(longArrayOf(0, 0, 5, 0)).slots)
        assertEquals(listOf(null, 3L), ChainDraft.restore(longArrayOf(0, 0, 3)).slots)
    }
}
