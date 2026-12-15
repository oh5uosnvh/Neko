package io.nekohasekai.sagernet.bg

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.joinAll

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

/** Quiesce startup and network resets before closing the single owner of the VPN TUN. */
internal suspend fun stopCoreInOrder(
    connectingJob: Job?,
    resetJob: Job?,
    closeCore: suspend () -> Unit,
): Result<Unit> {
    connectingJob?.cancel()
    listOfNotNull(connectingJob, resetJob).joinAll()
    return try {
        closeCore()
        Result.success(Unit)
    } catch (error: CancellationException) {
        throw error
    } catch (error: Throwable) {
        Result.failure(error)
    }
}
