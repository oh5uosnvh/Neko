package io.nekohasekai.sagernet.group

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class NodeFileSelectionTest {
    @Test fun mixedResultCapturesOneTargetAndCommitsInPickerOrder() = runBlocking {
        val files = listOf("a.yaml", "unreadable", "unknown", "subscription", "b.zip")
        val visited = mutableListOf<String>()
        var captures = 0L
        val result = NodeFileSelection.process(files, { ++captures }) { file, id, single ->
            assertFalse(single)
            assertEquals(1L, id)
            visited += file
            when (file) {
                "a.yaml" -> 2
                "unreadable" -> throw IOException()
                "unknown" -> 0
                "subscription" -> throw IllegalArgumentException()
                else -> 3
            }
        }
        assertEquals(files, visited)
        assertEquals(1L, captures)
        assertEquals(NodeFileSelection.Result(1, 2, 5, 3), result)
    }

    @Test fun allInvalidIsOneZeroSuccessResult() = runBlocking {
        val result = NodeFileSelection.process(listOf(0, 1), { 42L }) { file, _, _ ->
            if (file == 0) throw IOException() else 0
        }
        assertEquals(NodeFileSelection.Result(42, 0, 0, 2), result)
    }

    @Test fun singleSelectionKeepsSourceModeAndSpecialFailures() = runBlocking {
        val result = NodeFileSelection.process(listOf(1), { 7L }) { _, _, single ->
            assertTrue(single)
            3
        }
        assertEquals(NodeFileSelection.Result(7, 1, 3, 0), result)
        val redirect = RuntimeException()
        val thrown = runCatching { NodeFileSelection.process(listOf(1), { 7L }) { _, _, _ -> throw redirect } }
        assertSame(redirect, thrown.exceptionOrNull())
    }

    @Test fun cancelledPickerDoesNotEvenResolveTarget() = runBlocking {
        assertNull(NodeFileSelection.process(emptyList<Int>(), { error("selected target") }) { _, _, _ -> error("opened") })
    }

    @Test fun cancellationDuringReadIsNotASkip() = runBlocking {
        val visited = mutableListOf<Int>()
        val error = runCatching {
            NodeFileSelection.process(listOf(1, 2, 3), { 1L }) { file, _, _ ->
                visited += file
                if (file == 2) throw CancellationException()
                1
            }
        }.exceptionOrNull()
        assertTrue(error is CancellationException)
        assertEquals(listOf(1, 2), visited)
    }
}
