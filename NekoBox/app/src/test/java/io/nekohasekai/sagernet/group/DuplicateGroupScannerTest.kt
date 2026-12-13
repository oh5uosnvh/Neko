package io.nekohasekai.sagernet.group

import io.nekohasekai.sagernet.GroupType
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.database.SubscriptionBean
import io.nekohasekai.sagernet.fmt.http.HttpBean
import io.nekohasekai.sagernet.fmt.internal.ChainBean
import io.nekohasekai.sagernet.fmt.v2ray.VMessBean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import moe.matsuri.nb4a.proxy.config.ConfigBean
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DuplicateGroupScannerTest {
    @Test
    fun addressesAndEffectiveOptionsMatchWithoutDisplayOrDatabaseMetadata() {
        val a = node("a", "first").apply { id = 201; groupId = 2; userOrder = 5; tx = 400; ping = 30 }
        val b = node("b", "second").apply { id = 202; groupId = 2; userOrder = 1; rx = 900 }
        val result = scan(
            group(2, order = 1) to listOf(a, b),
            group(1, order = 1) to listOf(node("b", "duplicate labels"), node("a", "duplicate labels")),
        )
        assertEquals(listOf(DuplicateGroupScanner.Match(
            DuplicateGroupScanner.Member(1, "group 1", 2), listOf(DuplicateGroupScanner.Member(2, "group 2", 2)),
        )), result)
        assertEquals("first", a.vmessBean!!.name)
        assertEquals("second", b.vmessBean!!.name)
    }

    @Test
    fun protocolEndpointCredentialTlsTransportAndCustomConfigAllContribute() {
        val different = listOf<ProxyEntity>(
            ProxyEntity(type = ProxyEntity.TYPE_HTTP, httpBean = HttpBean().apply {
                initializeDefaultValues(); serverAddress = "a.example.invalid"; serverPort = 443
            }),
            node("different"),
            node("a") { serverPort = 8443 },
            node("a") { uuid = "different-placeholder" },
            node("a") { alterId = 0 },
            node("a") { vlessEncryption = "different-placeholder" },
            node("a") { sni = "different.example.invalid" },
            node("a") { alpn = "h2" },
            node("a") { certificates = "placeholder-certificate" },
            node("a") { allowInsecure = true },
            node("a") { enableECH = true; echConfig = "placeholder-ech" },
            node("a") { realityPubKey = "placeholder-key" },
            node("a") { path = "/different" },
            node("a") { type = "grpc" },
            node("a") { customOutboundJson = """{"connect_timeout":"2s"}""" },
            node("a") { customConfigJson = """{"log":{"level":"warn"}}""" },
        )
        different.forEachIndexed { index, entry ->
            assertTrue("effective option variant $index", scan(group(1) to listOf(node("a")), group(2) to listOf(entry)).isEmpty())
        }
        val xhttp = node("a") { type = "xhttp"; xhttpExtra = """{"xmux":{"max_concurrency":5}}""" }
        val otherExtra = node("a") { type = "xhttp"; xhttpExtra = """{"xmux":{"max_concurrency":6}}""" }
        assertTrue(scan(group(1) to listOf(xhttp), group(2) to listOf(otherExtra)).isEmpty())
        val custom = { label: String -> node("a", label) { customConfigJson = """{"log":{"level":"warn"}}""" } }
        assertEquals(listOf(1L to listOf(2L)), ids(scan(group(1) to listOf(custom("A")), group(2) to listOf(custom("B")))))
    }

    @Test
    fun strictSubsetCountsOccurrencesAndDoesNotMatchPartialOverlapOrEmptyGroups() {
        val large = group(1, order = 100) to listOf(node("a"), node("b"), node("a"), node("c"))
        val subset = group(2, order = 0) to listOf(node("a"), node("a"), node("b"))
        val insufficientCopies = group(3) to listOf(node("a"), node("a"), node("a"))
        val partialOverlap = group(4) to listOf(node("a"), node("d"))
        val empty = group(5) to emptyList<ProxyEntity>()
        val result = scan(subset, empty, insufficientCopies, large, partialOverlap)
        assertEquals(listOf(1L to listOf(2L)), ids(result))
        assertEquals(4, result.single().primary.count)
        assertEquals(3, result.single().duplicates.single().count)
    }

    @Test
    fun sourceMatchesOnlyWhenNonblankSubscriptionUrlsAreExactlyEqualAfterTrimming() {
        val url = "https://example.invalid/sub?a=%2F&b=PLACEHOLDER"
        val winner = group(1, order = 99, url = " \t$url\n") to listOf(node("a"), node("b"))
        val duplicate = group(2, order = 0, url = url) to listOf(node("c"))
        val case = group(3, url = url.replace("example", "Example")) to emptyList<ProxyEntity>()
        val query = group(4, url = "https://example.invalid/sub?b=PLACEHOLDER&a=%2F") to emptyList<ProxyEntity>()
        val escape = group(5, url = url.replace("%2F", "%2f")) to emptyList<ProxyEntity>()
        val blank1 = group(6, url = "  \n") to emptyList<ProxyEntity>()
        val blank2 = group(7, url = "\t") to emptyList<ProxyEntity>()
        val basic = group(8, url = url).apply { type = GroupType.BASIC } to emptyList<ProxyEntity>()
        assertEquals(listOf(1L to listOf(2L)), ids(scan(basic, query, blank1, duplicate, case, winner, escape, blank2)))
        assertEquals(listOf(9L to listOf(10L)), ids(scan(
            group(10, url = url) to emptyList(), group(9, url = url) to emptyList(),
        )))
    }

    @Test
    fun choosesHighestRankedDirectPrimaryAndDoesNotUseDuplicatesAsBridges() {
        val first = group(1, order = 5, url = "https://example.invalid/one") to listOf(node("a"), node("b"), node("c"))
        val second = group(2, order = 7) to listOf(node("a"), node("d"), node("e"))
        val bridge = group(3, order = 0, url = "https://example.invalid/one") to listOf(node("f"), node("g"))
        val remoteEnd = group(4) to listOf(node("f"))
        val sharedSubset = group(5) to listOf(node("a"))
        assertEquals(listOf(1L to listOf(3L, 5L)), ids(scan(remoteEnd, bridge, sharedSubset, second, first)))
        val candidates = arrayOf(first, second, bridge, remoteEnd, sharedSubset)
        assertEquals(scan(*candidates), scan(*candidates.reversedArray()))
    }

    @Test
    fun exactUrlFamilyRemainsDiscoverableWhenItsBestMemberIsAContentSubset() {
        val url = "https://example.invalid/family"
        val larger = group(1, url = "https://example.invalid/larger") to listOf(node("a"), node("b"), node("c"))
        val first = group(2, url = url) to listOf(node("a"), node("b"))
        val second = group(3, url = url) to listOf(node("d"))
        val third = group(4, url = url) to emptyList<ProxyEntity>()
        assertEquals(listOf(2L to listOf(3L, 4L)), ids(scan(second, third, first, larger)))
    }

    @Test
    fun picksLargestCompleteGroupBeforeOpaqueUrlMatchAndReportsAllNodes() {
        val url = "https://example.invalid/same"
        val opaque = group(1, order = 0, url = url) to listOf(node("a"), node("b"), chain(), node("c"))
        val complete = group(2, order = 5, url = url) to listOf(node("e"), node("f"))
        val result = scan(opaque, complete)
        assertEquals(listOf(2L to listOf(1L)), ids(result))
        assertEquals(4, result.single().duplicates.single().count)
    }

    @Test
    fun chainInvalidRawReferencesAndGroupReferenceDoNotBecomePartialEvidence() {
        val invalid = listOf(
            group(2) to listOf(node("a"), chain()),
            group(3) to listOf(node("a"), ProxyEntity(type = ProxyEntity.TYPE_VMESS)),
            group(4).apply { frontProxy = 99 } to listOf(node("a")),
            group(5).apply { landingProxy = 99 } to listOf(node("a")),
            group(6) to listOf(node("a") { customOutboundJson = """{"detour":"other"}""" }),
            group(7) to listOf(node("a"), raw("A", extra = ",\"detour\":\"other\"")),
            group(8) to listOf(node("a"), raw("A").apply { configBean!!.type = 0 }),
            group(9) to listOf(node("a") { customConfigJson = "not-json" }),
        )
        invalid.forEach { candidate ->
            assertTrue("opaque group ${candidate.first.id}", scan(group(1) to listOf(node("a")), candidate).isEmpty())
        }
        val refs = """, "domain_resolver":{"server":"alias"}"""
        assertTrue(scan(group(1) to listOf(raw("A", extra = refs)), group(2) to listOf(raw("B", extra = refs))).isEmpty())
    }

    @Test
    fun standaloneRawConfigIgnoresDisplayTagButKeepsCredentialsAndAdditionalSettings() {
        val a = group(1) to listOf(raw("A"))
        val b = group(2) to listOf(raw("B"))
        val c = group(3) to listOf(raw("A", password = "changed-placeholder"))
        val d = group(4) to listOf(raw("A", extra = """, "tls":{"enabled":true}"""))
        assertEquals(listOf(1L to listOf(2L)), ids(scan(d, c, b, a)))
        assertTrue(a.second.single().configBean!!.config!!.contains("\"A\""))
    }

    @Test
    fun distinctKnownGroupDialSettingsDoNotMatchByNodes() {
        val plain = group(1) to listOf(node("a"))
        val dns = group(2).apply { outboundDns = "https://dns.example.invalid/query" } to listOf(node("a"))
        val hosts = group(3).apply { hostsOverride = "a.example.invalid: 192.0.2.5" } to listOf(node("a"))
        val notApplied = group(4).apply { hostsOverride = hosts.first.hostsOverride; applyHosts = false } to listOf(node("a"))
        val rewritten = group(5).apply { hostsOverride = hosts.first.hostsOverride; rewriteHosts = true } to listOf(node("a"))
        val direct = group(6).apply { directDnsOverride = "https://direct.example.invalid/query" } to listOf(node("a"))
        assertTrue(scan(plain, dns, hosts, notApplied, rewritten, direct).isEmpty())
    }

    @Test
    fun streamsLargeConfigurationAndReadsEachGroupOnlyOnce() {
        val blob = "p".repeat(64 * 1024)
        fun large(tail: String) = node("a") { customOutboundJson = """{"placeholder":"$blob$tail"}""" }
        val reads = mutableListOf<Long>()
        val result = runBlocking {
            DuplicateGroupScanner.scan(listOf(group(3), group(2), group(1), group(3))) { id ->
                reads += id
                listOf(large(if (id == 3L) "different" else "same"))
            }
        }
        assertEquals(listOf(3L, 2L, 1L), reads)
        assertEquals(listOf(1L to listOf(2L)), ids(result))
    }

    @Test
    fun stopsOnCancellationAndDoesNotHideDaoFailure() = runBlocking {
        val reads = mutableListOf<Long>()
        var returned = false
        val job = launch {
            DuplicateGroupScanner.scan(listOf(group(1), group(2))) { id ->
                reads += id
                cancel()
                listOf(node("a"))
            }
            returned = true
        }
        job.join()
        assertTrue(job.isCancelled)
        assertFalse(returned)
        assertEquals(listOf(1L), reads)
        val failure = IllegalStateException("placeholder DAO failure")
        val thrown = try {
            DuplicateGroupScanner.scan(listOf(group(1), group(2))) { throw failure }
            null
        } catch (e: IllegalStateException) {
            e
        }
        assertTrue(failure === thrown)
        val cancelled = try {
            DuplicateGroupScanner.scan(listOf(group(1), group(2))) { throw CancellationException("test") }
            false
        } catch (_: CancellationException) {
            true
        }
        assertTrue(cancelled)
    }

    private fun scan(vararg data: Pair<ProxyGroup, List<ProxyEntity>>): List<DuplicateGroupScanner.Match> = runBlocking {
        val profiles = data.associate { (group, profiles) -> group.id to profiles }
        DuplicateGroupScanner.scan(data.map { it.first }, profiles::getValue)
    }

    private fun ids(matches: List<DuplicateGroupScanner.Match>) = matches.map { it.primary.id to it.duplicates.map { member -> member.id } }

    private fun group(id: Long, order: Long = id, url: String? = null) = ProxyGroup(
        id = id, userOrder = order, name = "group $id", type = if (url == null) GroupType.BASIC else GroupType.SUBSCRIPTION,
        subscription = url?.let { SubscriptionBean().apply { link = it } },
    )

    private fun node(host: String, label: String = "node", modify: VMessBean.() -> Unit = {}) = ProxyEntity(
        type = ProxyEntity.TYPE_VMESS, vmessBean = VMessBean().apply {
            serverAddress = "$host.example.invalid"; serverPort = 443; alterId = -1; name = label
            uuid = "00000000-0000-0000-0000-000000000001"
            type = "ws"; path = "/socket"; security = "tls"; sni = "tls.example.invalid"
            initializeDefaultValues()
            modify()
        },
    )

    private fun chain() = ProxyEntity(type = ProxyEntity.TYPE_CHAIN, chainBean = ChainBean().apply {
        initializeDefaultValues(); proxies = mutableListOf(99L)
    })

    private fun raw(tag: String, password: String = "placeholder", extra: String = "") = ProxyEntity(
        type = ProxyEntity.TYPE_CONFIG, configBean = ConfigBean().apply {
            type = 1
            config = """{"type":"socks","server":"raw.example.invalid","server_port":443,"password":"$password","tag":"$tag"$extra}"""
            initializeDefaultValues()
        },
    )
}
