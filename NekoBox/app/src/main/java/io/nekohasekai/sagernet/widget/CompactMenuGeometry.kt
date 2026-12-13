package io.nekohasekai.sagernet.widget

/** Pixel-only geometry, shared by the real menu and JVM tests (no Android dependency). */
internal object CompactMenuGeometry {
    fun width(naturalContent: Int, surfacePadding: Int, minimum: Int, maximum: Int,
              viewport: Int, margin: Int): Int {
        val available = (viewport - 2 * margin).coerceAtLeast(1)
        val ceiling = maximum.coerceAtLeast(1).coerceAtMost(available)
        val floor = minimum.coerceAtLeast(1).coerceAtMost(ceiling)
        return (naturalContent + surfacePadding).coerceIn(floor, ceiling)
    }

    fun x(desired: Int, left: Int, right: Int, width: Int, margin: Int): Int {
        val safeMargin = margin.coerceAtMost(((right - left - width) / 2).coerceAtLeast(0))
        return desired.coerceIn(left + safeMargin, (right - width - safeMargin).coerceAtLeast(left + safeMargin))
    }
}
