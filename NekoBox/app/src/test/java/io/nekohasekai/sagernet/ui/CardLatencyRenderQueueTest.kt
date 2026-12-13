package io.nekohasekai.sagernet.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CardLatencyRenderQueueTest {
    @Test fun scrollingCancelsPostedFramesAndResumesOnlyLatestAttachedCards() {
        val frames = ArrayDeque<Runnable>()
        val rendered = mutableListOf<Pair<Int, Boolean>>()
        val queue = CardLatencyRenderQueue<Int>(frames::addLast, frames::remove) { holder, animate ->
            rendered += holder to animate
        }
        queue.enqueue(1, animate = true)
        queue.setPaused(true)
        assertTrue(frames.isEmpty())
        (1..225).forEach { id ->
            queue.remove(id - 5)
            queue.enqueue(id, animate = true)
            queue.enqueue(id, animate = false)
        }
        assertTrue(frames.isEmpty())
        assertTrue(rendered.isEmpty())
        queue.setPaused(false)
        frames.removeFirst().run()
        assertEquals(listOf(221 to false, 222 to false, 223 to false), rendered)
        frames.removeFirst().run()
        assertEquals((221..225).map { it to false }, rendered)
        assertFalse(queue.hasPending)
    }

    @Test fun timeoutWavesKeepCountersCurrentWhileCardWorkSpansFrames() {
        val publishes = ArrayDeque<Runnable>()
        val frames = ArrayDeque<Runnable>()
        val rendered = mutableListOf<Long>()
        var shownCount = 0
        val queue = CardLatencyRenderQueue<Long>(frames::addLast, frames::remove) { holder, animate ->
            assertFalse(animate)
            rendered += holder
        }
        val result = CardLatencyResults<Long>((1L..64L).toSet(), { task, _ -> publishes.addLast(task) },
            publishes::remove) { batch ->
            shownCount = batch.counts.failed
            batch.changes.keys.filter { it <= 14L }.forEach { queue.enqueue(it, animate = false) }
        }
        (1L..8L).forEach { result.complete(it, it, false) }
        publishes.removeFirst().run()
        assertEquals(8, shownCount)
        assertTrue(rendered.isEmpty())
        assertEquals(1, frames.size)
        frames.removeFirst().run()
        assertEquals(3, rendered.size)
        (9L..64L).forEach { result.complete(it, it, false) }
        publishes.removeFirst().run()
        assertEquals(64, shownCount)
        assertEquals(64L, result.result(64L)) // Offscreen results do not wait for a frame.
        assertEquals(1, frames.size)
        while (frames.isNotEmpty()) {
            val before = rendered.size
            frames.removeFirst().run()
            assertTrue(rendered.size - before in 1..3)
        }
        assertEquals((1L..14L).toSet(), rendered.toSet())
        assertEquals(14, rendered.size)
    }

    @Test fun terminalRefreshDoesNotReplayMotionOrUpdateDetachedHolders() {
        val frames = ArrayDeque<Runnable>()
        val rendered = mutableListOf<Pair<Int, Boolean>>()
        val queue = CardLatencyRenderQueue<Int>(frames::addLast, frames::remove) { holder, animate ->
            rendered.add(holder to animate)
        }
        (1..7).forEach { queue.enqueue(it, animate = true) }
        queue.remove(2)
        queue.enqueue(1, animate = false)
        queue.enqueue(1, animate = true)
        queue.enqueue(3, animate = false)
        frames.removeFirst().run()
        assertEquals(listOf(1 to false, 3 to false, 4 to true), rendered)
        assertTrue(queue.hasPending)
        queue.clear()
        assertFalse(queue.hasPending)
        assertTrue(frames.isEmpty())
        queue.enqueue(2, animate = true)
        queue.remove(2)
        assertTrue(frames.isEmpty())
    }
}
