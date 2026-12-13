package io.nekohasekai.sagernet.group

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** One attempt. The cancellation request and the irreversible commit handoff have a single winner. */
internal class SubscriptionUpdateRun : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<SubscriptionUpdateRun>

    private enum class Phase { CANCELLABLE, CANCELLING, SEALED }
    private var phase = Phase.CANCELLABLE
    private var job: Job? = null

    fun attach(job: Job) {
        val cancelled = synchronized(this) {
            this.job = job
            phase == Phase.CANCELLING
        }
        if (cancelled) job.cancel(CancellationException("Subscription update cancelled"))
    }

    fun cancel(onAccepted: () -> Unit = {}): Boolean {
        val activeJob = synchronized(this) {
            if (phase != Phase.CANCELLABLE) return false
            phase = Phase.CANCELLING
            job
        }
        onAccepted()
        activeJob?.cancel(CancellationException("Subscription update cancelled"))
        return true
    }

    @Synchronized
    fun seal() {
        if (phase == Phase.CANCELLING) throw CancellationException("Subscription update cancelled")
        phase = Phase.SEALED
    }
}
