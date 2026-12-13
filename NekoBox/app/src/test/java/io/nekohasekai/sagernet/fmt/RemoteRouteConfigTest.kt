package io.nekohasekai.sagernet.fmt

import com.google.gson.JsonParser
import io.nekohasekai.sagernet.IPv6Mode
import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.database.*
import io.nekohasekai.sagernet.fmt.trojan.TrojanBean
import org.junit.Assert.*
import org.junit.Test

/** Complete production builder fixtures, not a separately reimplemented rule generator. */
class RemoteRouteConfigTest {
    private class Environment(
        val group: ProxyGroup,
        val routeRules: List<RuleEntity>,
        override val routeMode: Int = 0,
        override val remoteDns: String = "https://resolver.example/dns-query",
        override val enableFakeDns: Boolean = true,
    ) : ConfigBuildEnvironment {
        var nodes: List<ProxyEntity> = emptyList()
        override fun packageUid(name: String): Int? = if (name == "mark.via") 10142 else null
        override fun group(id: Long): ProxyGroup? = group.takeIf { it.id == id }
        override fun profiles(ids: List<Long>): List<ProxyEntity> = nodes.filter { it.id in ids }
        override fun profile(id: Long): ProxyEntity? = null
        override fun groupProfiles(id: Long): List<ProxyEntity> = nodes.filter { it.groupId == id }
        override fun rules(): List<RuleEntity> = routeRules
        override fun domainStrategy(tag: String) = ""
        override var serviceMode = Key.MODE_VPN
        override val allowAccess = false
        override var directDns = "192.0.2.53"
        override val enableDnsRouting = true
        override var trafficSniffing = 0
        override val ipv6Mode = IPv6Mode.ENABLE
        override val enableClashAPI = false
        override val enableCacheFile = true
        override val dashboardPanel = "metacubexd"
        override val logLevel = 1
        override val tunImplementation = 0
        override val mtu = 1500
        override val mixedPort = 1080
        override var resolveDestination = false
        override val bypassLanInCore = false
        override val globalCustomConfig = ""
        override val globalAllowInsecure = false
    }


    private fun build(rules: List<RuleEntity>, label: String) =
        build(Environment(ProxyGroup(id = 31, hostsOverride = "node.example: 192.0.2.8"), rules), label)

    private fun build(environment: Environment, label: String, forTest: Boolean = false): com.google.gson.JsonObject {
        val group = environment.group
        val bean = TrojanBean().apply {
            name = "routes-fixture"; serverAddress = "node.example"; serverPort = 443
            password = "fixture-only"; security = "tls"; type = "ws"; initializeDefaultValues()
        }
        val result = buildConfig(ProxyEntity(id = 77, groupId = group.id).putBean(bean),
            forTest = forTest, environment = environment)
        val dir = System.getProperty("NEKOPRO_FIXTURE_DIR") ?: System.getenv("NEKOPRO_FIXTURE_DIR")
        if (!dir.isNullOrBlank()) java.io.File(dir).apply { mkdirs() }.resolve("remote-route-$label.json").writeText(result.config)
        return JsonParser.parseString(result.config).asJsonObject
    }

