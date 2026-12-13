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
        assertEquals(setOf("https://dns.alidns.com/resolve"), source.requests.map { it.substringBefore('?') }.toSet())
        assertEquals(18, source.requests.distinct().size); assertEquals(listOf("bgp.example.net"), source.local)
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
        assertEquals(18, source.requests.size)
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
                return if (fail && query.queryParameter("edns_client_subnet") == missing &&
                    query.queryParameter("type") == "AAAA") null else body
            }
        }
        val first = RegionalDns.resolve("www.example.org", source)
        assertEquals(17, first.dnsAnswers.size)
        assertEquals(18, source.requests.size)
        fail = false
        val retry = RegionalDns.resolve(first.detail, source, first.dnsAnswers)
        assertEquals(19, source.requests.size)
        assertEquals(18, retry.dnsAnswers.size)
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
}
