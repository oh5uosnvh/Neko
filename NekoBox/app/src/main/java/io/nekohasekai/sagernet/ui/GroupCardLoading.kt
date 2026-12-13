package io.nekohasekai.sagernet.ui

/** First paint for cold groups is deliberately independent of the total card count. */
internal object GroupCardLoading {
    const val BATCH_SIZE = 30
    private const val WARM_LIMIT = BATCH_SIZE * 3

    /** Sorted ID prefix shown by RecyclerView vs. prefix with card entities hydrated eagerly. */
    data class Stage(val visibleThrough: Int, val hydrateThrough: Int)

    fun plan(size: Int, cold: Boolean): List<Stage> = buildList {
        val warmThrough = minOf(size, WARM_LIMIT)
        if (cold) {
            // 30, then another 30 as needed, then a final update. All remaining IDs
            // are available without inflating the far-offscreen cards and their beans.
            for (end in BATCH_SIZE..warmThrough step BATCH_SIZE) {
                if (end < warmThrough) add(Stage(end, end))
            }
        }
        add(Stage(size, warmThrough))
    }
}
