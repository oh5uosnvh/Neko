package io.nekohasekai.sagernet.bg

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull

/** One core generation. All state is confined to the service's main dispatcher. */
internal class NetworkRecovery<N : Any>(
    private val scope: CoroutineScope,
    private val now: () -> Long,
    private val networkResetEnabled: () -> Boolean,
    private val wakeResetEnabled: () -> Boolean,
    private val reset: suspend () -> Boolean,
) {
    // Zero while unstable. A new serial also detects a down/up pair conflated by StateFlow.
    private val stable = MutableStateFlow(0L)
    val probeNetwork: StateFlow<Long> get() = stable
    private var serial = 0L
    private var resetting = false

    fun networkChanging() { stable.value = 0L }

    fun underlayChanging() {
        networkChanging()
        if (previous != null && running && networkResetEnabled()) {
            networkPending = true
            schedule(immediate = true)
        }
    }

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
    private val wakeSignals = Channel<Unit>(Channel.CONFLATED)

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

    /** Screen-on is an explicit recovery edge; wake the native pause manager first. */
    fun screenOn(wake: () -> Unit = {}) {
        if (closed || !running) return
        if (idle) {
            idle = false
            wake()
        } else {
            wake()
        }
        if (!wakeResetEnabled()) {
            publishReadiness()
            return
        }
        wakePending = true
        notBefore = now()
        cooldownUntil = now()
        wakeSignals.trySend(Unit)
        if (ready) schedule(immediate = true)
    }

    /** Resume the native pause manager even if the optional wake reset is disabled. */
    fun idle(value: Boolean, setPaused: (Boolean) -> Unit) {
        if (closed || idle == value) return
        idle = value
        if (value) networkChanging()
        setPaused(value)
        if (!value) {
            if (wakeResetEnabled()) wakePending = true
            if (networkPending || wakePending) schedule(immediate = true)
        }
        publishReadiness()
    }

    private var cooldownUntil = 0L
    private fun schedule(immediate: Boolean = false) {
        if (immediate) {
            notBefore = now()
            wakeSignals.trySend(Unit)
        } else {
            notBefore = now() + 500 // settle ordinary handover callbacks.
        }
        if (!ready || !running || idle || closed || job != null) return
        job = scope.launch {
            try {
                while (ready && running && !idle && !closed && (networkPending || wakePending)) {
                    val wait = maxOf(notBefore, cooldownUntil) - now()
                    if (wait > 0) {
                        withTimeoutOrNull(wait) { wakeSignals.receive() }
                        continue
                    }
                    val networkRequested = networkPending
                    val wakeRequested = wakePending
                    networkPending = false
                    wakePending = false
                    val enabled = (networkRequested && networkResetEnabled()) || (wakeRequested && wakeResetEnabled())
                    if (enabled) {
                        resetting = true
                        val succeeded = try { reset() } finally { resetting = false }
                        if (succeeded) {
                            cooldownUntil = now() + 500
                        } else {
                            // Core may be between Start/Close. Keep the event and retry after
                            // a short backoff instead of silently declaring recovery complete.
                            if (networkRequested && networkResetEnabled()) networkPending = true
                            if (wakeRequested && wakeResetEnabled()) wakePending = true
                            cooldownUntil = now() + 250
                        }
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
