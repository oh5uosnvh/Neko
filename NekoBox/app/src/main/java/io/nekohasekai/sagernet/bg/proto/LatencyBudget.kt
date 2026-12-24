package io.nekohasekai.sagernet.bg.proto

import kotlinx.coroutines.withTimeoutOrNull
import java.net.SocketTimeoutException

internal const val LATENCY_STARTUP_TIMEOUT_MS = 15_000L

/** A monotonic per-node deadline, started after admission, never the displayed RTT. */
internal class LatencyBudget(timeoutMs: Int, private val nowMs: () -> Long) {
    private val deadline = nowMs() + timeoutMs
    fun remainingOrZero(): Int = (deadline - nowMs()).coerceAtLeast(0L).toInt()
    fun remainingMs(): Int = remainingOrZero().takeIf { it > 0 }
        ?: throw SocketTimeoutException("Latency test timed out")
}

internal suspend fun <T : Any> withLatencyStartupBudget(
    timeoutMs: Int,
    startupTimeoutMs: Long,
    nowMs: () -> Long,
    startup: suspend () -> Unit,
    probe: suspend (LatencyBudget) -> T,
): T {
    kotlinx.coroutines.withTimeout(startupTimeoutMs) { startup() }
    return withLatencyBudget(timeoutMs, nowMs, probe)
}

internal suspend fun <T : Any> withLatencyBudget(timeoutMs: Int, nowMs: () -> Long, probe: suspend (LatencyBudget) -> T): T {
    val budget = LatencyBudget(timeoutMs, nowMs)
    return withTimeoutOrNull(budget.remainingMs().toLong()) {
        probe(budget).also { budget.remainingMs() } // Reject late success even if the timer thread was busy.
    } ?: throw SocketTimeoutException("Latency test timed out")
}
