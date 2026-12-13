package io.nekohasekai.sagernet.ui

import java.util.regex.Matcher
import java.util.regex.Pattern
import java.util.regex.PatternSyntaxException

/** Change records use UTF-16 offsets, like Android's Editable. */
internal class ConfigEditHistory {
    data class Change(val start: Int, val before: String, val after: String) {
        val size get() = before.length + after.length
    }

    private val undo = ArrayDeque<Change>()
    private val redo = ArrayDeque<Change>()
    private var undoSize = 0
    val canUndo get() = undo.isNotEmpty()
    val canRedo get() = redo.isNotEmpty()

    fun clear() {
        undo.clear()
        redo.clear()
        undoSize = 0
    }

    fun record(change: Change) {
        if (change.before == change.after) return
        redo.clear()
        if (change.size > MAX_CHARS) {
            clear()
            return
        }
        pushUndo(change)
    }

    private fun pushUndo(change: Change) {
        while (undo.size >= 100 || undoSize + change.size > MAX_CHARS) undoSize -= undo.removeFirst().size
        undo.addLast(change)
        undoSize += change.size
    }

    fun undo(): Change? = undo.removeLastOrNull()?.let {
        undoSize -= it.size
        redo.addLast(it)
        Change(it.start, it.after, it.before)
    }

    fun redo(): Change? = redo.removeLastOrNull()?.also(::pushUndo)

    companion object {
        private const val MAX_CHARS = 16 * 1024 * 1024
    }
}

internal class ConfigEditorSearch(private val query: Query) {
    data class Query(
        val text: String,
        val caseSensitive: Boolean = false,
        val wholeWord: Boolean = false,
        val regex: Boolean = false,
    )

    data class Match(val start: Int, val end: Int)

    class InvalidReplacement : IllegalArgumentException()
    class OutputTooLarge : IllegalArgumentException()

    /** Sorted, non-overlapping UTF-16 offsets. Fixed-width literal matches only need starts. */
    class Matches internal constructor(private val literalWidth: Int) {
        private val stride = if (literalWidth == 0) 2 else 1
        private val chunks = ArrayList<IntArray>()
        var size: Int = 0
            private set

        internal fun add(start: Int, end: Int) {
            if (size % CHUNK_SIZE == 0) chunks.add(IntArray(CHUNK_SIZE * stride))
            val offset = (size % CHUNK_SIZE) * stride
            chunks.last()[offset] = start
            if (stride == 2) chunks.last()[offset + 1] = end
            size++
        }

        private fun start(index: Int): Int = chunks[index / CHUNK_SIZE][index % CHUNK_SIZE * stride]

        operator fun get(index: Int): Match {
            require(index in 0 until size)
            val start = start(index)
            val end = if (stride == 1) start + literalWidth
                else chunks[index / CHUNK_SIZE][index % CHUNK_SIZE * stride + 1]
            return Match(start, end)
        }

        private fun lowerBound(offset: Int): Int {
            var low = 0
            var high = size
            while (low < high) {
                val mid = (low + high) ushr 1
                if (start(mid) < offset) low = mid + 1 else high = mid
            }
            return low
        }

        fun selected(left: Int, right: Int): Int? {
            if (left == right) return null // A bare caret is not a selected zero-width match.
            val index = lowerBound(left)
            return index.takeIf { it < size && get(it) == Match(left, right) }
        }

        /** Visits clipped, line-relative ranges without scanning off-screen matches. */
        inline fun forEachOnLine(lineStart: Int, lineEnd: Int, add: (Int, Int) -> Unit) {
            if (lineStart >= lineEnd) return
            var index = (lowerBound(lineStart) - 1).coerceAtLeast(0)
            while (index < size) {
                val match = get(index++)
                if (match.start >= lineEnd) break
                val start = maxOf(match.start, lineStart)
                val end = minOf(match.end, lineEnd)
                if (start < end) add(start - lineStart, end - lineStart)
            }
        }

        fun navigate(offset: Int, backwards: Boolean, current: Int? = null): Int? {
            if (size == 0) return null
            if (current != null) return (current + (if (backwards) -1 else 1) + size) % size
            val insertionPoint = lowerBound(offset)
            return if (backwards) (insertionPoint + size - 1) % size else insertionPoint % size
        }

        private companion object {
            const val CHUNK_SIZE = 1024
        }
    }

    private val regex = if (query.regex && query.text.isNotEmpty()) compileRegex() else null

    private class CompiledRegex(val pattern: Pattern, val hasWordBoundaries: Boolean = false)

