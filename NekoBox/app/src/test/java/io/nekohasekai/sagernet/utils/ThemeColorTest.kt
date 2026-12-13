package io.nekohasekai.sagernet.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ThemeColorTest {
    @Test fun paletteKeepsDistinctCustomColorsInInsertionOrder() {
        val black = 0xff000000.toInt()
        val white = 0xffffffff.toInt()
        val rose = 0xff4d3e43.toInt()
        assertEquals(listOf(rose, black, white), ThemeColor.readPalette(
            ThemeColor.writePalette(listOf(rose, black, rose, Theme.RED, white)),
        ))
        assertEquals(listOf(black, rose), ThemeColor.readPalette("broken,$black,7,$rose,$black"))
        assertEquals(emptyList<Int>(), ThemeColor.readPalette(null))
    }

    @Test fun opaqueColorsRoundTripWithoutCollidingWithPresets() {
        for (preset in 0..Theme.BLACK) assertNull(ThemeColor.customColor(preset))
        for (rgb in listOf(0x000000, 0x000015, 0x12abef, 0xffffff)) {
            val stored = ThemeColor.customSelection(rgb)
            assertEquals(0xff000000.toInt() or rgb, ThemeColor.customColor(stored))
        }
        assertNull(ThemeColor.customColor(Int.MIN_VALUE))
    }

    @Test fun glyphUsesTheBetterContrastOnEitherSideOfTheLuminanceThreshold() {
        val black = 0xff000000.toInt()
        val white = 0xffffffff.toInt()
        assertEquals(white, ThemeColor.contrastingInk(black))
        assertEquals(black, ThemeColor.contrastingInk(white))
        assertEquals(black, ThemeColor.contrastingInk(0xffffeb3b.toInt()))
        assertEquals(white, ThemeColor.contrastingInk(0xff0000ff.toInt()))
        assertEquals(white, ThemeColor.contrastingInk(0xff757575.toInt()))
        assertEquals(black, ThemeColor.contrastingInk(0xff767676.toInt()))
    }
}
