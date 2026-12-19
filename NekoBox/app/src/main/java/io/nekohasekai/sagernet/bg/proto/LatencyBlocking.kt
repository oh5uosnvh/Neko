package io.nekohasekai.sagernet.bg.proto

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine

// An elastic IO view: even 64 blocking probes must leave ordinary IO permits for DNS and cleanup.
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
private val blockingProbes = Dispatchers.IO.limitedParallelism(LatencySettings.MAX_CONCURRENCY)

// Reserve admission for interactive probes independently of batch work. The UI
// binder wait and the service native call run in separate Android processes.
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
private val controlProbes = Dispatchers.IO.limitedParallelism(2)

/** Cancels an in-flight blocking call and joins it before returning its worker slot. */
internal suspend fun <T> latencyBlocking(
    cancel: () -> Unit,
    interactive: Boolean = false,
    block: () -> T,
): T = runBlockingProbe(if (interactive) controlProbes else blockingProbes, cancel, block)

private suspend fun <T> runBlockingProbe(
    dispatcher: CoroutineDispatcher,
    cancel: () -> Unit,
    block: () -> T,
): T = coroutineScope {
    suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { cancel() }
        launch(dispatcher) {
            if (continuation.isActive) continuation.resumeWith(runCatching(block))
        }
    }
}
