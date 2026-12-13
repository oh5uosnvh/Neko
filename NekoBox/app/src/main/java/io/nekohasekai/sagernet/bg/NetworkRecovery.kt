package io.nekohasekai.sagernet.bg

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** One core generation. All state is confined to the service's main dispatcher. */
internal class NetworkRecovery<N : Any>(
    private val scope: CoroutineScope,
    private val now: () -> Long,
    private val networkResetEnabled: () -> Boolean,
    private val wakeResetEnabled: () -> Boolean,
    private val reset: suspend () -> Unit,
) {
    // Zero while unstable. A new serial also detects a down/up pair conflated by StateFlow.
    private val stable = MutableStateFlow(0L)
    val probeNetwork: StateFlow<Long> get() = stable
    private var serial = 0L
    private var resetting = false

    fun networkChanging() { stable.value = 0L }

    private fun publishReadiness() {
        if (running && ready && !closed && !idle && !resetting && !networkPending && !wakePending) {
            if (stable.value == 0L) stable.value = ++serial
        } else networkChanging()
    }

    private var previous: N? = null
    private var previousName: String? = null
    private var lost = false
    private var ready = false
    private var running = false
    private var idle = false
    private var closed = false
    private var networkPending = false
    private var wakePending = false
    private var notBefore = 0L
    private var job: Job? = null

    fun network(network: N?, name: String?) {
        ready = network != null && !name.isNullOrEmpty()
        if (network == null) lost = previous != null
        if (!ready) { publishReadiness(); return } // onAvailable may precede LinkProperties; this is not onLost.
        val changed = previous != null && (lost || previous != network || previousName != name)
        previous = network
        previousName = name
        lost = false
        if (changed && networkResetEnabled()) {
            networkPending = true
            schedule()
        } else if ((networkPending || wakePending) && job == null) schedule()
        publishReadiness()
    }

    fun started() {
        running = true
        publishReadiness()
        if (networkPending || wakePending) schedule()
    }

    /** Resume the native pause manager even if the optional wake reset is disabled. */
    fun idle(value: Boolean, setPaused: (Boolean) -> Unit) {
        if (closed || idle == value) return
        idle = value
        if (value) networkChanging()
        setPaused(value)
        if (!value) {
            if (wakeResetEnabled()) wakePending = true
            if (networkPending || wakePending) schedule()
        }
        publishReadiness()
    }

    private var cooldownUntil = 0L
    private fun schedule() {
        notBefore = now() + 500 // settle a burst of handover / wake callbacks
        if (!ready || !running || idle || closed || job != null) return
        job = scope.launch {
            try {
                while (ready && running && !idle && !closed && (networkPending || wakePending)) {
                    val wait = maxOf(notBefore, cooldownUntil) - now()
                    if (wait > 0) { delay(wait); continue }
                    val enabled = (networkPending && networkResetEnabled()) || (wakePending && wakeResetEnabled())
                    networkPending = false
                    wakePending = false
                    if (enabled) {
                        cooldownUntil = now() + 3_000
                        resetting = true
                        try { reset() } finally { resetting = false }
                    }
                }
            } finally {
                job = null
                publishReadiness()
            }
        }
    }

    fun stop(): Job? {
        closed = true
        publishReadiness()
        return job?.also { it.cancel() }
    }
}
