package io.nekohasekai.sagernet.fmt

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import io.nekohasekai.sagernet.IPv6Mode
import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.database.RuleEntity
import io.nekohasekai.sagernet.fmt.internal.ChainBean
import io.nekohasekai.sagernet.fmt.naive.NaiveBean
import io.nekohasekai.sagernet.fmt.trojan.TrojanBean
import org.junit.Assert.*
import org.junit.Test

/** These fixtures execute the production builder and final custom-JSON serialization. */
class ChainConfigTest {
    private class Environment(
        val groups: List<ProxyGroup>, val nodes: List<ProxyEntity>, val routeRules: List<RuleEntity>,
    ) : ConfigBuildEnvironment {
        override fun group(id: Long) = groups.firstOrNull { it.id == id }
        override fun profile(id: Long) = nodes.firstOrNull { it.id == id }
        override fun profiles(ids: List<Long>) = nodes.filter { it.id in ids }
        override fun groupProfiles(id: Long) = nodes.filter { it.groupId == id }
        override fun rules(): List<RuleEntity> = routeRules
        override fun domainStrategy(tag: String) = ""
        override val routeMode = if (routeRules.isEmpty()) 1 else 0
        override val serviceMode = Key.MODE_PROXY
        override val allowAccess = false
        override val remoteDns = "https://resolver.example/dns-query"
        override val directDns = "192.0.2.53"
        override val enableDnsRouting = true
        override val enableFakeDns = false
        override val trafficSniffing = 0
        override val ipv6Mode = IPv6Mode.ENABLE
        override val enableClashAPI = false
        override val enableCacheFile = false
        override val dashboardPanel = "metacubexd"
        override val logLevel = 1
        override val tunImplementation = 0
        override val mtu = 1500
        override val mixedPort = 1080
        override val resolveDestination = false
        override val bypassLanInCore = false
        override val globalCustomConfig = ""
        override val globalAllowInsecure = false
    }

    private fun node(id: Long, group: Long = 1, address: String = "192.0.2.$id", custom: String = "") =
        ProxyEntity(id = id, groupId = group).putBean(TrojanBean().apply {
            name = "node-$id"; serverAddress = address; serverPort = 443
            password = "fixture-$id"; customOutboundJson = custom; initializeDefaultValues()
        })

    private fun chain(id: Long, vararg ids: Long) = ProxyEntity(id = id, groupId = 1).putBean(ChainBean().apply {
        name = "chain-$id"; proxies = ids.toMutableList(); initializeDefaultValues()
    })

    private fun build(selected: ProxyEntity, nodes: List<ProxyEntity>, groups: List<ProxyGroup> = listOf(ProxyGroup(id = 1)),
                      test: Boolean = false, routeRules: List<RuleEntity> = emptyList()): Pair<ConfigBuildResult, JsonObject> {
        val result = buildConfig(
            selected,
            forTest = test,
            environment = Environment(groups, nodes, routeRules),
            serviceMode = if (test) Key.MODE_PROXY else Key.MODE_VPN,
        )
        val directory = System.getProperty("NEKOPRO_FIXTURE_DIR") ?: System.getenv("NEKOPRO_FIXTURE_DIR")
        if (!directory.isNullOrBlank()) java.io.File(directory).apply { mkdirs() }
            .resolve("chain-${selected.id}-${groups.first().isSelector}${if (test) "-test" else "-connection"}.json")
            .writeText(result.config)
        return result to JsonParser.parseString(result.config).asJsonObject
    }

    private fun outs(root: JsonObject) = root.getAsJsonArray("outbounds").map { it.asJsonObject }
        .associateBy { it["tag"].asString }

    private fun path(root: JsonObject, start: String): List<String> {
        val outbounds = outs(root)
        val seen = mutableSetOf<String>()
        val hosts = mutableListOf<String>()
        var tag: String? = start
        while (tag != null) {
            assertTrue("cyclic detour $tag", seen.add(tag))
            val outbound = outbounds.getValue(tag)
            hosts += outbound["server"].asString
            tag = outbound["detour"]?.asString
        }
        return hosts
    }