    @Test fun nestedChainsPreserveDialOrderAndGeneratedDetoursOverCustomJson() {
        val group = ProxyGroup(id = 55, isSelector = true)
        fun node(id: Long, name: String, address: String, custom: String = "") =
            ProxyEntity(id = id, groupId = group.id).putBean(TrojanBean().apply {
                this.name = name
                serverAddress = address
                serverPort = 443
                password = "fixture"
                security = "tls"
                type = "ws"
                customOutboundJson = custom
                initializeDefaultValues()
            })
        val front = node(101, "Front", "front.example")
        val relay = node(102, "Relay", "relay.example", "{\"tag\":\"wrong\",\"detour\":\"missing-outbound\"}")
        val exit = node(103, "Exit", "exit.example")
        val inner = ProxyEntity(id = 201, groupId = group.id).putBean(
            io.nekohasekai.sagernet.fmt.internal.ChainBean().apply {
                name = "Inner"
                proxies = mutableListOf(front.id, relay.id)
                initializeDefaultValues()
            },
        )
        val sharedInner = ProxyEntity(id = 204, groupId = group.id).putBean(
            io.nekohasekai.sagernet.fmt.internal.ChainBean().apply {
                name = "Shared inner"
                proxies = mutableListOf(front.id, relay.id)
                initializeDefaultValues()
            },
        )
        val outer = ProxyEntity(id = 202, groupId = group.id).putBean(
            io.nekohasekai.sagernet.fmt.internal.ChainBean().apply {
                name = "Outer"
                proxies = mutableListOf(inner.id, exit.id)
                initializeDefaultValues()
            },
        )
        val otherExit = node(104, "Other exit", "other.example")
        val secondOuter = ProxyEntity(id = 203, groupId = group.id).putBean(
            io.nekohasekai.sagernet.fmt.internal.ChainBean().apply {
                name = "Second outer"
                proxies = mutableListOf(sharedInner.id, otherExit.id)
                initializeDefaultValues()
            },
        )
        val environment = Environment(group, emptyList()).apply {
            nodes = listOf(front, relay, exit, otherExit, inner, sharedInner, outer, secondOuter)
        }
        val root = JsonParser.parseString(buildConfig(outer, environment = environment).config).asJsonObject
        val outbounds = root.getAsJsonArray("outbounds").map { it.asJsonObject }
        fun outbound(tag: String) = outbounds.single { it["tag"]?.asString == tag }
        val selector = outbounds.single { it["type"]?.asString == "selector" && it["tag"]?.asString == "proxy" }
        val nestedFront = outbound("Outer")
        val nestedFrontTag = nestedFront["detour"].asString
        val nestedRelay = outbound(nestedFrontTag)
        val nestedRelayTag = nestedRelay["detour"].asString
        val nestedExit = outbound(nestedRelayTag)
        val innerFront = outbound("Inner")
        val innerRelay = outbound(innerFront["detour"].asString)
        val secondFront = outbound("Second outer")
        val secondRelayTag = secondFront["detour"].asString
        val secondRelay = outbound(secondRelayTag)
        val secondExit = outbound(secondRelay["detour"].asString)
        assertEquals("exit.example", nestedFront["server"].asString)
        assertEquals("relay.example", nestedRelay["server"].asString)
        assertEquals("front.example", nestedExit["server"].asString)
        assertEquals("relay.example", innerFront["server"].asString)
        assertEquals("front.example", innerRelay["server"].asString)
        assertEquals("other.example", secondFront["server"].asString)
        assertEquals("relay.example", secondRelay["server"].asString)
        assertEquals("front.example", secondExit["server"].asString)
        assertTrue(nestedRelayTag != secondRelayTag)
        assertNotEquals("wrong", nestedRelay["tag"].asString)
        val outboundTags = outbounds.map { it["tag"]?.asString }
        assertEquals(outbounds.size, outboundTags.toSet().size)
        assertNotEquals("missing-outbound", nestedRelay["detour"].asString)
        assertNotEquals("missing-outbound", innerRelay["detour"].asString)
        assertNotEquals("missing-outbound", secondRelay["detour"].asString)
        assertEquals("Outer", selector["default"].asString)
        for (tag in listOf("Front", "Relay", "Exit", "Inner", "Outer", "Second outer")) {
            assertTrue("selector misses $tag", selector["outbounds"].asJsonArray.any { it.asString == tag })
        }
        assertEquals("proxy", root.getAsJsonObject("route")["final"].asString)
    }

