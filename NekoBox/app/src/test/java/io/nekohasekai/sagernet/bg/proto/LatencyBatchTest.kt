package io.nekohasekai.sagernet.bg.proto

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class LatencyBatchTest {
    @Test fun serialProbePeakIsOne() = assertProbePeak(1)
    @Test fun twentyBlockingProbesOverlapWithoutAdmittingMore() = assertProbePeak(20)
    @Test fun fortyFiveBlockingProbesOverlapWithoutAdmittingMore() = assertProbePeak(45)
    @Test fun sixtyFourBlockingProbesOverlapWithoutAdmittingMore() = assertProbePeak(64)

    private fun assertProbePeak(limit: Int) = runBlocking {
        val active = AtomicInteger()
        val peak = AtomicInteger()
        val seen = ConcurrentHashMap.newKeySet<Int>()
        val firstWave = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        withTimeout(15_000) {
            val batch = launch {
                LatencyBatch.run((0 until 90).toList(), limit, { true }) { profile ->
                    latencyBlocking({ release.countDown() }) {
                        check(seen.add(profile))
                        peak.accumulateAndGet(active.incrementAndGet(), ::maxOf)
                        if (active.get() == limit) firstWave.complete(Unit)
                        try {
                            check(release.await(10, TimeUnit.SECONDS))
                        } finally {
                            active.decrementAndGet()
                        }
                    }
                }
            }
            try {
                withTimeout(8_000) { firstWave.await() }
                // Check unrelated work can still visit ordinary IO even at the probe limit.
                withTimeout(2_000) { withContext(kotlinx.coroutines.Dispatchers.IO) { assertEquals(limit, active.get()) } }
                assertEquals(limit, seen.size)
                if (limit == LatencySettings.MAX_CONCURRENCY) {
                    withTimeout(2_000) {
                        latencyBlocking({}, interactive = true) { assertEquals(limit, active.get()) }
                    }
                }
            } finally {
                release.countDown()
            }
            batch.join()
        }
        assertEquals(90, seen.size)
        assertEquals(limit, peak.get())
        assertEquals(0, active.get())
    }

    @Test fun cancellationStopsDequeuingAndRestartWaitsForCleanup() = runBlocking {
        withTimeout(10_000) {
            val started = CountDownLatch(2)
            val stopped = CountDownLatch(2)
            val startedCount = AtomicInteger()
            val cleaned = AtomicInteger()
            val finishCleanup = CompletableDeferred<Unit>()
            val replacing = CompletableDeferred<Unit>()
            val first = launch {
                LatencyBatch.run((0 until 10).toList(), 2, { true }) {
                    val cancel = CountDownLatch(1)
                    try {
                        latencyBlocking(cancel::countDown) {
                            startedCount.incrementAndGet()
                            started.countDown()
                            check(cancel.await(8, TimeUnit.SECONDS))
                        }
                    } finally {
                        stopped.countDown()
                        withContext(NonCancellable) { finishCleanup.await() }
                        cleaned.incrementAndGet()
                    }
                }
            }
            try {
                assertTrue(latencyBlocking({}) { started.await(3, TimeUnit.SECONDS) })
                first.cancel()
                assertTrue(latencyBlocking({}) { stopped.await(3, TimeUnit.SECONDS) })
                val next = launch {
                    replacing.complete(Unit)
                    LatencyBatch.run(listOf(Unit), 45, { true }) { assertEquals(2, cleaned.get()) }
                }
                replacing.await()
                assertFalse(next.isCompleted)
                finishCleanup.complete(Unit)
                next.join()
            } finally {
                finishCleanup.complete(Unit)
                first.cancelAndJoin()
            }
            assertEquals(2, startedCount.get())
        }
    }
}
