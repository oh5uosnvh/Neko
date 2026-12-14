package io.nekohasekai.sagernet.fmt

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import io.nekohasekai.sagernet.IPv6Mode
import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.database.RuleEntity
import io.nekohasekai.sagernet.fmt.hysteria.HysteriaBean
import io.nekohasekai.sagernet.fmt.internal.ChainBean
import io.nekohasekai.sagernet.fmt.socks.SOCKSBean
import io.nekohasekai.sagernet.fmt.trojan.TrojanBean
import io.nekohasekai.sagernet.fmt.trojan_go.TrojanGoBean
import moe.matsuri.nb4a.proxy.config.ConfigBean
import org.junit.Assert.*
import org.junit.Test

/** Exercises the production builder, including outbound custom merges and serialized routes. */
class ChainConfigRegressionTest {
    private class Environment(
        nodes: List<ProxyEntity>,
        groups: List<ProxyGroup> = emptyList(),
        private val routeRules: List<RuleEntity> = emptyList(),
    ) : ConfigBuildEnvironment {
        private val nodesById = nodes.associateBy { it.id }
        private val groupsById = groups.associateBy { it.id }
        override fun group(id: Long) = groupsById[id]
        override fun profile(id: Long) = nodesById[id]
        // Simulate a DB lookup that returns unique rows independently of the request order.
        override fun profiles(ids: List<Long>) = nodesById.values.filter { it.id in ids }.sortedBy { it.id }
        override fun groupProfiles(id: Long) = nodesById.values.filter { it.groupId == id }
        override fun rules() = routeRules
        override fun domainStrategy(tag: String) = ""
        override val routeMode = if (routeRules.isEmpty()) 1 else 0
        override val serviceMode = Key.MODE_PROXY
        override val allowAccess = false
        override val remoteDns = "https://resolver.example/dns-query"
        override val directDns = "192.0.2.53"
        override val enableDnsRouting = false
        override val enableFakeDns = false
        override val trafficSniffing = 1
        override val ipv6Mode = IPv6Mode.ENABLE
        override val enableClashAPI = false
        override var enableGlobalHotSwitch = false
        override val enableCacheFile = false
        override val dashboardPanel = "metacubexd"
        override val logLevel = 1
        override val tunImplementation = 0
        override val mtu = 1500
        override val mixedPort = 1080
        override val resolveDestination = true
        override val bypassLanInCore = true
        override val globalCustomConfig = ""
        override val globalAllowInsecure = false
    }

    private fun node(id: Long, bean: AbstractBean, group: Long = 1) =
        ProxyEntity(id = id, groupId = group).putBean(bean.apply { initializeDefaultValues() })

    private fun socks(id: Long, group: Long = 1) = node(id, SOCKSBean().apply {
        name = "node-$id"
        serverAddress = "node-$id.example"
    }, group)

    private fun chain(id: Long, vararg children: ProxyEntity, group: Long = 1, label: String = "chain-$id") =
        node(id, ChainBean().apply {
            name = label
            proxies = children.map { it.id }.toMutableList()
        }, group)

    private fun trojan(id: Long, group: Long = 1, label: String = "node-$id") = node(id, TrojanBean().apply {
        name = label
        serverAddress = "node-$id.example"
        serverPort = 443
        password = "fixture"
        enableMux = true
    }, group)

    private fun JsonObject.text(key: String) = get(key)?.takeUnless { it.isJsonNull }?.asString
    private fun JsonObject.objects(key: String) = getAsJsonArray(key).map { it.asJsonObject }
    private fun JsonObject.strings(key: String) = getAsJsonArray(key)?.map { it.asString }.orEmpty()
    private fun ConfigBuildResult.root() = JsonParser.parseString(config).asJsonObject
    private fun JsonObject.outbounds() = objects("outbounds").let { rows ->
        val byTag = rows.associateBy { it.text("tag") }
        assertEquals("duplicate outbound tag", rows.size, byTag.size)
        byTag
    }