    @Test fun rev24SniffModesPreserveDestinationOverrideAndDnsHijackPriority() {
        for (service in listOf(Key.MODE_PROXY, Key.MODE_VPN)) for (mode in 0..2) {
            val env = Environment(ProxyGroup(id = 31), emptyList()).apply {
                serviceMode = service
                trafficSniffing = mode
                resolveDestination = true
                directDns = "local" // also runnable by the unextended rev24 CLI
            }
            val root = build(env, "rev24-$service-sniff-$mode")
            val inbounds = root.getAsJsonArray("inbounds").map { it.asJsonObject }
            assertEquals(if (service == Key.MODE_VPN) setOf("mixed", "tun") else setOf("mixed"),
                inbounds.map { it["type"].asString }.toSet())
            for (inbound in inbounds) {
                assertEquals(mode == 2, inbound["sniff"]?.asBoolean ?: false)
                assertEquals(mode == 2, inbound["sniff_override_destination"]?.asBoolean ?: false)
            }
            val rules = root.getAsJsonObject("route").getAsJsonArray("rules").map { it.asJsonObject }
            val actions = rules.map { it["action"]?.asString }
            val head = (if (mode == 1) listOf("sniff") else emptyList()) +
                listOf("hijack-dns", "hijack-dns", "resolve")
            assertEquals(head, actions.take(head.size))
            assertTrue(rules.none { it.has("sniff_override_destination") })
            val probe = build(env, "rev24-$service-sniff-$mode-test", forTest = true)
            assertEquals(0, probe.getAsJsonArray("inbounds").size())
            assertTrue(probe.getAsJsonObject("route").getAsJsonArray("rules").none {
                it.asJsonObject["action"]?.asString == "sniff"
            })
        }
    }

    @Test fun viaAndManualRulesPinConcreteNodesWhileFinalFollowsSelection() {
        for (selector in listOf(false, true)) {
            val group = ProxyGroup(id = 31, isSelector = selector)
            fun node(id: Long, ip: String) = ProxyEntity(id = id, groupId = group.id).putBean(TrojanBean().apply {
                name = "proxy" // a node may share the selector name (or another display name)
                serverAddress = ip; serverPort = 443; password = "fixture"; initializeDefaultValues()
            })
            val a = node(77, "192.0.2.1")
            val b = node(78, "192.0.2.2")
            val env = Environment(group, listOf(
                RuleEntity(packages = setOf("mark.via", "uninstalled"), outbound = b.id),
                RuleEntity(domains = "full:pinned.example", outbound = a.id),
                RuleEntity(ip = "203.0.113.7/32", outbound = a.id),
                RuleEntity(domains = "full:follow.example", outbound = 0),
                RuleEntity(packages = setOf("uninstalled"), domains = "full:never.example", outbound = b.id),
            )).apply { nodes = listOf(a, b) }
            val result = buildConfig(a, environment = env)
            val dir = System.getProperty("NEKOPRO_FIXTURE_DIR") ?: System.getenv("NEKOPRO_FIXTURE_DIR")
            if (!dir.isNullOrBlank()) java.io.File(dir).apply { mkdirs() }
                .resolve("remote-route-pinned-uid-selector-$selector.json").writeText(result.config)
            val root = JsonParser.parseString(result.config).asJsonObject
            val outs = root.getAsJsonArray("outbounds").map { it.asJsonObject }
            val byTag = outs.associateBy { it["tag"].asString }
            assertEquals(outs.size, byTag.size)
            val route = root.getAsJsonObject("route")
            val rules = route.getAsJsonArray("rules").map { it.asJsonObject }
            val via = rules.single { it.has("user_id") }
            assertEquals(listOf(10142), via.getAsJsonArray("user_id").map { it.asInt })
            assertEquals("192.0.2.2", byTag.getValue(via["outbound"].asString)["server"].asString)
            val pinned = rules.filter { it.toString().contains("pinned.example") || it.toString().contains("203.0.113.7") }
            assertEquals(2, pinned.size)
            for (rule in pinned) assertEquals("192.0.2.1", byTag.getValue(rule["outbound"].asString)["server"].asString)
            assertEquals("proxy", rules.single { it.toString().contains("follow.example") }["outbound"].asString)
            assertEquals("proxy", route["final"].asString)
            assertFalse(root.toString().contains("never.example"))
            if (selector) {
                val main = byTag.getValue("proxy")
                assertEquals(pinned.first()["outbound"], main["default"])
                assertEquals(2, main.getAsJsonArray("outbounds").size())
            }
        }
    }

    @Test fun emptySubscriptionDoesNotEmitCatchAllRouteOrDnsRule() {
        assertEquals(build(emptyList(), "empty-baseline"),
            build(listOf(RuleEntity(builtinKey = "remote_google", enabled = true, outbound = -2)), "empty-cache"))
    }

