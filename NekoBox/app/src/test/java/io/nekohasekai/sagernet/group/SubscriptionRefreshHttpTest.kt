package io.nekohasekai.sagernet.group

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import kotlin.coroutines.resumeWithException
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.*
import org.junit.Test
import java.net.InetAddress
import java.net.Proxy
import java.util.concurrent.TimeUnit

class SubscriptionRefreshHttpTest {
    // Exercise the generic selector with multiple fallback waves, independently of the preset count.
    private val uas = (0..3).map { "FixtureUA/$it" }
    private val waves = listOf(listOf(uas[0], uas[2]), listOf(uas[1], uas[3]))
    private val resolver = "https://resolver.example/dns-query"
    private fun nodes(host: String) = "proxies: [{name: $host, type: socks5, server: $host, port: 1080}]\n"
    private fun policy(host: String) = "dns: {enable: true, nameserver-policy: {$host: '$resolver'}}\n"

    private val client = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).callTimeout(3, TimeUnit.SECONDS).build()

    private fun server(bodies: Map<String, String>, delays: Map<String, Long> = emptyMap()) = MockWebServer().apply {
        dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val ua = request.getHeader("User-Agent")
                val body = bodies[ua] ?: return MockResponse().setResponseCode(404)
                return MockResponse().setBody(body).setHeadersDelay(delays[ua] ?: 0, TimeUnit.MILLISECONDS)
                    .setHeader("Subscription-Userinfo", "info-$ua")
                    .setHeader("profile-title", "title-$ua").setHeader("content-disposition", "file-$ua")
            }
        }
        start(InetAddress.getByName("127.0.0.1"), 0)
    }

    private suspend fun fetch(server: MockWebServer, ua: String): SubscriptionRefreshSelector.Response =
        suspendCancellableCoroutine { continuation ->
            val call = client.newCall(Request.Builder().url(server.url("/sub")).header("User-Agent", ua).build())
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) = continuation.resumeWithException(e)
                override fun onResponse(call: Call, response: Response) = response.use {
                    continuation.resumeWith(runCatching {
                        if (!it.isSuccessful) throw IOException("HTTP ${it.code}")
                        SubscriptionRefreshSelector.Response(it.body!!.string(), it.header("Subscription-Userinfo").orEmpty(),
                            it.header("profile-title").orEmpty(), it.header("content-disposition").orEmpty())
                    })
                }
            })
        }

    // Project synthetic SOCKS fixtures to addresses; Android bean codecs are not under test here.
    private fun parse(body: String): SubscriptionRefreshSelector.Parsed<String> {
        if (body.startsWith("socks://")) return SubscriptionRefreshSelector.Parsed(listOf(body.substringAfter("://")))
        val root = GroupHosts.loadDocument(body)
        val nodes = (root["proxies"] as? List<*>).orEmpty().map { (it as Map<*, *>)["server"] as String }
        return SubscriptionRefreshSelector.Parsed(nodes, root)
    }

    private suspend fun select(
        server: MockWebServer, strict: Boolean = false, onParse: (String) -> Unit = {},
        afterRead: (String) -> Unit = {}, plan: List<List<String>> = waves,
    ) = SubscriptionRefreshSelector.select(
        plan, true, strict, fetch = { ua, _ -> fetch(server, ua).also { afterRead(ua) } },
        parse = { body -> onParse(body); parse(body) }, addresses = { listOf(it) }, onFailure = {},
    )

    private fun requests(server: MockWebServer, vararg expectedWaves: List<String>) {
        assertEquals(expectedWaves.sumOf(List<String>::size), server.requestCount)
        for (wave in expectedWaves) {
            // HTTP arrival order inside a wave is not guaranteed.
            assertEquals(wave.toSet(), wave.map { server.takeRequest(1, TimeUnit.SECONDS)?.getHeader("User-Agent") }.toSet())
        }
    }

    private fun winner(s: SubscriptionRefreshSelector.Snapshot<String>?, ua: String, body: String, host: String, dns: List<String>) {
        assertNotNull(s)
        assertEquals(ua, s!!.userAgent)
        assertEquals(body, s.response.body)
        assertEquals(listOf(host), s.nodes)
        assertEquals(dns, s.adoptedDns)
        assertEquals("info-$ua", s.response.userInfo)
        assertEquals("title-$ua", s.response.title)
        assertEquals("file-$ua", s.response.disposition)
    }

    @Test fun acceptedRichYamlStopsAfterFirstWaveAndOneNodeParse() = runBlocking {
        val body = buildString {
            appendLine("proxies:")
            repeat(64) { appendLine("  - {name: node$it, type: socks5, server: node$it.example, port: 1080}") }
            appendLine("proxy-groups: [{name: PROXY, type: select, proxies: [node0, node1]}]")
            appendLine("rules: ['MATCH,PROXY']")
            appendLine("dns: {enable: true, nameserver: [https://dns.google/dns-query]}")
        }
        server(uas.associateWith { body }, mapOf(uas[0] to 250L, uas[2] to 900L)).use { http ->
            var parses = 0
            val snapshot = select(http, onParse = { parses++ })!!
            assertEquals(64, snapshot.nodes.size)
            assertEquals(uas[0], snapshot.userAgent)
            assertEquals(body, snapshot.response.body)
            assertTrue(snapshot.adoptedDns.isEmpty())
            assertNotNull(snapshot.sidebands.dns)
            assertEquals(1, parses)
            requests(http, waves[0])
        }
    }

    @Test fun firstWaveDownloadsOverlapWithoutPreferringReplyOrder() = runBlocking {
        val laterFast = nodes("fast.example") + policy("fast.example")
        val earlierSlow = nodes("slow.example") + policy("slow.example")
        server(mapOf(uas[0] to earlierSlow, uas[2] to laterFast), mapOf(uas[0] to 500L)).use { http ->
            val finished = java.util.Collections.synchronizedList(mutableListOf<String>())
            winner(select(http, afterRead = { finished.add(it) }), uas[0], earlierSlow, "slow.example", listOf(resolver))
            assertEquals(listOf(uas[2], uas[0]), finished)
            requests(http, waves[0])
        }
    }

    @Test fun identicalPayloadsAreParsedOnceAndFirstHeadersStayWithTheWinner() = runBlocking {
        val body = "socks://same.example"
        server(uas.associateWith { body }, mapOf(uas[0] to 400L)).use { http ->
            var parses = 0
            winner(select(http, onParse = { parses++ }), uas[0], body, "same.example", emptyList())
            assertEquals(1, parses)
            requests(http, waves[0], waves[1])
        }
    }

    @Test fun scopedDnsAndHostsBeatUnrelatedSidebandsWithoutSplicing() = runBlocking {
        val hosts = nodes("first.example") + "hosts: {first.example: 192.0.2.1}\n"
        val scoped = nodes("second.example") + policy("second.example") + "hosts: {second.example: 192.0.2.2}\n"
        server(mapOf(uas[0] to hosts, uas[2] to scoped)).use { http ->
            val snapshot = select(http)
            winner(snapshot, uas[2], scoped, "second.example", listOf(resolver))
            assertEquals(setOf("second.example"), snapshot!!.sidebands.hostsProjection().keys)
            requests(http, waves[0])
        }
    }

    @Test fun paddedCleartextLinksStillRequireDisconnectedConfirmation() {
        assertTrue(GroupUpdater.needsDisconnectedWarning(" \tHTTP://example.test/sub\n", false))
        assertTrue(GroupUpdater.needsDisconnectedWarning("https://example.test/sub", true))
        assertFalse(GroupUpdater.needsDisconnectedWarning(" https://example.test/sub ", false))
        assertFalse(GroupUpdater.needsDisconnectedWarning("content://example.test/sub", false))
    }

    @Test fun laterWaveYamlWinsOverLinksWithoutSplicing() = runBlocking {
        val good = nodes("winner.example") + policy("winner.example")
        // The other response's DNS could only match a node from the FIRST wave.
        val unrelated = nodes("other.example") + "dns: {enable: true, nameserver-policy: " +
            "{first.example: '$resolver', extra.example: 'https://alternate.example/dns-query'}}\n"
        server(mapOf(uas[0] to "socks://first.example", uas[2] to "socks://third.example",
            uas[1] to unrelated, uas[3] to good)).use { http ->
            winner(select(http), uas[3], good, "winner.example", listOf(resolver))
            requests(http, waves[0], waves[1])
        }
    }

    @Test fun aNodesOnlyYamlFromWaveTwoStillBeatsWaveOneLinks() = runBlocking {
        val yaml = nodes("yaml.example")
        server(mapOf(uas[0] to "socks://first.example", uas[2] to "socks://third.example",
            uas[1] to "socks://second.example", uas[3] to yaml)).use { http ->
            winner(select(http), uas[3], yaml, "yaml.example", emptyList())
            requests(http, waves[0], waves[1])
        }
    }

    @Test fun allLinksPreserveFirstWaveSnapshot() = runBlocking {
        val bodies = uas.mapIndexed { i, ua -> ua to "socks://node$i.example" }.toMap()
        server(bodies).use { http ->
            winner(select(http), uas.first(), bodies.getValue(uas.first()), "node0.example", emptyList())
            requests(http, waves[0], waves[1])
        }
    }

    @Test fun publicDnsStaysInTheFallbackDocumentWithoutBecomingANodeResolver() = runBlocking {
        val rich = nodes("yaml.example") + "dns: {nameserver: [https://dns.google/dns-query]}\n"
        val bodies = uas.associateWith { nodes("generic.example") } + (uas[2] to rich)
        server(bodies).use { http ->
            winner(select(http), uas[2], rich, "yaml.example", emptyList())
            requests(http, waves[0])
        }
    }

    @Test fun protectedRefreshRejectsAllNodesOnly() = runBlocking {
        server(uas.associateWith { nodes("fallback.example") }).use { http ->
            try { select(http, strict = true); fail("strict refresh accepted nodes only") }
            catch (_: SubscriptionRefreshSelector.MissingRequiredDns) { }
            requests(http, waves[0], waves[1])
        }
    }

    @Test fun retiredSlotsInOldSettingsNeverSendHttpRequests() = runBlocking {
        val masked = SubscriptionUserAgentPolicy.waves(null, null, 0b0110, null, "app-default")
        val full = nodes("ok.example") + policy("ok.example")
        val verge = "clash-verge/v2.4.2"
        server(mapOf(verge to full)).use { http ->
            winner(select(http, plan = masked), verge, full, "ok.example", listOf(resolver))
            requests(http, listOf(verge))
        }
    }

    @Test fun customOnlyPostsNoPresetEvenAfterDownloadFailure() = runBlocking {
        val custom = SubscriptionUserAgentPolicy.waves(0, "custom-fixture", null, null, "app-default")
        server(emptyMap()).use { http ->
            assertNull(select(http, plan = custom))
            requests(http, listOf("custom-fixture"))
        }
    }

    @Test fun downloadErrorsMalformedBodiesAndEmptyProfilesAreDistinguished() = runBlocking {
        val stages = mutableListOf<SubscriptionRefreshSelector.Stage>()
        val result = SubscriptionRefreshSelector.select<String>(
            listOf(listOf("network", "malformed"), listOf("empty")), autoAdoptDns = false, requireAdoptedDns = false,
            fetch = { ua, _ ->
                if (ua == "network") throw java.io.IOException("Network fixture error")
                SubscriptionRefreshSelector.Response(ua, "", "", "")
            },
            parse = { body -> if (body == "malformed") error("Malformed fixture") else SubscriptionRefreshSelector.Parsed(emptyList()) },
            addresses = { listOf(it) }, onFailure = { stages.add(it) },
        )
        assertNull(result)
        assertEquals(SubscriptionRefreshSelector.Stage.entries, stages)
    }

    @Test fun cancelledAfterSecondHttpReadNeverReturnsWinnerOrFallback() = runBlocking {
        server(mapOf(uas[0] to "socks://first.example", uas[1] to (nodes("full.example") + policy("full.example")),
            uas[3] to "socks://fourth.example"), mapOf(uas[1] to 250L, uas[3] to 600L)).use { http ->
            try {
                coroutineScope {
                    select(http, afterRead = { if (it == uas[1]) cancel("stop refresh") })
                    fail("selector returned a snapshot after cancellation")
                }
                fail("cancellation did not propagate")
            } catch (_: CancellationException) { }
            requests(http, waves[0], waves[1])
        }
    }
}
