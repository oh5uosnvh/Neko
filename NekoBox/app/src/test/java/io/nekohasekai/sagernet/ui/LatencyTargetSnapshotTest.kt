package io.nekohasekai.sagernet.ui

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LatencyTargetSnapshotTest {
    @Test fun keepsInputOrderAcrossPagesDespiteUnorderedRowsAndDeletions() = runBlocking {
        val ids = (1L..401L).toList()
        val batches = mutableListOf<List<Long>>()
        val result = LatencyTargetSnapshot.collect(ids, load = { page ->
            batches += page.toList()
            page.reversed().filterNot { it % 11 == 0L }
        }) { rows -> rows.filter { it % 2 == 0L } }
        assertEquals(ids.filter { it % 2 == 0L && it % 11 != 0L }, result)
        assertEquals(ids, batches.flatten())
        assertEquals(listOf(128, 128, 128, 17), batches.map(List<Long>::size))
    }

    @Test fun noWorkForEmptyGroupAndNoNewPagesAfterCancellation() = runBlocking {
        var calls = 0
        assertEquals(emptyList<Long>(), LatencyTargetSnapshot.collect(emptyList(), load = { page ->
            calls++
            page
        }) { it })
        assertEquals(0, calls)
        val job = Job()
        val failed = runCatching {
            withContext(job) {
                LatencyTargetSnapshot.collect((1L..300L).toList(), load = { page ->
                    calls++
                    coroutineContext.cancel()
                    page
                }) { it }
            }
        }
        assertTrue(failed.exceptionOrNull() is CancellationException)
        assertEquals(1, calls)
    }
}
