package io.nekohasekai.sagernet.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LargeEditorDetentsTest {
    @Test fun framesMatchFlClashAndDoNotMeasureFractionsAgainstTheResizedImeArea() {
        val initial = LargeEditorDetents.frame(800, 26, 10, 8, 78, 0f)
        assertEquals(LargeEditorDetents.Frame(365, 8, 2), initial)
        val expanded = LargeEditorDetents.frame(800, 26, 0, 8, 78, 1f)
        assertEquals(LargeEditorDetents.Frame(103, 0, 0), expanded)
        assertEquals(expanded.copy(bottomPadding = 280), LargeEditorDetents.frame(800, 26, 280, 8, 78, 1f))
        assertEquals(initial.copy(bottomPadding = 272), LargeEditorDetents.frame(800, 26, 280, 8, 78, 0f))
    }

    @Test fun detentProgressRaisesTheHeaderAndRemovesFloatingMarginsMonotonically() {
        val frames = (0..10).map { LargeEditorDetents.frame(800, 26, 120, 8, 78, it / 10f) }
        frames.zipWithNext().forEach { (a, b) ->
            assertTrue(b.top < a.top)
            assertTrue(b.floatInset <= a.floatInset)
            assertEquals(120, a.floatInset + a.bottomPadding)
        }
        assertEquals(250L, LargeEditorDetents.MOVE_MS)
    }

    @Test fun keyboardPaddingIsClampedSoShortWindowsCannotEatTheHeader() {
        assertEquals(LargeEditorDetents.Frame(60, 0, 162), LargeEditorDetents.frame(300, 33, 275, 8, 78, 1f))
        assertEquals(LargeEditorDetents.Frame(44, 0, 0), LargeEditorDetents.frame(44, 46, 500, 8, 78, 0f))
    }
}
