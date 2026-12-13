package io.nekohasekai.sagernet.group

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class SubscriptionRefreshDeadlineTest {
    private val stages = mutableListOf<SubscriptionRefreshSelector.Stage>()
    private val waves = listOf(listOf("first", "third"), listOf("second", "fourth"))

    private suspend fun select(
        timeSource: kotlin.time.TimeSource,
        agents: List<List<String>> = waves,
        parse: suspend (String) -> SubscriptionRefreshSelector.Parsed<String> = {
            SubscriptionRefreshSelector.Parsed(listOf(it))
        },
        fetch: suspend (String, Long) -> SubscriptionRefreshSelector.Response,
    ) = SubscriptionRefreshSelector.select(
        agents, autoAdoptDns = false, requireAdoptedDns = false, fetch = fetch,
        parse = parse,
        addresses = { listOf("node.example") }, onFailure = { stages.add(it) }, timeSource = timeSource,
    )

    @Test fun allUserAgentsShareTenSecondsIncludingBodyReads() = runTest {
        val budgets = linkedMapOf<String, Long>()
        val disposed = mutableSetOf<String>()
        var headers = 0
        val result = select(testScheduler.timeSource) { ua, budget ->
            budgets[ua] = budget
            try {
                delay(100) // headers received before the deadline
                headers++
                delay(8_000) // stalled body, in either wave
                error("late body")
            } finally {
                disposed.add(ua)
            }
        }
        assertNull(result)
        assertEquals(10_000L, testScheduler.currentTime)
        assertEquals(listOf("first", "third", "second", "fourth"), budgets.keys.toList())
        assertEquals(listOf(5_000L, 5_000L, 5_000L, 5_000L), budgets.values.toList())
        assertEquals(4, headers)
        assertEquals(budgets.keys, disposed)
        assertEquals(List(4) { SubscriptionRefreshSelector.Stage.DOWNLOAD }, stages)
    }

    @Test fun timeoutDoesNotDiscardACompleteUsableResponse() = runTest {
        val whole = "proxies: [{name: known, type: socks5, server: node.example, port: 1080}]"
        val snapshot = select(testScheduler.timeSource) { ua, _ ->
            if (ua == "first") SubscriptionRefreshSelector.Response(whole, "old-info", "title", "file")
            else {
                delay(20_000)
                error("late body")
            }
        }
        assertEquals(10_000L, testScheduler.currentTime)
        assertEquals("first", snapshot?.userAgent)
        assertEquals(whole, snapshot?.response?.body)
        assertEquals("old-info", snapshot?.response?.userInfo)
    }

    @Test fun completedLaterSlotCanBeParsedBeforeEarlierBodyUsesItsBudget() = runTest {
        val snapshot = select(testScheduler.timeSource, parse = { body ->
            delay(1_000)
            SubscriptionRefreshSelector.Parsed(listOf(body))
        }) { ua, _ ->
            when (ua) {
                "first", "second", "fourth" -> {
                    delay(20_000)
                    error("late body")
                }
                else -> SubscriptionRefreshSelector.Response("usable links", "info", "title", "file")
            }
        }
        assertEquals(10_000L, testScheduler.currentTime)
        assertEquals("third", snapshot?.userAgent)
        assertEquals("info", snapshot?.response?.userInfo)
    }

    @Test fun singleEnabledWaveCanUseEntireBudget() = runTest {
        val snapshot = select(testScheduler.timeSource, listOf(listOf("fourth"))) { ua, budget ->
            assertEquals("fourth", ua)
            assertEquals(10_000L, budget)
            delay(8_000)
            SubscriptionRefreshSelector.Response("usable links", "", "", "")
        }
        assertEquals("fourth", snapshot?.userAgent)
        assertEquals(8_000L, testScheduler.currentTime)
    }

    @Test fun stalledFirstWaveParseStillLeavesTimeToTrySecondWave() = runTest {
        var parses = 0
        val snapshot = select(testScheduler.timeSource, parse = { body ->
            if (++parses == 1) delay(20_000)
            SubscriptionRefreshSelector.Parsed(listOf(body), mapOf("proxies" to listOf(body)))
        }) { ua, _ ->
            if (ua == "third" || ua == "fourth") throw IOException("fixture connection failure")
            SubscriptionRefreshSelector.Response("same-yaml", ua, "", "")
        }
        assertEquals("second", snapshot?.userAgent)
        assertEquals("second", snapshot?.response?.userInfo)
        assertEquals(2, parses)
        assertEquals(5_000L, testScheduler.currentTime)
    }

    @Test fun parseCannotReplaceFallbackAfterSharedDeadline() = runTest {
        val snapshot = select(testScheduler.timeSource, parse = { body ->
            if (body == "yaml") delay(20_000)
            SubscriptionRefreshSelector.Parsed(listOf(body),
                if (body == "yaml") mapOf("proxies" to listOf(body)) else null)
        }) { ua, _ ->
            if (ua == "third" || ua == "fourth") throw IOException("fixture connection failure")
            SubscriptionRefreshSelector.Response(if (ua == "first") "links" else "yaml", "", "", "")
        }
        assertEquals("first", snapshot?.userAgent)
        assertEquals(10_000L, testScheduler.currentTime)
    }

    @Test fun manualCancellationIsNotReportedAsDownloadFailure() = runTest {
        val disposed = mutableSetOf<String>()
        val refresh = async {
            select(testScheduler.timeSource) { ua, _ ->
                assertTrue(ua == "first" || ua == "third")
                try {
                    delay(20_000)
                    error("late body")
                } finally {
                    disposed.add(ua)
                }
            }
        }
        runCurrent()
        refresh.cancelAndJoin()
        assertTrue(refresh.isCancelled)
        assertEquals(setOf("first", "third"), disposed)
        assertTrue(stages.isEmpty())
        assertEquals(0L, testScheduler.currentTime)
    }
}
