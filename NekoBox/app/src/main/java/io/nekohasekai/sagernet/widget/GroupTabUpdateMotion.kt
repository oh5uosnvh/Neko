package io.nekohasekai.sagernet.widget

/** A reversible timeline: grow before revealing the ring, hide before shrinking. */
internal object GroupTabUpdateMotion {
    private const val SPLIT = .52f
    private const val ENTER_MS = 260L
    private const val EXIT_MS = 220L
    const val SLOT_DP = 17

    fun extension(progress: Float): Float = (progress / SPLIT).coerceIn(0f, 1f)
    fun ring(progress: Float): Float = ((progress - SPLIT) / (1f - SPLIT)).coerceIn(0f, 1f)
    fun target(updating: Boolean): Float = if (updating) 1f else 0f
    fun duration(from: Float, updating: Boolean): Long =
        ((if (updating) ENTER_MS else EXIT_MS) * kotlin.math.abs(from - target(updating)))
            .toLong().coerceAtLeast(1L)
}
