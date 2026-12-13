package io.nekohasekai.sagernet.fmt

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import io.nekohasekai.sagernet.IPv6Mode
import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.database.RuleEntity
import io.nekohasekai.sagernet.fmt.trojan.TrojanBean
import io.nekohasekai.sagernet.group.GroupHostMapping
import io.nekohasekai.sagernet.group.GroupHosts
import org.junit.Assert.*
import org.junit.Test

/** Executes the complete production builder, including inbounds/route/custom merges.
 * CI emits these alongside existing fixtures for the production-registry core decoder.
 */
class GroupHostsConfigTest {
    private class Environment(val group: ProxyGroup) : ConfigBuildEnvironment {
        override fun group(id: Long): ProxyGroup? = group.takeIf { it.id == id }
        override fun profiles(ids: List<Long>): List<ProxyEntity> = emptyList()
        override fun profile(id: Long): ProxyEntity? = null
        override fun groupProfiles(id: Long): List<ProxyEntity> = emptyList()
        override fun allProfiles(): List<ProxyEntity> = emptyList()
        override fun rules(): List<RuleEntity> = emptyList()
        override fun domainStrategy(tag: String) = ""
        override val routeMode = 1
        override val serviceMode = Key.MODE_VPN
        override val allowAccess = false
        override val remoteDns = "https://resolver.example/dns-query"
        override val directDns = "192.0.2.53"
        override val enableDnsRouting = false
        override val enableFakeDns = true
        override val trafficSniffing = 0
        override val ipv6Mode = IPv6Mode.ENABLE
        override val enableClashAPI = false
        override val enableGlobalHotSwitch: Boolean get() = false
        override val enableCacheFile = true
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

    private fun bean() = TrojanBean().apply {
        name = "hosts-fixture"
        serverAddress = "node.example"
        serverPort = 443
        password = "fixture-only"
        security = "tls"
        type = "ws"
        initializeDefaultValues()
    }

    private fun build(group: ProxyGroup, bean: TrojanBean, test: Boolean, export: Boolean = false): JsonObject {
        val result = buildConfig(ProxyEntity(id = 77, groupId = group.id).putBean(bean), test, export, Environment(group))
        val root = JsonParser.parseString(result.config).asJsonObject
        assertTrue(root.has("dns")); assertTrue(root.has("route")); assertTrue(root.has("inbounds"))
        if (!test) assertTrue(root.getAsJsonArray("inbounds").any { it.asJsonObject["type"].asString == "tun" })
        val directory = System.getProperty("NEKOPRO_FIXTURE_DIR") ?: System.getenv("NEKOPRO_FIXTURE_DIR")
        if (!directory.isNullOrBlank()) {
            val dir = java.io.File(directory).apply { mkdirs() }
            val mode = if (test) "test" else if (export) "export" else "connection"
            java.io.File(dir, "group-hosts-${group.id}-${group.applyHosts}-${group.rewriteHosts}-$mode.json").writeText(result.config)
        }
        return root
    }
    private fun outbound(root: JsonObject) = root.getAsJsonArray("outbounds").map { it.asJsonObject }
        .single { it["tag"]?.asString == "proxy" }

    @Test fun mappingAndRestoreWorkInConnectionAndTestWithoutMutatingIdentity() {
        for (test in listOf(false, true)) for (apply in listOf(true, false)) {
            val group = ProxyGroup(id = 31, hostsOverride = "node.example: alias.example\nalias.example: 192.0.2.9", applyHosts = apply)
            val original = bean()
            if (apply) io.nekohasekai.sagernet.group.GroupHostMapping.rewrite(original,
                io.nekohasekai.sagernet.group.GroupHosts.parseHosts(group.hostsOverride), true)
            val root = build(group, original, test)
            val out = outbound(root)
            assertEquals("node.example", out["server"].asString)
            assertEquals("dns-group-31", out["domain_resolver"].asString)
            val policy = root.getAsJsonObject("dns").getAsJsonArray("servers").single {
                it.asJsonObject["tag"].asString == "dns-group-31"
            }.asJsonObject.getAsJsonObject("hosts")
            assertEquals("alias.example", policy.getAsJsonArray("node.example")[0].asString)
            assertEquals("192.0.2.9", policy.getAsJsonArray("alias.example")[0].asString)
            assertEquals(if (apply) "192.0.2.9" else "node.example", original.serverAddress)
            assertEquals("", original.sni)
            assertEquals("", original.host)
            assertTrue(root.getAsJsonObject("dns").getAsJsonArray("servers").any { it.asJsonObject["type"].asString == "neko-policy" })
        }
    }

