package io.nekohasekai.sagernet.group

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** Runs independent subscription fetches concurrently, preserving result order and isolating failures. */
internal object BatchSubscriptionUpdates {
    const val MAX_CONCURRENCY = 4

    suspend fun <T, R> run(items: List<T>, maxConcurrency: Int = MAX_CONCURRENCY, action: suspend (T) -> R): List<R?> {
        require(maxConcurrency in 1..MAX_CONCURRENCY)
        val gate = Semaphore(maxConcurrency)
        return coroutineScope {
            items.map { item -> async {
                try { gate.withPermit { action(item) } }
                catch (cancel: CancellationException) { throw cancel }
                catch (_: Exception) { null }
            } }.awaitAll()
        }
    }
}
