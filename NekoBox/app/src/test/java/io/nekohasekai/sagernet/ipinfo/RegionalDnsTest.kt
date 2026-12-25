package io.nekohasekai.sagernet.ipinfo

import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.*
import org.junit.Test

class RegionalDnsTest {
    private open class Source : QuerySource {
        val requests = mutableListOf<String>(); val local = mutableListOf<String>(); val reports = mutableListOf<String?>()
        override val selfTitle = "local"
        override suspend fun server(): String? = error("Unexpected node lookup")
        override suspend fun addresses(host: String): List<String> { local += host; return listOf("8.8.8.8") }
        override suspend fun report(ip: String?): AddressReport? { reports += ip; return null }
        override suspend fun getJson(url: String, limit: Long, followRedirects: Boolean): String? {
            requests += url
            val uri = url.toHttpUrl(); val name = uri.queryParameter("name")!!; val subnet = uri.queryParameter("edns_client_subnet")!!
            val type = if (uri.queryParameter("type") == "A") 1 else 28
            val answers = if (type == 1) """[{"type":1,"name":"$name.","data":"8.8.8.8"},{"type":1,"name":"$name.","data":"1.1.1.1"}]""" else "[]"
            return """{"TC":false,"Status":0,"Question":{"name":"$name.","type":$type},"edns_client_subnet":"$subnet","Answer":$answers}"""
        }
    }
    @Test fun nineViewsMergeAllAnswersAndOnlyAttributeEachIpOnce() = runTest {
        val source = Source(); val lookup = QueryReportLookup()
        lookup.run(source, "bgp.example.net", true, {}, { _, _ -> })
        assertEquals(setOf("https://dns.alidns.com/resolve", "https://dns.google/resolve"), source.requests.map { it.substringBefore('?') }.toSet())
        assertEquals(36, source.requests.distinct().size); assertEquals(listOf("bgp.example.net"), source.local)
        assertEquals(setOf("1.1.1.1", "8.8.8.8"), source.reports.toSet()); assertEquals(2, source.reports.size)
        val section = lookup.snapshot()
        assertEquals("bgp.example.net", section.detail)
        assertEquals(listOf("8.8.8.8", "1.1.1.1"), section.rows.map { it.ip })
        assertTrue(section.notes.isEmpty())
    }
    @Test fun reopeningPartialEntryOnlyRequestsMissingAttribution() = runTest {
        val source = Source()
        val complete = AddressReport("8.8.8.8", "US", "", "", "", "", "", "", null, "")
        val partial = ReportSection("edge.example.net", rows = listOf(ReportRow(complete.ip, complete), ReportRow("1.1.1.1")))
        val lookup = QueryReportLookup(partial)
        lookup.run(source, partial.detail, false, { assertEquals(complete, it.rows.first().attribution) }, { _, _ -> })
        assertEquals(listOf("1.1.1.1"), source.reports)
        assertTrue(source.local.isEmpty())
        assertTrue(source.requests.isEmpty())
        val changed = QueryReportLookup(partial)
        changed.run(source, "different.example.net", false, {}, { _, _ -> })
        val seen = source.requests.toList()
        assertEquals(36, seen.size)
        assertTrue(complete.ip in source.reports)
    }
    @Test fun queuedIpAttributionGetsItsOwnTimeoutBudget() = runTest {
        val many = object : Source() {
            override suspend fun addresses(host: String) = (1..7).map { "8.8.8.$it" }
            override suspend fun report(ip: String?): AddressReport? {
                reports += ip
                delay(8_500L)
                return AddressReport(ip!!, "US", "", "", "", "", "", "", null, "")
            }
        }
        val lookup = QueryReportLookup(); lookup.run(many, "many.local", true, {}, { _, _ -> })
        assertEquals(7, many.reports.size)
        assertTrue(lookup.snapshot().rows.all { it.attribution != null })
    }
    @Test fun literalsAndLocalNamesStayOffPublicDns() = runTest {
        val source = Source(); val lookup = QueryReportLookup()
        for (host in listOf("gateway", "a.local", "vpn.home.arpa", "node.internal")) lookup.run(source, host, true, {}, { _, _ -> })
        lookup.run(source, "2001:db8::1", true, {}, { _, _ -> }); assertEquals(4, source.local.size); assertTrue(source.requests.isEmpty())
        assertEquals("2001:db8::1", lookup.snapshot().rows.single().ip)
    }
    @Test fun everyQueuedViewGetsItsOwnBudgetAndOnlyMissingAnswersAreRetried() = runTest {
        val missing = "211.136.192.0/24"
        var fail = true
        val source = object : Source() {
            override suspend fun getJson(url: String, limit: Long, followRedirects: Boolean): String? {
                delay(2_500)
                val body = super.getJson(url, limit, followRedirects)
                val query = url.toHttpUrl()
                return if (fail && url.startsWith("https://dns.google/") &&
                    query.queryParameter("edns_client_subnet") == missing &&
                    query.queryParameter("type") == "AAAA") null else body
            }
        }
        val first = RegionalDns.resolve("www.example.org", source)
        val initialRequests = source.requests.size
        assertTrue(initialRequests in 18..36)
        assertEquals(35, first.dnsAnswers.size)
        fail = false
        val beforeRetry = source.requests.size
        val retry = RegionalDns.resolve(first.detail, source, first.dnsAnswers)
        assertEquals(beforeRetry + 1, source.requests.size)
        assertEquals(36, retry.dnsAnswers.size)
        assertTrue(retry.notes.isEmpty())
    }
    @Test fun simulatedTimeoutKeepsLocalResultAndSummarizesPartialFailure() = runTest {
        val source = object : Source() {
            override suspend fun getJson(url: String, limit: Long, followRedirects: Boolean): String? { delay(60_000); return null }
        }
        val result = RegionalDns.resolve("bgp.example.net", source)
        assertEquals(listOf(ReportRow("8.8.8.8")), result.rows)
        assertEquals(listOf("部分 DNS 查询未完成"), result.notes)
    }
    @Test fun requiresMatchingQuestionAndEcsAndFollowsOnlyReachableAliases() {
        val prefix = "202.96.128.0/24"; val host = "example.net"
        val json = """{"Status":0,"TC":false,"edns_client_subnet":"$prefix","Question":{"name":"$host.","type":1},"Answer":[{"type":5,"name":"$host.","data":"edge.net."},{"type":1,"name":"edge.net.","data":"1.1.1.1"},{"type":1,"name":"other.net.","data":"2.2.2.2"}]}"""
        assertEquals(listOf("1.1.1.1"), RegionalDns.answer(json,host,1,prefix)); assertNull(RegionalDns.answer(json,host,28,prefix)); assertNull(RegionalDns.answer(json,"other.net",1,prefix)); assertNull(RegionalDns.answer(json,host,1,"0.0.0.0/0"))
    }