    @Test fun twoAndThreeHopsKeepStoredEntryToExitOrderInConnectionAndProbe() {
        for (size in 2..3) for (test in listOf(false, true)) {
            val hops = (1L..size.toLong()).map { node(it) }
            val selected = chain(10, *hops.map { it.id }.toLongArray())
            val (result, root) = build(selected, hops + selected, test = test)
            assertEquals(hops.asReversed().map { it.requireBean().serverAddress }, path(root, "proxy"))
            assertEquals("proxy", result.profileTagMap[selected.id])
            assertEquals("proxy", root.getAsJsonObject("route")["final"].asString)
            assertEquals(hops.toSet() + selected, result.trafficMap.getValue("proxy").toSet())
        }
    }

    @Test fun nestedChainDoesNotReverseItsAlreadyExpandedMembers() {
        val a = node(1); val b = node(2); val c = node(3)
        val inner = chain(11, a.id, b.id)
        val selected = chain(12, inner.id, c.id)
        assertEquals(listOf("192.0.2.3", "192.0.2.2", "192.0.2.1"),
            path(build(selected, listOf(a, b, c, inner, selected)).second, "proxy"))
    }

    @Test fun frontAndLandingMayBeChainsAndNodeDnsStaysBoundToItsOwnGroup() {
        val a = node(1, address = "entry.example"); val b = node(2)
        val front = chain(11, a.id, b.id)
        val c = node(3); val d = node(4)
        val landing = chain(12, c.id, d.id)
        val selected = node(5)
        val group = ProxyGroup(id = 1, frontProxy = front.id, landingProxy = landing.id,
            dohOverride = "proxy-server-nameserver-policy: {entry.example: 'https://private.example/dns-query'}")
        for (test in listOf(false, true)) {
            val (_, root) = build(selected, listOf(a, b, c, d, front, landing, selected), listOf(group), test)
            assertEquals(listOf("192.0.2.4", "192.0.2.3", "192.0.2.5", "192.0.2.2", "entry.example"), path(root, "proxy"))
            val entry = outs(root).values.single { it["server"]?.asString == "entry.example" }
            assertEquals("dns-group-1", entry["domain_resolver"].asString)
            val dns = root.getAsJsonObject("dns").getAsJsonArray("servers").map { it.asJsonObject }
            assertTrue(dns.any { it["tag"]?.asString == "dns-group-1" })
        }
    }

    @Test fun selectorAndSharedEntryHaveUniqueExistingTagsAndValidDetours() {
        val a = node(1); val b = node(2); val c = node(3)
        val first = chain(11, a.id, b.id)
        val second = chain(12, a.id, c.id)
        val nodes = listOf(first, second, a, b, c) // chains deliberately before standalone members
        val (result, root) = build(first, nodes, listOf(ProxyGroup(id = 1, isSelector = true)))
        val outbounds = outs(root)
        assertEquals(root.getAsJsonArray("outbounds").size(), outbounds.size)
        val selector = outbounds.getValue("proxy")
        assertEquals(result.profileTagMap[first.id], selector["default"].asString)
        assertEquals(nodes.map { result.profileTagMap.getValue(it.id) }, selector.getAsJsonArray("outbounds").map { it.asString })
        assertEquals(listOf("192.0.2.2", "192.0.2.1"), path(root, result.profileTagMap.getValue(first.id)))
        assertEquals(listOf("192.0.2.3", "192.0.2.1"), path(root, result.profileTagMap.getValue(second.id)))
    }

    @Test fun customJsonCannotReplaceTheChainEdgeAfterSerialization() {
        val a = node(1); val b = node(2, custom = """{"detour":"does-not-exist"}""")
        val selected = chain(10, a.id, b.id)
        assertEquals(listOf("192.0.2.2", "192.0.2.1"), path(build(selected, listOf(a, b, selected)).second, "proxy"))
    }

    @Test fun repeatedPhysicalHopGetsDistinctOutboundInstancesNotDuplicateTags() {
        val a = node(1); val b = node(2)
        val selected = chain(10, a.id, b.id, a.id, b.id)
        val root = build(selected, listOf(a, b, selected)).second
        assertEquals(root.getAsJsonArray("outbounds").size(), outs(root).size)
        assertEquals(listOf("192.0.2.2", "192.0.2.1", "192.0.2.2", "192.0.2.1"), path(root, "proxy"))
    }

