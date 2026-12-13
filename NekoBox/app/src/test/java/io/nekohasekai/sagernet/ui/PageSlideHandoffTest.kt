package io.nekohasekai.sagernet.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class PageSlideHandoffTest {
    @Test fun selectionWaitsForBothPagesRegardlessOfEndOrder() {
        for (outgoingFirst in listOf(false, true)) {
            var selections = 0
            val handoff = PageSlideHandoff { selections++ }
            val outgoing = handoff.register()
            val incoming = handoff.register()
            handoff.commit()
            assertEquals(0, selections)
            val (first, last) = if (outgoingFirst) outgoing to incoming else incoming to outgoing
            first(true)
            first(true)
            assertEquals(0, selections)
            last(true)
            assertEquals(1, selections)
        }
    }

    @Test fun instantEffectsStillWaitForRegistrationToClose() {
        var selections = 0
        val handoff = PageSlideHandoff { selections++ }
        handoff.register()(true)
        assertEquals(0, selections)
        handoff.register()(true)
        handoff.commit()
        handoff.commit()
        assertEquals(1, selections)
    }

    @Test fun skippedEffectsCommitExactlyOnce() {
        var selections = 0
        val handoff = PageSlideHandoff { selections++ }
        handoff.commit()
        handoff.commit()
        assertEquals(1, selections)
    }

    @Test fun cancellationCannotSelectAfterRemainingEffectsFinish() {
        for (cancelEffect in listOf(false, true)) {
            var selections = 0
            val handoff = PageSlideHandoff { selections++ }
            val outgoing = handoff.register()
            val incoming = handoff.register()
            if (cancelEffect) outgoing(false) else handoff.cancel()
            handoff.commit()
            incoming(true)
            outgoing(true)
            assertEquals(0, selections)
        }
    }
}