    @Test fun nestedOrderRepeatedHopsAndGroupWrappersSurviveAllBuildModes() {
        val landing = socks(1, 2)
        val front = socks(2, 2)
        val a = socks(3)
        val b = socks(4)
        val c = socks(5)
        val inner = chain(6, a, b)
        val rootChain = chain(7, a, inner, c)
        val landingChain = chain(8, b, landing, group = 2)
        val frontChain = chain(9, front, c, group = 2)
        val env = Environment(listOf(landing, front, a, b, c, inner, rootChain, landingChain, frontChain),
            listOf(ProxyGroup(id = 1, frontProxy = frontChain.id, landingProxy = landingChain.id)))
        for ((test, export) in listOf(false to false, true to false, false to true)) {
            val result = buildConfig(rootChain, forTest = test, forExport = export, environment = env)
            val outbounds = result.root().outbounds()
            var tag: String? = TAG_PROXY
            val seen = mutableSetOf<String>()
            // Each wrapper is a chain too: [b, landing] and [front, c]
            // become [landing, b] and [c, front] when following detours from the exit.
            for ((index, hop) in listOf(landing, b, c, b, a, a, c, front).withIndex()) {
                assertTrue("reused hop tag: $tag", seen.add(requireNotNull(tag)))
                val outbound = outbounds.getValue(tag)
                assertEquals("hop $index (test=$test, export=$export)", hop.requireBean().serverAddress, outbound.text("server"))
                tag = outbound.text("detour")
            }
            assertNull(tag)
            assertEquals(setOf(rootChain.id, landing.id, c.id, b.id, a.id, front.id),
                result.trafficMap.getValue(TAG_PROXY).map { it.id }.toSet())
            assertEquals(6, result.trafficMap.getValue(TAG_PROXY).size)
        }
    }

    @Test fun globalHotSwitchOnlyIncludesNodesFromSelectedGroup() {
        val first = socks(41, group = 1)
        val sameGroup = socks(42, group = 1)
        val otherGroup = socks(43, group = 2)
        val env = Environment(listOf(first, sameGroup, otherGroup), listOf(ProxyGroup(id = 1), ProxyGroup(id = 2))).apply {
            enableGlobalHotSwitch = true
        }
        val result = buildConfig(first, environment = env)
        val selector = result.root().outbounds().getValue(TAG_PROXY)
        val firstTag = result.profileTagMap.getValue(first.id)
        val sameGroupTag = result.profileTagMap.getValue(sameGroup.id)
        assertEquals("selector", selector.text("type"))
        assertEquals(1L, result.selectorGroupId)
        assertTrue(result.preserveConnectionsOnSelectorSwitch)
        assertEquals(firstTag, selector.text("default"))
        assertEquals(setOf(firstTag, sameGroupTag), selector.strings("outbounds").toSet())
        assertFalse(result.profileTagMap.containsKey(otherGroup.id))
        assertFalse(selector["interrupt_exist_connections"]?.asBoolean ?: true)
    }

    @Test fun selectorAndExplicitRuleEntriesStaySeparateFromSharedFrontsAndTheirMux() {
        val front = trojan(11, label = TAG_DIRECT)
        val plain = socks(12)
        val mux = trojan(13)
        val first = chain(14, front, plain, label = TAG_DIRECT)
        val second = chain(15, front, mux)
        val third = chain(16, front, plain)
        plain.requireBean().customOutboundJson = """{"tag":"direct","detour":"bypass"}"""
        val rule = RuleEntity(domains = "full:route.example", outbound = front.id)
        val env = Environment(listOf(first, second, third, front, plain, mux),
            listOf(ProxyGroup(id = 1, isSelector = true)), listOf(rule))
        val result = buildConfig(first, environment = env)
        val root = result.root()
        val outbounds = root.outbounds()
        val selector = outbounds.getValue(TAG_PROXY)
        val firstTag = result.profileTagMap.getValue(first.id)
        val secondTag = result.profileTagMap.getValue(second.id)
        val thirdTag = result.profileTagMap.getValue(third.id)
        val standaloneTag = result.profileTagMap.getValue(front.id)
        assertEquals(firstTag, selector.text("default"))
        assertEquals(result.profileTagMap.values.toSet(), selector.strings("outbounds").toSet())
        assertNotEquals(firstTag, standaloneTag)
        assertEquals("direct", outbounds.getValue(TAG_DIRECT).text("type"))
        val firstFront = outbounds.getValue(firstTag).text("detour")
        val secondFront = outbounds.getValue(secondTag).text("detour")
        assertEquals(firstFront, outbounds.getValue(thirdTag).text("detour"))
        assertNotEquals(firstFront, secondFront)
        assertNotEquals(standaloneTag, firstFront)
        assertNotEquals(standaloneTag, secondFront)
        assertTrue(outbounds.getValue(firstFront).getAsJsonObject("multiplex")["enabled"].asBoolean)
        assertTrue(outbounds.getValue(secondTag).getAsJsonObject("multiplex")["enabled"].asBoolean)
        assertFalse(outbounds.getValue(secondFront).has("multiplex"))
        assertEquals(standaloneTag, root.getAsJsonObject("route").objects("rules")
            .single { "route.example" in it.strings("domain") }.text("outbound"))
        assertEquals(listOf(front.id), result.trafficMap.getValue(standaloneTag).map { it.id })
    }

