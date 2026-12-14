package io.nekohasekai.sagernet.bg

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin

/** Try every cleanup step, retaining the first failure and any later failures. */
internal fun closeInOrder(vararg steps: () -> Unit): Result<Unit> {
    var failure: Throwable? = null
    for (step in steps) {
        try {
            step()
        } catch (error: Throwable) {
            val first = failure
            if (first == null) failure = error
            else if (first !== error) first.addSuppressed(error)
        }
    }
    return failure?.let { Result.failure(it) } ?: Result.success(Unit)
}

/**
 * Stop one generation without Android dependencies. Cancellation is requested before
 * switching dispatchers, but an existing tunnel is dropped before joining startup or
 * an in-flight native reset. A missing Box must not latch the tunnel as closed: startup
 * may publish one while cancellation is settling, so retry after joining it.
 *
 * A tunnel-close failure does not skip full cleanup, but still makes the result fail
 * closed. Native CloseTun owns idempotence and prevents a later OpenTun after success.
 */
internal suspend fun stopCoreInOrder(
    connectingJob: Job?,
    resetJob: Job?,
    closeTunnel: suspend () -> Boolean,
    closeCore: suspend () -> Unit,
): Result<Unit> {
    var failure: Throwable? = null
    suspend fun attempt(step: suspend () -> Unit) {
        try {
            step()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            val first = failure
            if (first == null) failure = error
            else if (first !== error) first.addSuppressed(error)
        }
    }

    connectingJob?.cancelAndJoin()
    resetJob?.join()
    // Only a terminal stop releases routing early. Restarts keep the established
    // VPN interface alive until Box.Close owns the complete handover cleanup.
    var tunnelClosed = false
    attempt { tunnelClosed = closeTunnel() }
    connectingJob?.join()
    if (!tunnelClosed) attempt { closeTunnel() }
    attempt { closeCore() }
    return failure?.let { Result.failure(it) } ?: Result.success(Unit)
}

/** A missing Box is retryable; only a successful native close latches this generation. */
internal class TunnelCloser(private val closeIfAvailable: () -> Boolean) {
    private var closed = false

    @Synchronized
    fun close(): Boolean {
        if (!closed) closed = closeIfAvailable()
        return closed
    }
}
