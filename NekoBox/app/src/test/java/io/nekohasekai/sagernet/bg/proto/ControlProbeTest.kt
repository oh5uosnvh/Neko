package io.nekohasekai.sagernet.bg.proto

import io.nekohasekai.sagernet.bg.NetworkRecovery
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ControlProbeTest {
    @Test fun waitForNetworkExpiresAt3508WithoutStartingHttp() = runTest {
        val run = async { measureControlProbe(3508, { currentTime }, MutableStateFlow(0L)) { error("unexpected HTTP") } }
        advanceTimeBy(3507); assertFalse(run.isCompleted)
        advanceTimeBy(1); assertEquals(ControlProbeFailure.NETWORK_READY_TIMEOUT.code, run.await())
        assertEquals(3508L, currentTime)
    }

    @Test fun readinessDoesNotDelayOrRetryRealFastFailure() = runTest {
        val network = MutableStateFlow(0L)
        val result = async { measureControlProbe(3508, { currentTime }, network) {
            assertEquals(3388, it.remainingMs()); delay(35); ControlProbeFailure.RESET.code
        } }
        advanceTimeBy(120); network.value = 1
        assertEquals(ControlProbeFailure.RESET.code, result.await()); assertEquals(155L, currentTime)
    }

    @Test fun resetAfterAdmissionCancelsOldProbeAndWaitsForResetInSameBudget() = runTest {
        val recovery = NetworkRecovery<Int>(this, { currentTime }, { true }, { false }) { delay(200); true }
        recovery.network(1, "first"); recovery.started()
        val budgets = mutableListOf<Int>(); var released = false
        val result = async { measureControlProbe(3508, { currentTime }, recovery.probeNetwork) {
            budgets += it.remainingMs()
            if (budgets.size == 1) try { awaitCancellation() } finally { released = true }
            assertTrue(released); 17
        } }
        advanceTimeBy(150); recovery.networkChanging(); recovery.network(2, "next")
        assertEquals(17, result.await()); assertEquals(listOf(3508, 2658), budgets)
    }

    @Test fun ioQueueAndNetworkShare3508EvenWhenWorkerNeverCompletes() = runTest {
        var stopped = false
        val result = measureControlProbe(3508, { currentTime }, MutableStateFlow(1L)) { budget ->
            delay(400); assertEquals(3108, budget.remainingMs())
            try { awaitCancellation() } finally { stopped = true }
        }
        assertEquals(ControlProbeFailure.TIMEOUT.code, result)
        assertEquals(3508L, currentTime); assertTrue(stopped)
    }

    @Test fun oldFailureCannotWinEvenIfReadinessFlipsTwiceBeforeCollectorRuns() = runTest {
        val network = MutableStateFlow(1L); var count = 0
        val result = measureControlProbe(3508, { currentTime }, network) {
            if (++count == 1) { network.value = 0L; network.value = 2L; ControlProbeFailure.CLOSED.code } else 31
        }
        assertEquals(31, result); assertEquals(2, count)
    }
}