    @Test fun repeatedPhysicalHopWithSharedGlobalTagKeepsSelectorOutboundsUnique() {
        val a = node(1); val b = node(2); val c = node(3)
        val repeated = chain(11, a.id, b.id, a.id, b.id)
        val sharing = chain(12, a.id, c.id)
        val nodes = listOf(repeated, sharing, a, b, c)
        val (result, root) = build(repeated, nodes, listOf(ProxyGroup(id = 1, isSelector = true)))
        val outbounds = outs(root)
        assertEquals("duplicate outbound tags", root.getAsJsonArray("outbounds").size(), outbounds.size)
        assertEquals(listOf("192.0.2.2", "192.0.2.1", "192.0.2.2", "192.0.2.1"),
            path(root, result.profileTagMap.getValue(repeated.id)))
        assertEquals(listOf("192.0.2.3", "192.0.2.1"),
            path(root, result.profileTagMap.getValue(sharing.id)))
        assertEquals("shared global hop", 1, root.getAsJsonArray("outbounds").count {
            it.asJsonObject["tag"].asString == result.profileTagMap.getValue(a.id)
        })
    }

    @Test fun eachSerializedChainEdgeKeepsItsOwnCapturedTarget() {
        val a = node(1)
        val b = node(2, custom = """{"detour":"invalid-b"}""")
        val c = node(3, custom = """{"detour":"invalid-c"}""")
        val selected = chain(10, a.id, b.id, c.id)
        val root = build(selected, listOf(a, b, c, selected)).second
        assertEquals(listOf("192.0.2.3", "192.0.2.2", "192.0.2.1"), path(root, "proxy"))
    }

    @Test fun externalLandingMappingToPort53PrecedesDnsHijack() {
        val entry = node(1)
        val landing = ProxyEntity(id = 2, groupId = 1).putBean(NaiveBean().apply {
            name = "plugin-landing"; serverAddress = "192.0.2.2"; serverPort = 53
            customOutboundJson = """{"tag":"bad","server":"bad.example","server_port":9,"detour":"bad"}"""
            initializeDefaultValues()
        })
        val selected = chain(503, 1, 2)
        for (test in listOf(false, true)) {
            val (result, root) = build(selected, listOf(entry, landing, selected), test = test)
            val (socksPort, external) = result.externalIndex.flatMap { it.chain.entries }.single()
            val bean = external.requireBean()
            val socks = outs(root).getValue(TAG_PROXY)
            assertEquals("socks", socks["type"].asString)
            assertEquals(LOCALHOST, socks["server"].asString)
            assertEquals(socksPort, socks["server_port"].asInt)
            assertFalse(socks.has("detour"))
            val mapping = root.getAsJsonArray("inbounds").map { it.asJsonObject }.single {
                it["listen_port"]?.asInt == bean.finalPort
            }
            assertEquals(53, mapping["override_port"].asInt)
            val rules = root.getAsJsonObject("route").getAsJsonArray("rules").map { it.asJsonObject }
            val mappingIndex = rules.indexOfFirst { rule ->
                rule["inbound"]?.toString()?.contains(mapping["tag"].toString()) == true && rule.has("outbound")
            }
            assertTrue("Missing external mapping route", mappingIndex >= 0)
            val target = rules[mappingIndex]["outbound"].asString
            assertEquals("192.0.2.1", outs(root).getValue(target)["server"].asString)
            if (!test) assertTrue(mappingIndex < rules.indexOfFirst { it["action"]?.asString == "hijack-dns" })
        }
    }

    @Test fun missingOrCyclicHopNeverSilentlyBuildsAPartialRoute() {
        val a = node(1)
        for (selected in listOf(chain(10, 1, 999), chain(10, 1, 10), chain(10))) {
            assertThrows(IllegalArgumentException::class.java) { build(selected, listOf(a, selected)) }
        }
    }
}