    @Test fun providersHaveExplicitEcsEndpointsAndDistinctViewKeys() {
        assertEquals(listOf("alibaba", "google"), RegionalDns.providers.map { it.id })
        assertTrue(RegionalDns.providers.all { it.endpoint.startsWith("https://") })
        val subnet = "211.136.192.0/24"
        assertNotEquals(RegionalDns.cacheKey(RegionalDns.providers[0], subnet, 1), RegionalDns.cacheKey(RegionalDns.providers[1], subnet, 1))
        assertNotEquals(RegionalDns.cacheKey(RegionalDns.providers[0], subnet, 1), RegionalDns.cacheKey(RegionalDns.providers[0], "211.136.150.0/24", 1))
        assertNotEquals(RegionalDns.cacheKey(RegionalDns.providers[0], subnet, 1), RegionalDns.cacheKey(RegionalDns.providers[0], subnet, 28))
    }

    @Test fun malformedSourceAndQuestionAreRejected() {
        val prefix = "202.96.128.0/24"; val host = "example.net"
        val base = """{"Status":0,"TC":false,"edns_client_subnet":"$prefix","Question":{"name":"$host.","type":1},"Answer":[{"type":1,"name":"$host.","data":"1.1.1.1"}]}"""
        assertEquals(listOf("1.1.1.1"), RegionalDns.answer(base, host, 1, prefix))
        assertNull(RegionalDns.answer(base.replace("$host.", "evil.net."), host, 1, prefix))
        assertNull(RegionalDns.answer(base.replace(prefix, "0.0.0.0/0"), host, 1, prefix))
        assertNull(RegionalDns.answer(base.replace("1.1.1.1", "not-an-ip"), host, 1, prefix))
    }

    @Test fun boundedConcurrencyAndPartialProviderFailureKeepSuccessfulViews() = runTest {
        var active = 0; var maxActive = 0
        val source = object : Source() {
            override suspend fun getJson(url: String, limit: Long, followRedirects: Boolean): String? {
                active++; maxActive = maxOf(maxActive, active)
                try {
                    delay(20)
                    val body = super.getJson(url, limit, followRedirects)
                    return if (url.startsWith("https://dns.google/") && url.toHttpUrl().queryParameter("type") == "AAAA") null else body
                } finally { active-- }
            }
        }
        val result = RegionalDns.resolve("mixed.example.org", source)
        assertTrue("max concurrency=$maxActive", maxActive <= 5)
        assertTrue(source.requests.size in 18..36)
        assertEquals(27, result.dnsAnswers.size)
        assertTrue(result.dnsAnswers.keys.any { it.first.startsWith("alibaba|") })
        assertTrue(result.dnsAnswers.keys.none { it.first.startsWith("google|") && it.second == 28 })
        assertEquals(listOf("部分 DNS 查询未完成"), result.notes)
        assertTrue(result.rows.any { it.ip == "1.1.1.1" })
    }
}
