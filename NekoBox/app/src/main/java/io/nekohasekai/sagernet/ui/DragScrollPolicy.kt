package io.nekohasekai.sagernet.ui

/** Shared fixed-rate policy: edge distance and drag duration MUST NOT affect velocity. */
object DragScrollPolicy {
    const val MIN = 1f
    const val MAX = 10f
    const val DEFAULT = 2.5f

    fun normalize(value: Float): Float = if (value.isFinite()) value.coerceIn(MIN, MAX) else DEFAULT
    fun parse(text: String): Float? = text.trim().replace(',', '.').toFloatOrNull()
        ?.takeIf { it.isFinite() && it in MIN..MAX }
    fun pixels(maxPerFrame: Int, outOfBounds: Int, factor: Float): Int {
        if (outOfBounds == 0) return 0
        val safeFactor = if (factor.isFinite()) factor.coerceIn(.1f, 1f) else .5f
        val step = (maxPerFrame.coerceAtLeast(1) * safeFactor).toInt().coerceAtLeast(1)
        return if (outOfBounds > 0) step else -step
    }
}
