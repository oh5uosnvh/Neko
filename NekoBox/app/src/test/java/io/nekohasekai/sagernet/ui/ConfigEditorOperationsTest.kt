package io.nekohasekai.sagernet.ui

import io.nekohasekai.sagernet.ui.ConfigEditorSearch.Match
import io.nekohasekai.sagernet.ui.ConfigEditorSearch.Query
import java.util.concurrent.CancellationException
import java.util.regex.PatternSyntaxException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class ConfigEditorOperationsTest {
    @Test
    fun highlightRangesUseRealHitsAndClipAcrossLines() {
        val source = "name names\r\nlast name\nname end"
        val matches = ConfigEditorSearch(ConfigEditorSearch.Query("last name\\nname|\\bname\\b", regex = true)).findAll(source)

        fun ranges(start: Int, end: Int) = buildList {
            matches.forEachOnLine(start, end) { left, right -> add(left to right) }
        }

        assertEquals(listOf(0 to 4), ranges(0, 10))
        assertEquals(listOf(0 to 9), ranges(12, 21))
        assertEquals(listOf(0 to 4), ranges(22, source.length))
        assertEquals(emptyList<Pair<Int, Int>>(), ranges(26, source.length))
    }

    @Test
    fun searchWrapsBothWaysAndMatchesLiteralText() {
        val value = "β[a]\r\n[a]"
        val matches = ConfigEditorSearch(Query("[a]")).findAll(value)
        assertEquals(listOf(Match(1, 4), Match(6, 9)), matches.asList())
        assertEquals(1, matches.navigate(4, backwards = false))
        assertEquals(0, matches.navigate(9, backwards = false))
        assertEquals(1, matches.navigate(0, backwards = true))
        assertEquals(0, matches.navigate(5, backwards = true))
        assertEquals(2, ConfigEditorSearch(Query("[A]")).findAll(value).size)
        assertEquals(0, ConfigEditorSearch(Query("[A]", caseSensitive = true)).findAll(value).size)
        assertEquals(0, ConfigEditorSearch(Query("", regex = true)).findAll(value).size)
    }

    @Test
    fun wholeWordHonorsUnicodeMarksAndRegexAlternatives() {
        val text = "βCat cat CAT cat_ cat\u0301 (cat) კატა"
        val words = ConfigEditorSearch(Query("cat", wholeWord = true)).findAll(text)
        assertEquals(listOf("cat", "CAT", "cat"), words.asList().map { text.substring(it.start, it.end) })
        val engine = ConfigEditorSearch(Query("(ca|cat)", wholeWord = true, regex = true))
        assertEquals(listOf(Match(0, 3)), engine.findAll("cat cart").asList())
        assertEquals("[cat] cart", engine.replaceAll("cat cart", "[\$1]", 20))
    }

    @Test
    fun regexSupportsMultilineMatchesZeroWidthAndNumberedCaptures() {
        val text = "a\r\nb\r\nb"
        val engine = ConfigEditorSearch(Query("^(?=(b))", regex = true))
        val matches = engine.findAll(text)
        assertEquals(listOf(Match(3, 3), Match(6, 6)), matches.asList())
        assertNull(matches.selected(3, 3))
        assertEquals(0, matches.navigate(3, backwards = false))
        assertEquals(1, matches.navigate(3, backwards = false, current = 0))
        assertEquals(1, matches.navigate(3, backwards = true, current = 0))
        assertEquals("<b>", engine.replacementAt(text, matches[1], "<\$1>", 30))
        assertEquals("a\r\n<b>b\r\n<b>b", engine.replaceAll(text, "<\$1>", 30))
        val multiline = ConfigEditorSearch(Query("a\\R(b)", regex = true))
        assertEquals("b\r\nb", multiline.replaceAll(text, "\$1", 30))
    }

    @Test
    fun invalidPatternAndInvalidReplacementAreDistinct() {
        assertThrows(PatternSyntaxException::class.java) { ConfigEditorSearch(Query("[", regex = true)) }
        val search = ConfigEditorSearch(Query("(a)(b)?", regex = true))
        assertThrows(ConfigEditorSearch.InvalidReplacement::class.java) { search.replaceAll("a", "\$3", 20) }
        assertThrows(ConfigEditorSearch.InvalidReplacement::class.java) { search.replaceAll("a", "\\", 20) }
        assertEquals("a-a--\$1", search.replaceAll("a", "\$0-\$1-\$2-\\\$1", 20))
        assertThrows(ConfigEditorSearch.OutputTooLarge::class.java) { search.replaceAll("aa", "\$0\$0", 3) }
    }

    @Test
    fun regexCaseToggleAndCancellationDuringJvmScan() {
        val text = "Élan élan"
        assertEquals(2, ConfigEditorSearch(Query("é[a-z]+", regex = true)).findAll(text).size)
        assertEquals(1, ConfigEditorSearch(Query("é[a-z]+", regex = true, caseSensitive = true)).findAll(text).size)
        var checks = 0
        assertThrows(CancellationException::class.java) {
            ConfigEditorSearch(Query("[z]+", regex = true)).findAll("a".repeat(100_000)) {
                if (++checks == 3) throw CancellationException()
            }
        }
    }

    @Test
    fun missingLiteralSearchCanBeCancelledAndMatchesAcrossChunkBoundaries() {
        val text = "x".repeat(8191) + "aaAA"
        val engine = ConfigEditorSearch(Query("aa"))
        assertEquals(listOf(Match(8191, 8193), Match(8193, 8195)), engine.findAll(text).asList())
        var checks = 0
        assertThrows(CancellationException::class.java) {
            ConfigEditorSearch(Query("missing")).findAll("x".repeat(300_000)) {
                if (++checks == 4) throw CancellationException()
            }
        }
        assertEquals(4, checks)
    }

    @Test
    fun asciiSearchAgreesWithUnicodeCaseInsensitiveStringSearch() {
        val text = "\u212Ak \u0130i\u0131 \u017Fs AAAAA a-b".repeat(1000)
        for (query in listOf("k", "ik", "i", "s", "ss", "aaa", "a-B", "zz")) {
            val expected = mutableListOf<Match>()
            var offset = 0
            while (true) {
                val start = text.indexOf(query, offset, ignoreCase = true)
                if (start < 0) break
                offset = start + query.length
                expected += Match(start, offset)
            }
            assertEquals(expected, ConfigEditorSearch(Query(query)).findAll(text).asList())
        }
    }

    @Test
    fun largeDocumentsFindTailAndReplaceDenseMatches() {
        for (lines in listOf(30_000, 70_000)) {
            val line = "  - DOMAIN-SUFFIX,example.test,PROXY\r\n"
            val text = line.repeat(lines) + "tailMarker"
            val tailMatches = ConfigEditorSearch(Query("tailmarker")).findAll(text)
            assertEquals(Match(text.length - 10, text.length), tailMatches[0])
            val engine = ConfigEditorSearch(Query("PROXY", caseSensitive = true, wholeWord = true))
            val matches = engine.findAll(text)
            assertEquals(lines, matches.size)
            assertEquals(lines - 1, matches.navigate(0, backwards = true))
            assertEquals(line.replace("PROXY", "DIRECT").repeat(lines) + "tailMarker",
                engine.replaceAll(text, "DIRECT", 8 * 1024 * 1024, matches))
        }
    }

    @Test
    fun replaceAllIsLiteralNonOverlappingAndOneUndoStep() {
        val original = "\uFEFFaaa\r\n# keep\r\n"
        val updated = checkNotNull(ConfigEditorSearch(Query("aa")).replaceAll(original, "$", 30))
        assertEquals("\uFEFF\$a\r\n# keep\r\n", updated)
        val history = ConfigEditHistory()
        val replace = ConfigEditHistory.Change(0, original, updated)
        history.record(replace)
        assertEquals(ConfigEditHistory.Change(0, updated, original), history.undo())
        assertEquals(replace, history.redo())
        history.undo()
        history.record(ConfigEditHistory.Change(1, "a", "b"))
        assertNull(history.redo())
        assertNull(ConfigEditorSearch(Query("missing")).replaceAll(original, "", 30))
    }

    @Test(expected = ConfigEditorSearch.OutputTooLarge::class)
    fun replacementExpansionIsBounded() {
        ConfigEditorSearch(Query("a")).replaceAll("aaaa", "1234", 10)
    }

    private fun ConfigEditorSearch.Matches.asList() = List(size) { this[it] }
}
