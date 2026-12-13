package io.nekohasekai.sagernet.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class EditorLogicalLinesTest {
    @Test
    fun multipleVisualRowOffsetsPointToTheSameLogicalLine() {
        val text = "long first line with a 🐱 inside\nsecond line\nthird line"
        val lines = EditorLogicalLines(text)
        val nextLine = text.indexOf('\n') + 1
        assertEquals(3, lines.count)
        assertEquals(1, lines.lineAt(0))
        assertEquals(1, lines.lineAt(text.indexOf("inside")))
        assertEquals(1, lines.lineAt(nextLine - 1))
        assertEquals(2, lines.lineAt(nextLine))
        assertEquals(3, lines.lineAt(text.length))
    }

    @Test
    fun emptyLinesCrLfAndTrailingNewlineAreCounted() {
        val lines = EditorLogicalLines("one\r\n\n")
        assertEquals(3, lines.count)
        assertEquals(1, lines.lineAt(4))
        assertEquals(2, lines.lineAt(5))
        assertEquals(3, lines.lineAt(6))
        assertEquals(1, EditorLogicalLines("").lineAt(0))
        assertEquals(1, EditorLogicalLines("").count)
    }
}
