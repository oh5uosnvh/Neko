package io.nekohasekai.sagernet.group

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class BatchSubscriptionUpdatesTest {
    @Test fun boundsConcurrencyAndPreservesInputOrder() = runBlocking {
        val active = AtomicInteger()
        val peak = AtomicInteger()
        val release = CompletableDeferred<Unit>()
        val task = async {
            BatchSubscriptionUpdates.run((0 until 12).toList(), maxConcurrency = 3) { value ->
                val now = active.incrementAndGet()
                peak.updateAndGet { maxOf(it, now) }
                try { release.await() } finally { active.decrementAndGet() }
                value * 2
            }
        }
        repeat(10_000) { if (peak.get() < 3) yield() }
        assertEquals(3, peak.get())
        release.complete(Unit)
        assertEquals((0 until 12).map { it * 2 }, task.await())
        assertEquals(0, active.get())
    }

    @Test fun isolatesFailureWithoutLosingSiblingResults() = runBlocking {
        assertEquals(listOf(0, null, 20), BatchSubscriptionUpdates.run(listOf(0, 1, 2)) {
            if (it == 1) error("private URL must not appear")
            it * 10
        })
    }

    @Test fun cancellationCancelsActiveFetches() = runBlocking {
        val started = AtomicInteger()
        val task = async {
            BatchSubscriptionUpdates.run(listOf(1, 2, 3, 4)) {
                started.incrementAndGet()
                CompletableDeferred<Unit>().await()
            }
        }
        repeat(10_000) { if (started.get() < 4) yield() }
        assertEquals(4, started.get())
        task.cancelAndJoin()
        assertTrue(task.isCancelled)
    }
}
