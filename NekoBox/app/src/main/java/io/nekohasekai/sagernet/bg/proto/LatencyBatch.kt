package io.nekohasekai.sagernet.bg.proto

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicInteger

internal object LatencyBatch {
    // A forced replacement waits for the cancelled batch to release sockets/boxes.
    private val activeBatch = Mutex()

    suspend fun <T> run(items: List<T>, concurrency: Int, isCurrent: () -> Boolean, probe: suspend (T) -> Unit) {
        activeBatch.withLock {
            coroutineScope {
                val next = AtomicInteger()
                val workers = minOf(items.size, LatencySettings.concurrency(concurrency))
                for (worker in 0 until workers) {
                    // Ramp new workers, not successive requests. No sleep inside a probe,
                    // no steady-state rate limit, no simultaneous catch-up after a UI stall.
                    if (worker > 0) kotlinx.coroutines.delay(4L)
                    if (!isCurrent() || next.get() >= items.size) break
                    launch(Dispatchers.IO) {
                        while (isCurrent()) {
                            ensureActive()
                            val item = items.getOrNull(next.getAndIncrement()) ?: break
                            probe(item)
                        }
                    }
                }
            }
        }
    }
}
