package io.nekohasekai.sagernet.widget

import org.junit.Assert.assertEquals
import org.junit.Test

class ChoiceMenuPlacementTest {
    @Test fun alignsLabelToTitleWithOrWithoutAnIconColumn() {
        assertEquals(18, choiceMenuLeft(0, 400, 180, 40, 22, rtl = false))
        assertEquals(74, choiceMenuLeft(0, 400, 180, 96, 22, rtl = false))
        assertEquals(146, choiceMenuLeft(0, 400, 180, 304, 22, rtl = true))
    }

    @Test fun clampsToBothEdgesOfAnInsetWindow() {
        assertEquals(100, choiceMenuLeft(100, 440, 200, 110, 22, rtl = false))
        assertEquals(240, choiceMenuLeft(100, 440, 200, 380, 22, rtl = false))
        assertEquals(100, choiceMenuLeft(100, 440, 200, 165, 22, rtl = true))
        assertEquals(240, choiceMenuLeft(100, 440, 200, 430, 22, rtl = true))
    }

    @Test fun capsLongListsToTheLargerSideSoThePlatformCanFlip() {
        assertEquals(120, choiceMenuHeight(120, 24, 600, 84, 144))
        assertEquals(120, choiceMenuHeight(120, 24, 600, 480, 540))
        assertEquals(456, choiceMenuHeight(800, 24, 600, 84, 144))
        assertEquals(456, choiceMenuHeight(800, 24, 600, 480, 540))
        assertEquals(60, choiceMenuHeight(800, 24, 200, 60, 140))
    }

    @Test fun boundsHeightForPartiallyVisibleRowsAndTinyWindows() {
        assertEquals(100, choiceMenuHeight(500, 24, 124, 124, 180))
        assertEquals(1, choiceMenuHeight(500, 24, 25, 20, 30))
    }
}
