package io.nekohasekai.sagernet.ui

/** Index Android Layout's UTF-16 offsets by hard line breaks, independent of visual wrapping. */
internal class EditorLogicalLines(text: CharSequence) {
    private val starts: IntArray = IntArray(1 + text.count { it == '\n' }).also { offsets ->
        var line = 1
        for (i in text.indices) {
            if (text[i] == '\n') offsets[line++] = i + 1
        }
    }
    val count: Int get() = starts.size

    fun lineAt(offset: Int): Int {
        val index = starts.binarySearch(offset.coerceAtLeast(0))
        return if (index >= 0) index + 1 else -index - 1
    }
}
