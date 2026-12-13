package io.nekohasekai.sagernet.utils

import kotlin.math.pow

internal object ThemeColor {
    // Legacy preset IDs are positive. Keep the opaque ARGB in the same preference so
    // saving a custom color is atomic, including black and white.
    fun customSelection(rgb: Int): Int = rgb or 0xff000000.toInt()

    fun customColor(selection: Int): Int? = selection.takeIf { it ushr 24 == 0xff }

    fun readPalette(saved: String?): List<Int> = saved.orEmpty().split(',').mapNotNull { value ->
        value.toIntOrNull()?.let(::customColor)
    }.distinct()

    fun writePalette(colors: List<Int>): String = colors.mapNotNull(::customColor).distinct().joinToString(",")

    fun contrastingInk(background: Int): Int =
        if (luminance(background) > 0.1791287847) 0xff000000.toInt() else 0xffffffff.toInt()

    private fun luminance(color: Int): Double {
        fun linear(shift: Int): Double {
            val channel = (color ushr shift and 0xff) / 255.0
            return if (channel <= 0.04045) channel / 12.92 else ((channel + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * linear(16) + 0.7152 * linear(8) + 0.0722 * linear(0)
    }
}
