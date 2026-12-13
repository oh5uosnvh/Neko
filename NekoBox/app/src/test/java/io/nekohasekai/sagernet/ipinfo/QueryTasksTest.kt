package io.nekohasekai.sagernet.ipinfo

import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class QueryTasksTest {
    @Test fun replacementCannotClearNewSpinnerOrCancelSibling() = runTest {
        val tasks = QueryTasks<String>(this, {})
        val done = mutableListOf<String>()
        fun start(key: String, wait: Long, mark: String) = tasks.run(key, { fail() }) { delay(wait); done += mark }
        start("entry", 30, "old"); start("exit", 2, "exit"); runCurrent()
        start("entry", 8, "new"); runCurrent(); advanceTimeBy(3); runCurrent()
        assertTrue(tasks.isBusy); assertTrue(tasks.busy("entry")); assertFalse(tasks.busy("exit")); assertEquals(listOf("exit"), done)
        advanceUntilIdle(); assertFalse(tasks.isBusy); assertFalse(tasks.busy("entry")); assertEquals(listOf("exit", "new"), done)
    }
    @Test fun deadlineIsTenSecondsNotPerSequentialRequest() = runTest {
        val tasks = QueryTasks<String>(this, {}); var failed = false
        tasks.run("entry", { failed = true }) { delay(6000); delay(6000); fail("past deadline") }
        advanceTimeBy(9999); assertFalse(failed); assertTrue(tasks.busy("entry"))
        advanceTimeBy(1); runCurrent(); assertTrue(failed); assertFalse(tasks.busy("entry"))
    }
    @Test fun longerBatchDeadlineLetsQueuedWorkRun() = runTest {
        val tasks = QueryTasks<String>(this, {}, timeoutMs = 10_000L); var finished = false
        tasks.run("entry", 60_000L, { fail("batch deadline should not expire") }) { delay(24_000L); finished = true }
        advanceTimeBy(23_999); runCurrent(); assertFalse(finished)
        advanceTimeBy(1); runCurrent(); assertTrue(finished)
    }
    @Test fun dismissCancelsInsteadOfRenderingTimeout() = runTest {
        val scope = CoroutineScope(coroutineContext + Job()); val tasks = QueryTasks<String>(scope, {})
        tasks.run("exit", { fail("dismissal is not a result") }) { awaitCancellation() }; runCurrent()
        scope.cancel(); runCurrent(); assertFalse(tasks.busy("exit"))
    }
}
