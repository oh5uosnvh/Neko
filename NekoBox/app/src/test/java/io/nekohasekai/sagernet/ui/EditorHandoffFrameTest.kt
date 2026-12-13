package io.nekohasekai.sagernet.ui

import kotlin.math.abs
import org.junit.Assert.*
import org.junit.Test

class EditorHandoffFrameTest {
    @Test fun editorOverlayCompositesTheDrawerCurvesOnOneOpaqueWindow() {
        val frames = (0..100).map { ConfigurationEditorMotion.Frame.at(it / 100f) }
        assertEquals(ConfigurationEditorMotion.Frame(1f, 255, 255, UiPageMotion.MIN_SCALE), frames.first())
        assertEquals(ConfigurationEditorMotion.Frame(UiPageMotion.MIN_SCALE, 0, 0, 1f), frames.last())
        for ((a, b) in frames.zipWithNext()) {
            assertTrue(b.oldScale <= a.oldScale && b.oldAlpha <= a.oldAlpha)
            assertTrue(b.newScale >= a.newScale && b.canvasAlpha <= a.canvasAlpha)
        }
        // Actual compositing order: old pixels above a canvas scrim above incoming content.
        // Its contribution must match ☰'s incoming view below the fading outgoing view.
        frames.forEachIndexed { step, frame ->
            val fraction = step / 100f
            val actual = (1 - frame.oldAlpha / 255f) * (1 - frame.canvasAlpha / 255f)
            val expected = UiPageMotion.progress(fraction) * UiPageMotion.incomingAlpha(fraction)
            assertTrue("frame $step: $actual vs $expected", abs(actual - expected) < .008f)
        }
        assertTrue(frames.any { it.oldAlpha in 1..254 && it.canvasAlpha in 1..254 })
    }
}
