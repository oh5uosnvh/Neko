package io.nekohasekai.sagernet.bg.proto

import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

/** Accept one terminal result even if a platform callback races registration failure. */
internal suspend fun <T> awaitLatencyCallback(cancel: () -> Unit, register: ((T?) -> Unit) -> Unit): T? =
    suspendCancellableCoroutine { continuation ->
        val finished = AtomicBoolean()
        val complete: (T?) -> Unit = { result ->
            if (finished.compareAndSet(false, true)) continuation.resume(result)
        }
        continuation.invokeOnCancellation {
            finished.set(true)
            cancel()
        }
        if (continuation.isActive) {
            try {
                register(complete)
            } catch (e: kotlinx.coroutines.CancellationException) {
                continuation.cancel(e)
            } catch (_: Exception) {
                complete(null)
            }
        }
    }
