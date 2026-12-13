package io.nekohasekai.sagernet.bg.proto

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine

// An elastic IO view: even 64 blocking probes must leave ordinary IO permits for DNS and cleanup.
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
private val blockingProbes = Dispatchers.IO.limitedParallelism(LatencySettings.MAX_CONCURRENCY)

/** Cancels an in-flight blocking call and joins it before returning its worker slot. */
internal suspend fun <T> latencyBlocking(
    cancel: () -> Unit,
    onTimeout: () -> Unit = cancel,
    block: () -> T,
): T = coroutineScope {
    suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation {
            if (it is TimeoutCancellationException) onTimeout() else cancel()
        }
        launch(blockingProbes) {
            if (continuation.isActive) continuation.resumeWith(runCatching(block))
        }
    }
}