    private fun compileRegex(): CompiledRegex {
        val flags = Pattern.MULTILINE or
            (if (query.caseSensitive) 0 else Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CASE)
        val original = Pattern.compile(query.text, flags)
        if (!query.wholeWord) return CompiledRegex(original)
        // Let alternatives backtrack against the word boundary rather than filtering only the first hit.
        val word = "[\\p{L}\\p{Nd}\\p{M}\\p{Pc}]"
        // A trailing (?x) comment or an unclosed \Q quote can absorb the wrapper's suffix.
        for (suffix in listOf("", "\n", "\\E")) {
            try {
                return CompiledRegex(Pattern.compile("(?<!$word)(?:${query.text}$suffix)(?!$word)", flags), true)
            } catch (_: PatternSyntaxException) {
                // The standalone expression compiled, so try the next wrapper.
            }
        }
        return CompiledRegex(original)
    }

    fun findAll(text: String, checkActive: () -> Unit = {}): Matches =
        Matches(if (regex == null) query.text.length else 0).also { matches ->
            visit(text, checkActive) { start, end, _ ->
                matches.add(start, end)
                true
            }
        }

    fun replacementAt(
        text: String, match: Match, replacement: String, maxLength: Int, checkActive: () -> Unit = {},
    ): String {
        val available = maxLength - (text.length - (match.end - match.start))
        if (available < 0) throw OutputTooLarge()
        if (regex == null) {
            if (replacement.length > available) throw OutputTooLarge()
            return replacement
        }
        // Replay from the beginning to retain the original matcher context (e.g. \G and lookarounds).
        var output: String? = null
        visit(text, checkActive) { start, end, matcher ->
            if (start == match.start && end == match.end) {
                val builder = StringBuilder()
                appendReplacement(builder, text, replacement, matcher, available, checkActive)
                output = builder.toString()
            }
            start < match.start
        }
        return checkNotNull(output)
    }

    /** Build once, leaving the original snapshot untouched on cancellation, invalid input or overflow. */
    fun replaceAll(
        text: String, replacement: String, maxLength: Int, matches: Matches? = null, checkActive: () -> Unit = {},
    ): String? {
        var output: StringBuilder? = null
        var consumed = 0
        fun appendMatch(start: Int, end: Int, matcher: Matcher?): Boolean {
            val builder = output ?: StringBuilder(minOf(text.length, maxLength)).also { output = it }
            appendBounded(builder, text, consumed, start, maxLength)
            appendReplacement(builder, text, replacement, matcher, maxLength, checkActive)
            consumed = end
            return true
        }
        if (regex == null && matches != null) {
            for (index in 0 until matches.size) {
                if (index % 1024 == 0) checkActive()
                val match = matches[index]
                appendMatch(match.start, match.end, null)
            }
        } else {
            visit(text, checkActive, ::appendMatch)
        }
        checkActive()
        return output?.let {
            appendBounded(it, text, consumed, text.length, maxLength)
            it.toString()
        }
    }

    private fun visit(text: String, checkActive: () -> Unit, onMatch: (Int, Int, Matcher?) -> Boolean) {
        if (query.text.isEmpty()) return
        checkActive()
        if (regex != null) {
            val matcher = regex.pattern.matcher(CheckedText(text, checkActive))
            while (matcher.find()) {
                checkActive()
                val start = matcher.start()
                val end = matcher.end()
                if (!splitsSurrogate(text, start) && !splitsSurrogate(text, end) &&
                    (regex.hasWordBoundaries || isWordMatch(text, start, end)) && !onMatch(start, end, matcher)) break
            }
        } else if (!query.caseSensitive && query.text.all { it.code < 128 }) {
            // Horspool skips most positions without allocating a lowercased document.
            val needle = query.text.map(::foldAscii).toIntArray()
            val last = needle.lastIndex
            val shifts = IntArray(128) { needle.size }
            for (index in 0 until last) shifts[needle[index]] = last - index
            val finalStart = text.length - needle.size
            var start = 0
            while (start <= finalStart) {
                checkActive()
                val stop = minOf(finalStart + 1, start + 8192)
                while (start < stop) {
                    val trailing = foldAscii(text[start + last])
                    if (trailing == needle[last]) {
                        var index = last - 1
                        while (index >= 0 && foldAscii(text[start + index]) == needle[index]) index--
                        val end = start + needle.size
                        if (index < 0 && isWordMatch(text, start, end)) {
                            if (!onMatch(start, end, null)) return
                            start = end
                            continue
                        }
                    }
                    start += if (trailing < 128) shifts[trailing] else needle.size
                }
            }
        } else if (!query.caseSensitive) {
            val finalStart = text.length - query.text.length
            var next = 0
            while (next <= finalStart) {
                checkActive()
                val stop = minOf(finalStart + 1, next + 8192)
                val part = text.substring(next, stop + query.text.length - 1)
                var from = 0
                while (from < stop - next) {
                    val match = part.indexOf(query.text, from, ignoreCase = true)
                    if (match < 0) break
                    val start = next + match
                    val end = start + query.text.length
                    if (isWordMatch(text, start, end)) {
                        if (!onMatch(start, end, null)) return
                        from = match + query.text.length
                    } else from = match + 1
                }
                next += maxOf(stop - next, from)
            }
        } else {
            // String.indexOf uses the runtime's optimized case-sensitive search.
            val lastStart = text.length - query.text.length
            var next = 0
            while (next <= lastStart) {
                checkActive()
                val start = text.indexOf(query.text, next)
                if (start < 0) break
                val end = start + query.text.length
                if (isWordMatch(text, start, end)) {
                    if (!onMatch(start, end, null)) return
                    next = end
                } else next = start + 1
            }
        }
        checkActive()
    }

