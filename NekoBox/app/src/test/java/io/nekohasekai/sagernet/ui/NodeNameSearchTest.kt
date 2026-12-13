package io.nekohasekai.sagernet.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NodeNameSearchTest {
    @Test fun `or branches and quoted requirements are distinct`() {
        val either = NodeNameSearch.compile("Singapore|iepl")
        val compound = NodeNameSearch.compile("Singapore\"iepl\"|Japan")
        assertTrue(either(listOf("Singapore 1")))
        assertTrue(either(listOf("Hong Kong IEPL")))
        assertFalse(compound(listOf("Singapore 1")))
        assertFalse(compound(listOf("Singapore 1", "IEPL")))
        assertFalse(compound(listOf("Hong Kong IEPL")))
        assertTrue(compound(listOf("Singapore IEPL 1")))
        assertTrue(compound(listOf("Japan 1")))
    }

    @Test fun `regex syntax and unfinished input remain usable`() {
        assertTrue(NodeNameSearch.compile("^([A-B]|C)-[0-9]+$")(listOf("B-123")))
        assertTrue(NodeNameSearch.compile("A\\|B")(listOf("A|B")))
        assertTrue(NodeNameSearch.compile("A[")(listOf("A[")))
        assertTrue(NodeNameSearch.compile("A\"link")(listOf("A link test")))
        assertFalse(NodeNameSearch.compile("(a+)+z")(listOf("a".repeat(8000))))
    }

    @Test fun `filter is literal and hiding failed leaves untested and successful visible`() {
        val words = NodeNameSearch.keywords("# comment\nOfficial, GitHub\uFF0Crenew\u3001[info]\n")
        assertEquals(listOf("Official", "GitHub", "renew", "[info]"), words)
        assertTrue(NodeNameSearch.hidden("Go to github", words))
        assertFalse(NodeNameSearch.hidden("info JP", words))
        assertEquals(listOf(2, 3), (0..3).filter(NodeNameSearch::isFailed))
    }

    @Test fun `filter toggle rejects blank comment and delimiter only templates`() {
        for (text in listOf("", "  \n  ", " # example\n\n", ",，、\n")) {
            assertNull(NodeFilterPolicy.toggledState(false) { NodeNameSearch.keywords(text) })
        }
    }

    @Test fun `enabled filter uses the saved keywords and disabling leaves those keywords untouched`() {
        val saved = { NodeNameSearch.keywords("# comment\nrenew，[info]") }
        assertEquals(true, NodeFilterPolicy.toggledState(false, saved))
        val names = listOf("Renew now", "jp 01", "[INFO] next", "info SG")
        val blocked = NodeFilterPolicy.activeKeywords(true, saved)
        assertEquals(listOf("jp 01", "info SG"), names.filterNot { NodeNameSearch.hidden(it, blocked) })
        assertEquals(false, NodeFilterPolicy.toggledState(true) { error("Disabling must not need a readable template") })
        assertTrue(NodeFilterPolicy.activeKeywords(false) { error("Disabled filters must not read the template") }.isEmpty())
        assertEquals(listOf("renew", "[info]"), saved())
    }
}
