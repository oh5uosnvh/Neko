package io.nekohasekai.sagernet.bg

import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ServiceStopTest {
    @Test
    fun closeInOrderRunsEveryStepAndPreservesFailures() {
        val events = mutableListOf<String>()
        val first = IllegalStateException("tun")
        val result = closeInOrder(
            { events += "tun"; throw first },
            { events += "looper"; throw IllegalArgumentException("looper") },
            { events += "core" },
        )

        assertEquals(listOf("tun", "looper", "core"), events)
        assertFalse(result.isSuccess)
        assertTrue(result.exceptionOrNull() === first)
        assertEquals(1, first.suppressed.size)
    }

    @Test
    fun stopRetriesTunnelAfterConnectingPublishesBox() = runTest {
        val events = mutableListOf<String>()
        val connecting = launch { awaitCancellation() }
        val reset = launch {
            connecting.join()
            events += "reset"
        }
        var closeAttempts = 0

        val result = stopCoreInOrder(
            connecting,
            reset,
            closeTunnel = {
                closeAttempts++
                events += "tun$closeAttempts"
                closeAttempts > 1
            },
            closeCore = { events += "core" },
        )

        assertTrue(result.isSuccess)
        assertEquals(listOf("tun1", "reset", "tun2", "core"), events)
    }

    @Test
    fun tunnelFailureDoesNotSkipCoreCleanup() = runTest {
        val events = mutableListOf<String>()
        val failure = IllegalStateException("closeTun")
        val result = stopCoreInOrder(
            connectingJob = null,
            resetJob = null,
            closeTunnel = { events += "tun"; throw failure },
            closeCore = { events += "core" },
        )

        assertFalse(result.isSuccess)
        assertEquals(listOf("tun", "tun", "core"), events)
        assertTrue(result.exceptionOrNull() === failure)
    }
}