    @Test fun mappedPluginOccurrencesKeepSeparatePortsRoutesAndGroupResolvers() {
        val plugin = node(21, TrojanGoBean().apply {
            serverAddress = "shared.example"
            serverPort = 53
            customOutboundJson = """{"tag":"direct","server":"wrong.example","server_port":1,"detour":"bypass"}"""
        }, group = 2)
        val front = socks(22, 3).apply { requireBean().serverAddress = "shared.example" }
        val selected = chain(23, front, plugin, plugin)
        val standalone = RuleEntity(domains = "full:standalone.example", outbound = plugin.id)
        val env = Environment(listOf(plugin, front, selected), listOf(
            ProxyGroup(id = 2, outboundDns = "https://plugin-dns.example/dns-query"),
            ProxyGroup(id = 3, outboundDns = "https://front-dns.example/dns-query"),
        ), listOf(standalone))
        val sourceBean = plugin.requireBean()
        val result = buildConfig(selected, environment = env)
        val root = result.root()
        val outbounds = root.outbounds()
        val inbounds = root.objects("inbounds")
        val mappings = inbounds.filter { it.text("type") == "direct" }
        val plugins = result.externalIndex.flatMap { it.chain.entries }
        assertEquals(3, mappings.size)
        assertEquals(3, plugins.size)
        assertEquals(7, (inbounds.map { it["listen_port"].asInt } + plugins.map { it.key }).toSet().size)
        assertEquals(3, mappings.map { it.text("tag") }.toSet().size)
        assertTrue(plugins.all { it.value.requireBean() !== sourceBean })
        assertEquals("shared.example", sourceBean.finalAddress)
        assertEquals(53, sourceBean.finalPort)

        val rules = root.getAsJsonObject("route").objects("rules")
        val hijack = rules.indexOfFirst { it.text("action") == "hijack-dns" }
        assertTrue(hijack >= 0)
        fun followMapping(tag: String): String {
            val bridge = outbounds.getValue(tag)
            assertEquals("socks", bridge.text("type"))
            assertEquals(LOCALHOST, bridge.text("server"))
            assertFalse(bridge.has("detour"))
            val bean = plugins.single { it.key == bridge["server_port"].asInt }.value.requireBean()
            assertEquals(LOCALHOST, bean.finalAddress)
            val inbound = mappings.single { it["listen_port"].asInt == bean.finalPort }
            assertEquals("shared.example", inbound.text("override_address"))
            assertEquals(53, inbound["override_port"].asInt)
            val matched = rules.withIndex().filter { inbound.text("tag") in it.value.strings("inbound") }
            assertEquals(2, matched.size)
            assertEquals("resolve", matched[0].value.text("action"))
            assertEquals("dns-group-2", matched[0].value.text("server"))
            assertTrue(matched[1].index < hijack)
            return requireNotNull(matched[1].value.text("outbound"))
        }
        val secondPlugin = followMapping(TAG_PROXY)
        assertNotEquals(TAG_PROXY, secondPlugin)
        val frontTag = followMapping(secondPlugin)
        assertEquals("dns-group-3", outbounds.getValue(frontTag).text("domain_resolver"))
        val pinned = result.profileTagMap.getValue(plugin.id)
        assertEquals(TAG_DIRECT, followMapping(pinned))
        assertEquals(pinned, rules.single { "standalone.example" in it.strings("domain") }.text("outbound"))
        val dns = root.getAsJsonObject("dns")
        assertEquals("reject", dns.objects("rules").single { "shared.example" in it.strings("domain") }.text("action"))
        assertTrue(dns.objects("servers").map { it.text("tag") }.containsAll(listOf("dns-group-2", "dns-group-3")))
    }

    @Test fun invalidChainGraphsFailInsteadOfSilentlyDroppingHops() {
        fun rejected(selected: ProxyEntity, nodes: List<ProxyEntity>, message: String) {
            val error = assertThrows(IllegalStateException::class.java) {
                buildConfig(selected, forTest = true, environment = Environment(nodes))
            }
            assertTrue(error.message, error.message.orEmpty().contains(message))
        }
        val a = socks(31)
        val b = chain(32, a)
        val cycle = chain(33, b)
        (b.requireBean() as ChainBean).proxies = mutableListOf(cycle.id)
        rejected(cycle, listOf(a, b, cycle), "33 -> 32 -> 33")
        rejected(chain(34, a), emptyList(), "Missing proxy chain member 31")
        rejected(chain(35), emptyList(), "Empty proxy chain")
        val full = node(36, ConfigBean().apply { type = 0; config = "{}" })
        rejected(chain(37, a, full), listOf(a, full), "Full configuration profile 36")
        val fakeTcp = node(38, HysteriaBean().apply { protocol = HysteriaBean.PROTOCOL_FAKETCP })
        rejected(chain(39, a, fakeTcp), listOf(a, fakeTcp), "External proxy profile 38 cannot dial")
        val direct = node(40, ConfigBean().apply { type = 1; config = """{"type":"direct"}""" })
        rejected(chain(41, a, direct), listOf(a, direct), "Outbound type direct cannot dial")
    }
}
