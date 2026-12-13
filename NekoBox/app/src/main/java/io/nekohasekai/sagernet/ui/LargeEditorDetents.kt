package io.nekohasekai.sagernet.ui

import kotlin.math.roundToInt

/** Geometry of FlClash RS MG.6's managed-template sheet, independent of the IME. */
internal object LargeEditorDetents {
    const val INITIAL = 9f / 16f
    const val EDITING = 0.9f
    const val FLOAT_DP = 8
    const val MOVE_MS = 250L
    const val HEADER_FLING_DP_PER_SECOND = 100

    data class Frame(val top: Int, val floatInset: Int, val bottomPadding: Int)

    fun frame(
        height: Int, safeTop: Int, bottomOcclusion: Int, floatInset: Int,
        headerHeight: Int, expansion: Float,
    ): Frame {
        val available = (height - safeTop).coerceAtLeast(0)
        val frameHeight = (available * (INITIAL + (EDITING - INITIAL) * expansion)).roundToInt()
        val inset = (floatInset * (1f - expansion)).roundToInt().coerceIn(0, frameHeight)
        val padding = (bottomOcclusion - inset).coerceIn(0, (frameHeight - inset - headerHeight).coerceAtLeast(0))
        return Frame(height - frameHeight, inset, padding)
    }
}
