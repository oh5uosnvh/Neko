package io.nekohasekai.sagernet.group

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Process one picker result at a time. Only a single selection has a single original source. */
internal object NodeFileSelection {
    data class Result(val targetId: Long, val files: Int, val nodes: Int, val skipped: Int)

    suspend fun <T> process(
        selection: List<T>, selectTarget: () -> Long,
        append: suspend (file: T, targetId: Long, single: Boolean) -> Int,
    ): Result? {
        if (selection.isEmpty()) return null
        val job = currentCoroutineContext()
        job.ensureActive()
        val target = selectTarget()
        val single = selection.size == 1
        var files = 0
        var nodes = 0
        for (file in selection) {
            job.ensureActive()
            val count = try {
                append(file, target, single)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                job.ensureActive()
                if (single) throw e // Preserve subscription navigation and the single-file error UI.
                continue
            }
            if (count > 0) {
                files++
                nodes += count
            }
        }
        job.ensureActive()
        return Result(target, files, nodes, selection.size - files)
    }
}