    private fun foldAscii(char: Char): Int = when (char) {
        in 'A'..'Z' -> char.code + 32
        in '\u0000'..'\u007f' -> char.code
        else -> char.uppercaseChar().lowercaseChar().code
    }

    // Some regex runtimes (including the JVM) can poll during a backtracking step. Android's
    // native matcher snapshots this sequence, so the checks between calls to find are also needed.
    private class CheckedText(private val text: String, private val checkActive: () -> Unit) : CharSequence {
        private var reads = 0
        override val length get() = text.length
        override fun get(index: Int): Char {
            if (++reads % 1024 == 0) checkActive()
            return text[index]
        }
        override fun subSequence(startIndex: Int, endIndex: Int) = text.subSequence(startIndex, endIndex)
        override fun toString() = text
    }

    private fun splitsSurrogate(text: String, offset: Int): Boolean = offset in 1 until text.length &&
        Character.isHighSurrogate(text[offset - 1]) && Character.isLowSurrogate(text[offset])

    private fun isWordMatch(text: String, start: Int, end: Int): Boolean = !query.wholeWord || (
        (start == 0 || !isWord(text.codePointBefore(start))) &&
            (end == text.length || !isWord(text.codePointAt(end)))
        )

    private fun isWord(codePoint: Int): Boolean = Character.isLetterOrDigit(codePoint) ||
        when (Character.getType(codePoint)) {
            Character.NON_SPACING_MARK.toInt(), Character.COMBINING_SPACING_MARK.toInt(),
            Character.ENCLOSING_MARK.toInt(), Character.CONNECTOR_PUNCTUATION.toInt() -> true
            else -> false
        }

    // In regex mode $0, $1, ... expand captures, and a backslash quotes the next character.
    // Expand directly into the bounded builder, including repeated references to a large capture.
    private fun appendReplacement(
        output: StringBuilder, source: String, replacement: String, matcher: Matcher?, limit: Int,
        checkActive: () -> Unit,
    ) {
        if (matcher == null) {
            appendBounded(output, replacement, 0, replacement.length, limit)
            return
        }
        var i = 0
        while (i < replacement.length) {
            if (i % 1024 == 0) checkActive()
            when (replacement[i++]) {
                '\\' -> {
                    if (i == replacement.length) throw InvalidReplacement()
                    appendBounded(output, replacement, i, i + 1, limit)
                    i++
                }
                '$' -> {
                    if (i == replacement.length || replacement[i] !in '0'..'9') throw InvalidReplacement()
                    var group = replacement[i++] - '0'
                    if (group > matcher.groupCount()) throw InvalidReplacement()
                    while (i < replacement.length && replacement[i] in '0'..'9') {
                        val next = group.toLong() * 10 + (replacement[i] - '0')
                        if (next > matcher.groupCount()) break
                        group = next.toInt()
                        i++
                    }
                    val start = matcher.start(group)
                    val end = matcher.end(group)
                    if (start >= 0) appendBounded(output, source, start, end, limit)
                }
                else -> appendBounded(output, replacement, i - 1, i, limit)
            }
        }
    }

    private fun appendBounded(output: StringBuilder, text: String, start: Int, end: Int, limit: Int) {
        if (output.length.toLong() + end - start > limit) throw OutputTooLarge()
        output.append(text, start, end)
    }
}
