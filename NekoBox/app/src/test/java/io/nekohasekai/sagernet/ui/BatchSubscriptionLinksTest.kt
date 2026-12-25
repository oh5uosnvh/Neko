package io.nekohasekai.sagernet.ui

import io.nekohasekai.sagernet.ui.BatchSubscriptionLinks.Result
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class BatchSubscriptionLinksTest {
    @Test fun trimsBlankLinesAndPreservesFirstOccurrenceAndOriginalUrl() {
        val first = "HTTPS://subscriptions.example/list?key=a%2Fb"
        val second = "http://[::1]:8080/config"
        val result = BatchSubscriptionLinks.parse(" \r\n  $first \r\n\n$second\r$first") as Result.Valid
        assertEquals(listOf(first, second), result.links)
        assertFalse(result.toString().contains(first))
    }

    @Test fun splitsPastedUrlsConcatenatedOnOneLineButKeepsOneUrlIntact() {
        val first = "https://one.example/sub?token=a"
        val second = "http://two.example/config#fragment"
        assertEquals("$first\n$second", BatchSubscriptionLinks.normalizePastedUrls(first + second))
        assertEquals(first, BatchSubscriptionLinks.normalizePastedUrls(first))
        assertEquals("label $first\n$second", BatchSubscriptionLinks.normalizePastedUrls("label $first$second"))
        assertEquals(listOf(first, second), (BatchSubscriptionLinks.parse(first + second) as Result.Valid).links)
    }

    @Test fun invalidLineReportsOnlyLineNumber() {
        val invalid = listOf(
            "ftp://subscriptions.example/list", "https:///subscriptions.example/list", "https://",
            "https://example.com:65536/sub", "https://example.com/token%GG", "https://example.com\\path",
            "https://example.com/with space", "https://example.com/a\u0000b", "https://x.example/with space",
        )
        for (link in invalid) {
            val result = BatchSubscriptionLinks.parse("https://example.com/sub\n\n$link")
            assertEquals(Result.InvalidLine(3), result)
            assertFalse(result.toString().contains(link))
        }
    }

    @Test fun enforcesCountIndividualLengthAndTotalInputLimits() {
        val prefix = "https://example.com/"
        val long = prefix + "x".repeat(BatchSubscriptionLinks.MAX_LINK_CHARS - prefix.length)
        assertEquals(listOf(long), (BatchSubscriptionLinks.parse(long) as Result.Valid).links)
        assertEquals(Result.InvalidLine(1), BatchSubscriptionLinks.parse(long + "x"))

        val lines = List(64) { "$prefix$it" }
        assertEquals(lines, (BatchSubscriptionLinks.parse(lines.joinToString("\n")) as Result.Valid).links)
        assertEquals(Result.TooMany, BatchSubscriptionLinks.parse((lines + prefix).joinToString("\n")))
        assertEquals(Result.Empty, BatchSubscriptionLinks.parse(" ".repeat(BatchSubscriptionLinks.MAX_INPUT_CHARS)))
        assertEquals(Result.TooLong, BatchSubscriptionLinks.parse(" ".repeat(BatchSubscriptionLinks.MAX_INPUT_CHARS + 1)))
    }
}
