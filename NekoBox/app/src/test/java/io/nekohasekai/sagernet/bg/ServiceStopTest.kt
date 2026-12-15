package io.nekohasekai.sagernet.bg

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.ExperimentalCoroutinesApi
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

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun stopCancelsStartupAndWaitsForResetBeforeClosing() = runTest {
        val events = mutableListOf<String>()
        val finishReset = CompletableDeferred<Unit>()
        val connecting = launch {
            try { awaitCancellation() } finally { events += "startup canceled" }
        }
        val reset = launch { finishReset.await(); events += "reset complete" }
        runCurrent()
        val stopping = launch {
            assertTrue(stopCoreInOrder(connecting, reset) { events += "core closed" }.isSuccess)
        }
        runCurrent()
        assertEquals(listOf("startup canceled"), events)
        assertFalse(stopping.isCompleted)
        finishReset.complete(Unit)
        stopping.join()
        assertEquals(listOf("startup canceled", "reset complete", "core closed"), events)
    }

    @Test
    fun coreFailurePreventsRestart() = runTest {
        val failure = IllegalStateException("closeCore")
        val result = stopCoreInOrder(null, null) { throw failure }
        assertTrue(result.exceptionOrNull() === failure)
    }
}
