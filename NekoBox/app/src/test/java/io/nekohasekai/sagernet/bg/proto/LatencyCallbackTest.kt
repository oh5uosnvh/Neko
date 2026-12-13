package io.nekohasekai.sagernet.bg.proto

import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LatencyCallbackTest {
    @Test fun firstAnswerWinsOverRepeatedCallbackAndRegistrationFailure() = runBlocking {
        assertEquals("answer", awaitLatencyCallback<String>({}) { complete ->
            complete("answer")
            complete(null)
            throw IllegalStateException("late registration failure")
        })
        assertNull(awaitLatencyCallback<String>({}) { throw IllegalStateException("registration failed") })
    }

    @Test fun cancellationClosesSourceAndIgnoresReentrantAndLateCallbacks() = runBlocking {
        lateinit var complete: (String?) -> Unit
        var cancelled = 0
        var published: String? = null
        val job = launch {
            published = awaitLatencyCallback({
                cancelled++
                complete("from cancel")
            }) { complete = it }
        }
        yield()
        job.cancelAndJoin()
        complete("late")
        complete("duplicate")
        assertEquals(1, cancelled)
        assertNull(published)
    }
}