    @Test fun historicalCacheRetainsOrSemanticsAndDnsActions() {
        for (outbound in listOf(0L, -1L, -2L, 77L)) {
            val root = build(listOf(RuleEntity(builtinKey = "remote_google", cachedRuleCount = 2,
                domains = "domain:fixture.example", ip = "192.0.2.0/24",
                enabled = true, outbound = outbound)), "action-$outbound")
            val rules = root.getAsJsonObject("route").getAsJsonArray("rules").map { it.asJsonObject }
                .filter { it.toString().contains("fixture.example") || it.toString().contains("192.0.2.0/24") }
            assertEquals(2, rules.size)
            assertFalse(rules.any { it.has("domain_suffix") && it.has("ip_cidr") })
            rules.forEach {
                if (outbound == -2L) { assertEquals("reject", it["action"].asString); assertFalse(it.has("outbound")) }
                else assertEquals(if (outbound == -1L) "bypass" else "proxy", it["outbound"].asString)
            }
            val json = root.toString()
            assertFalse(json.contains("Google.yaml")); assertFalse(json.contains("\"type\":\"block\""))
            val proxy = root.getAsJsonArray("outbounds").map { it.asJsonObject }.single { it["tag"]?.asString == "proxy" }
            assertEquals("node.example", proxy["server"].asString)
            val resolverTag = proxy["domain_resolver"].asString
            assertEquals("dns-group-31", resolverTag)
            val resolver = root.getAsJsonObject("dns").getAsJsonArray("servers").map { it.asJsonObject }
                .single { it["tag"]?.asString == resolverTag }
            assertEquals("neko-policy", resolver["type"].asString)
            assertEquals(listOf("192.0.2.8"), resolver.getAsJsonObject("hosts").getAsJsonArray("node.example").map { it.asString })
            if (outbound == -2L) {
                val dns = root.getAsJsonObject("dns").getAsJsonArray("rules").map { it.asJsonObject }
                    .single { it.toString().contains("fixture.example") }
                assertEquals("predefined", dns["action"].asString)
                assertEquals("NOERROR", dns["rcode"].asString)
            }
        }
    }

    @Test fun globalSkipsUserRulesButKeepsNodeDnsAndApplicationDnsSeparate() {
        val group = ProxyGroup(id = 34, dohOverride = "https://private.example/dns-query",
            directDnsOverride = "192.0.2.54")
        val rules = listOf(RuleEntity(domains = "full:rule.example", outbound = -1, enabled = true))
        for (mode in listOf(0, 1)) for (fakeDns in listOf(false, true)) {
            val environment = Environment(group, rules, mode,
                "https://resolver.example/dns-query\nhttps://192.0.2.55/dns-query", fakeDns)
            val root = build(environment, "dns-$mode-$fakeDns")
            val route = root.getAsJsonObject("route")
            val dns = root.getAsJsonObject("dns")
            val servers = dns.getAsJsonArray("servers").associate { it.asJsonObject["tag"].asString to it.asJsonObject }
            val dnsRules = dns.getAsJsonArray("rules").map { it.asJsonObject }
            assertEquals("proxy", route["final"].asString)
            assertEquals("dns-direct", route["default_domain_resolver"].asString)
            assertEquals("dns-remote", dns["final"].asString)
            assertEquals("192.0.2.54", servers.getValue("dns-direct-1")["server"].asString)
            assertEquals("fallback", servers.getValue("dns-remote")["type"].asString)
            assertEquals("proxy", servers.getValue("dns-remote-1")["detour"].asString)
            assertEquals("dns-direct", servers.getValue("dns-remote-1")["domain_resolver"].asString)
            assertEquals("dns-direct", servers.getValue("dns-group-34")["domain_resolver"].asString)
            assertFalse(servers.getValue("dns-group-34").has("detour"))
            val nodeRule = dnsRules.single { it["server"]?.asString == "dns-group-34" }
            assertEquals(listOf("node.example"), nodeRule.getAsJsonArray("domain").map { it.asString })
            assertEquals(mode == 0, route.getAsJsonArray("rules").any { it.toString().contains("rule.example") })
            assertEquals(mode == 0, dnsRules.any { it.toString().contains("rule.example") })
            assertEquals(fakeDns, servers.containsKey("dns-fake"))
            if (fakeDns) {
                val fakeRule = dnsRules.single { it["server"]?.asString == "dns-fake" }
                assertEquals(listOf("tun-in"), fakeRule.getAsJsonArray("inbound").map { it.asString })
                assertEquals("fc00::/18", servers.getValue("dns-fake")["inet6_range"].asString)
            }
            val probe = build(environment, "dns-$mode-$fakeDns-test", forTest = true).getAsJsonObject("dns")
            assertEquals("dns-direct", probe["final"].asString)
            assertFalse(probe.getAsJsonArray("servers").any { it.asJsonObject["tag"].asString == "dns-fake" })
            assertTrue(probe.getAsJsonArray("rules").any { it.asJsonObject["server"]?.asString == "dns-group-34" })
        }
    }

