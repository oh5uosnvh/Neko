package io.nekohasekai.sagernet.bg.proto

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import java.net.SocketTimeoutException

/** Only a confirmed local handover invalidates a sample. Peer failures on a stable path are final. */
internal suspend fun measureControlProbe(
    timeoutMs: Int,
    nowMs: () -> Long,
    network: StateFlow<Long>,
    measure: suspend (LatencyBudget) -> Int,
): Int {
    val budget = LatencyBudget(timeoutMs, nowMs)
    while (true) {
        val generation = withTimeoutOrNull(budget.remainingOrZero().toLong()) { network.first { it != 0L } }
            ?: return ControlProbeFailure.NETWORK_READY_TIMEOUT.code
        val result = coroutineScope {
            val changed = async(start = CoroutineStart.UNDISPATCHED) { network.first { it != generation } }
            val sample = async {
                // Also bound IO admission/cleanup; do not start a fresh timeout window in a queued worker.
                val outcome = withTimeoutOrNull(budget.remainingOrZero().toLong()) {
                    try {
                        measure(budget)
                    } catch (_: SocketTimeoutException) {
                        // The ephemeral instance may spend the last of the budget in
                        // config/startup or expire its own deadline before this timer.
                        ControlProbeFailure.TIMEOUT.code
                    }
                }
                if (budget.remainingOrZero() == 0) ControlProbeFailure.TIMEOUT.code
                else outcome ?: ControlProbeFailure.TIMEOUT.code
            }
            try {
                select<Int?> {
                    changed.onAwait { null }
                    sample.onAwait { it.takeIf { network.value == generation } }
                }
            } finally {
                changed.cancel()
                sample.cancel()
            }
        }
        // The cancelled native call has released its transport before the next attempt starts.
        if (result != null) return result
    }
}