    @Test fun textualAliasesDialTheirTargetsInVpnAndUrlTestRegardlessOfPersistence() {
        val cases = listOf("测试yyds.com" to "192.0.2.19", "测试yyds" to "dial.example.test", "测试 节点" to "2001:db8::19")
        cases.forEachIndexed { i, (alias, target) ->
            val targetText = if (':' in target) "'$target'" else target
            for (rewrite in listOf(false, true)) for (forTest in listOf(false, true)) {
                val group = ProxyGroup(id = 41L + i, rewriteHosts = rewrite, hostsOverride = "$alias:$targetText",
                    dohOverride = "proxy-server-nameserver-policy: {dial.example.test: 'https://resolver.example.test/dns-query'}")
                val profile = bean().apply {
                    serverAddress = alias
                    if (i != 0) {
                        sni = "tls.example.test"
                        host = "ws.example.test"
                    }
                }
                if (rewrite) assertTrue(GroupHostMapping.rewrite(profile, GroupHosts.parseHosts(group.hostsOverride), true))
                val out = outbound(build(group, profile, forTest))
                assertEquals(target, out["server"].asString)
                assertEquals("dns-group-${group.id}", out["domain_resolver"].asString)
                assertEquals("fixture-only", out["password"].asString)
                val identity = GroupHostMapping.dnsIdentity(alias)
                assertEquals(if (i == 0) identity else "tls.example.test", out.getAsJsonObject("tls")["server_name"].asString)
                assertEquals(if (i == 0) "$identity:443" else "ws.example.test",
                    out.getAsJsonObject("transport").getAsJsonObject("headers")["Host"].asString)
                assertEquals(if (rewrite) target else alias, profile.serverAddress)
                assertEquals(if (i == 0) "" else "tls.example.test", profile.sni)
                assertEquals(if (i == 0) "" else "ws.example.test", profile.host)
                val tcp = TcpEntryDnsConfig.load(group, Environment(group))
                assertEquals(target, tcp.dialTarget(GroupHostMapping.originalAddress(profile).orEmpty()))
                if (i == 1) {
                    val config = JsonParser.parseString(requireNotNull(tcp.forHost(target, mapped = true))).asJsonObject
                    val resolver = config.getAsJsonObject("dns").getAsJsonArray("servers").map { it.asJsonObject }
                        .single { it["tag"].asString == tcp.resolverTag }
                    assertEquals(target, resolver.getAsJsonArray("server_rules").single().asJsonObject["pattern"].asString)
                }
            }
        }
    }

    @Test fun textAliasMappingRespectsCustomServerAndIdentityAfterTheOutboundMerge() {
        val group = ProxyGroup(id = 44, hostsOverride = "测试yyds.com:192.0.2.21")
        val input = bean().apply {
            customOutboundJson = """{"server":"测试yyds.com","tls":{"server_name":"custom.example.test"},"transport":{"headers":{"hOSt":"front.example.test"}}}"""
        }
        val out = outbound(build(group, input, true))
        assertEquals("192.0.2.21", out["server"].asString)
        assertEquals("custom.example.test", out.getAsJsonObject("tls")["server_name"].asString)
        val headers = out.getAsJsonObject("transport").getAsJsonObject("headers")
        assertEquals("front.example.test", headers["hOSt"].asString)
        assertFalse(headers.has("Host"))
        assertEquals("node.example", input.serverAddress)
    }

    @Test fun multipleAddressesRemainInResolverAndPrivateDohKeepsOrderedBackups() {
        for (test in listOf(false, true)) {
            val group = ProxyGroup(id = 32, hostsOverride = "node.example: [192.0.2.9, '2001:db8::9']",
                outboundDns = "https://private-a.example/dns-query\nhttps://private-b.example/dns-query")
            val root = build(group, bean(), test)
            assertEquals("node.example", outbound(root)["server"].asString)
            val servers = root.getAsJsonObject("dns").getAsJsonArray("servers").map { it.asJsonObject }
            val hosts = servers.single { it["tag"].asString == "dns-group-32" }.getAsJsonObject("hosts")
            assertEquals(2, hosts.getAsJsonArray("node.example").size())
            val fallback = servers.single { it["tag"].asString == "dns-group-32-upstream" }
            assertEquals("fallback", fallback["type"].asString)
            assertEquals(listOf("dns-group-32-1", "dns-group-32-2"), fallback.getAsJsonArray("servers").map { it.asString })
        }
    }