    @Test fun userRulesKeepTheirOriginalAndSemantics() {
        val root = build(listOf(RuleEntity(domains = "full:user.example", ip = "192.0.2.0/24", outbound = -1, enabled = true)), "custom-and")
        val rule = root.getAsJsonObject("route").getAsJsonArray("rules").map { it.asJsonObject }
            .single { it.toString().contains("user.example") }
        assertTrue(rule.has("domain")); assertTrue(rule.has("ip_cidr"))
    }

    @Test fun relayExceptionPrecedesChinaBypassAndUnmatchedTrafficUsesProxy() {
        val root = build(listOf(RuleEntity(domains = "full:relay.example", outbound = 0, enabled = true),
            RuleEntity(domains = "geosite:cn", outbound = -1, enabled = true),
            RuleEntity(ip = "geoip:cn", outbound = -1, enabled = true)), "relay-fallback")
        val route = root.getAsJsonObject("route")
        assertEquals("proxy", route["final"].asString)
        val rules = route.getAsJsonArray("rules").map { it.asJsonObject }
        val explicit = rules.indexOfFirst { it.toString().contains("relay.example") }
        assertTrue(explicit >= 0 && explicit < rules.indexOfFirst { it.toString().contains("geosite:cn") })
        assertTrue(explicit < rules.indexOfFirst { it.toString().contains("geoip:cn") })
        assertEquals("proxy", rules[explicit]["outbound"].asString)
    }

    @Test fun importedRemoteRuleSetOnlyAddsDnsForItsDomainSet() {
        val input = "rssite:https://rules.example/domain.json\nrsip:https://rules.example/china.srs"
        val root = build(listOf(RuleEntity(enabled = true, outbound = -1, legacyRuleSets = input)), "legacy-rules")
        val entries = LegacyRouteRuleSets.parse(input)
        val route = root.getAsJsonObject("route")
        val rules = route.getAsJsonArray("rules").map { it.asJsonObject }
        val sets = route.getAsJsonArray("rule_set").map { it.asJsonObject }.associateBy { it["tag"].asString }
        val match = rules.single { rule -> rule.getAsJsonArray("rule_set")?.any { it.asString == entries[0].tag } == true }
        assertEquals("bypass", match["outbound"].asString)
        assertEquals(entries.map { it.tag }, match.getAsJsonArray("rule_set").map { it.asString })
        for (entry in entries) {
            val set = sets.getValue(entry.tag)
            assertEquals("remote", set["type"].asString)
            assertEquals(entry.format, set["format"].asString)
            assertEquals(entry.url, set["url"].asString)
        }
        val dnsRules = root.getAsJsonObject("dns").getAsJsonArray("rules").map { it.asJsonObject }
        val direct = dnsRules.single { it.toString().contains(entries[0].tag) }
        assertEquals("dns-direct", direct["server"].asString)
        assertFalse(dnsRules.any { it.toString().contains(entries[1].tag) })
        assertFalse(dnsRules.any { it.keySet() == setOf("server") })
    }
}
