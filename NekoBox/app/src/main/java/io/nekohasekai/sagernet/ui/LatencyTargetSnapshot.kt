package io.nekohasekai.sagernet.ui

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Keep database order without retaining any decoded profile beyond a selection page. */
internal object LatencyTargetSnapshot {
    const val PAGE_SIZE = 128

    suspend fun <T> collect(
        orderedIds: List<Long>,
        load: (List<Long>) -> List<T>,
        eligibleIds: (List<T>) -> List<Long>,
    ): List<Long> = buildList {
        val context = currentCoroutineContext()
        var start = 0
        while (start < orderedIds.size) {
            context.ensureActive()
            val end = minOf(start + PAGE_SIZE, orderedIds.size)
            val page = orderedIds.subList(start, end)
            // Room's IN query does not preserve the supplied order.
            val eligible = eligibleIds(load(page)).toHashSet()
            context.ensureActive()
            for (id in page) if (id in eligible) add(id)
            start = end
        }
    }
}