    @Test fun importedSubscriptionProxyResolversReachTheGeneratedNodeDialerInOrder() {
        val first = "https://first.example/dns-query"
        val second = "tls://second.example:853"
        val group = ProxyGroup(id = 36, type = io.nekohasekai.sagernet.GroupType.SUBSCRIPTION,
            subscription = io.nekohasekai.sagernet.database.SubscriptionBean().apply {
                autoAdoptNodeDns = true
                adoptedNodeDns = "$first\n$second"
            }, importedDnsYaml = "enable: true\nproxy-server-nameserver: [$first, $second]")
        for (test in listOf(false, true)) {
            val root = build(group, bean(), test)
            val dialer = outbound(root)
            assertEquals("dns-group-36", dialer["domain_resolver"].asString)
            val servers = root.getAsJsonObject("dns").getAsJsonArray("servers").map { it.asJsonObject }
            val primary = servers.single { it["tag"].asString == "dns-group-36-up-1" }
            val backup = servers.single { it["tag"].asString == "dns-group-36-up-2" }
            assertEquals("first.example", primary["server"].asString)
            assertEquals("second.example", backup["server"].asString)
            assertEquals(listOf("dns-group-36-up-1", "dns-group-36-up-2"),
                servers.single { it["tag"].asString == "dns-group-36" }.getAsJsonArray("fallback").map { it.asString })
        }
        group.subscription?.autoAdoptNodeDns = false
        val disabled = build(group, bean(), true)
        assertFalse(disabled.toString().contains("first.example"))
        group.subscription?.autoAdoptNodeDns = true
        group.dohOverride = ""
        assertFalse(build(group, bean(), true).toString().contains("first.example"))
    }

    @Test fun publicJsonExportDoesNotContainPrivateHostsOrMappedAddresses() {
        val group = ProxyGroup(id = 33, hostsOverride = "node.example: 192.0.2.99\nprivate.internal: 192.0.2.100")
        val root = build(group, bean(), false, true)
        assertEquals("node.example", outbound(root)["server"].asString)
        assertFalse(root.toString().contains("192.0.2.99"))
        assertFalse(root.toString().contains("private.internal"))
        assertFalse(root.toString().contains("neko-policy"))
    }

    @Test fun storedHostsTargetWinsForPublicUriAndJsonWithoutLeakingHostsTable() {
        val group = ProxyGroup(id = 35, hostsOverride = "node.example: dial.example\nprivate.internal: 192.0.2.100")
        val input = bean().apply { sni = "tls.example"; host = "ws.example" }
        assertTrue(GroupHostMapping.rewrite(input, GroupHosts.parseHosts(group.hostsOverride), true))
        val profile = ProxyEntity(groupId = group.id).putBean(input)
        val link = profile.exportLink(false, "192.0.2.77")
        assertTrue(link, "@dial.example:443" in link)
        assertTrue(link, "sni=tls.example" in link && "host=ws.example" in link)
        val root = build(group, input, false, true)
        val out = outbound(root)
        assertEquals("dial.example", out["server"].asString)
        assertEquals("tls.example", out.getAsJsonObject("tls")["server_name"].asString)
        assertFalse(root.toString().contains("private.internal"))
        assertEquals("node.example", input.mappedOriginalAddress)
        assertEquals("dial.example", input.serverAddress)
    }

    @Test fun savedDomainPolicyReachesConnectionAndBothLatencyPaths() {
        val saved = """
            nameserver-policy: { '+.web.example': 'https://general.example/dns-query' }
            proxy-server-nameserver-policy:
              node.example: [https://primary.example/dns-query, tls://backup.example:853]
              '*.hop.example': https://wild.example/dns-query
        """.trimIndent()
        val group = KryoConverters.deserialize(ProxyGroup(),
            KryoConverters.serialize(ProxyGroup(id = 34, dohOverride = saved)))
        assertEquals(saved, group.dohOverride)
        fun servers(root: JsonObject) = root.getAsJsonObject("dns").getAsJsonArray("servers")
            .map { it.asJsonObject }.associateBy { it["tag"].asString }
        fun endpoints(root: JsonObject): List<String> {
            val servers = servers(root)
            val rule = servers.getValue("dns-group-34").getAsJsonArray("server_rules").map { it.asJsonObject }
                .single { it["pattern"].asString == "node.example" }
            return rule.getAsJsonArray("servers").map { servers.getValue(it.asString)["server"].asString }
        }
        for (test in listOf(false, true)) {
            val root = build(group, bean(), test)
            assertEquals("dns-group-34", outbound(root)["domain_resolver"].asString)
            assertEquals(listOf("primary.example", "backup.example"), endpoints(root))
            val general = servers(root).getValue("dns-group-hosts-general")
            assertFalse(general.has("server_rules"))
            assertEquals("+.web.example", general.getAsJsonArray("rules").single().asJsonObject["pattern"].asString)
        }
        val tcp = TcpEntryDnsConfig.load(group, Environment(group))
        val tcpConfig = JsonParser.parseString(requireNotNull(tcp.forHost("node.example"))).asJsonObject
        assertEquals(tcp.resolverTag, tcpConfig.getAsJsonObject("dns")["final"].asString)
        assertEquals(listOf("primary.example", "backup.example"), endpoints(tcpConfig))
        assertNotNull(tcp.forHost("one.hop.example"))
        assertNull(tcp.forHost("two.one.hop.example"))
        assertNull(tcp.forHost("hop.example"))
        assertFalse(build(group, bean(), false, true).toString().contains("primary.example"))
        group.dohEnabled = false
        assertNull(TcpEntryDnsConfig.load(group, Environment(group)).forHost("node.example"))
        assertFalse("dns-group-34" in servers(build(group, bean(), false)))
    }
}
