package io.nekohasekai.sagernet.group

import io.nekohasekai.sagernet.fmt.AbstractBean
import io.nekohasekai.sagernet.fmt.http.HttpBean
import io.nekohasekai.sagernet.fmt.hysteria.HysteriaBean
import io.nekohasekai.sagernet.fmt.shadowsocks.ShadowsocksBean
import io.nekohasekai.sagernet.fmt.socks.SOCKSBean
import io.nekohasekai.sagernet.fmt.trojan.TrojanBean
import io.nekohasekai.sagernet.fmt.tuic.TuicBean
import io.nekohasekai.sagernet.fmt.v2ray.VMessBean
import java.io.File
import kotlinx.coroutines.runBlocking
import moe.matsuri.nb4a.proxy.anytls.AnyTLSBean
import okio.ByteString.Companion.encodeUtf8
import org.junit.Assert.*
import org.junit.Test
import org.yaml.snakeyaml.Yaml

class GroupExportTest {
    private val fixtureUuid = "00000000-0000-4000-8000-000000000001"

    private fun <T : AbstractBean> T.endpoint(label: String): T = apply {
        name = label
        serverAddress = "node.example.test"
        serverPort = 443
        initializeDefaultValues()
    }

    @Test fun clipboardCountLimitRunsBeforeEncodingEvenForSmallPayloads() {
        assertEquals("small", GroupClipboardExport.payloadOrNull(200) { "small" })
        assertNull(GroupClipboardExport.payloadOrNull(201) { error("Over-limit groups must bypass encoding") })
        assertNull(GroupClipboardExport.payloadOrNull(Long.MAX_VALUE) { error("Do not narrow the DAO count") })
        assertFalse(GroupClipboardExport.canEncode(201))
        assertNull(GroupClipboardExport.payloadOrNull(200) { "界".repeat(64 * 1024 + 1) })
        assertNotNull(GroupClipboardExport.payloadOrNull(200) { "界".repeat(64 * 1024) })
    }

    @Test fun oversizedGroupOpensTheChooserExactlyOnceAndNeverWritesClipboard() {
        var chooserCount = 0
        var clipboard: String? = "unchanged"
        val payload = GroupClipboardExport.payloadOrNull(201) { error("must not encode") }
        GroupClipboardExport.deliver(payload, openFile = { chooserCount++ }) { clipboard = it }
        assertEquals(1, chooserCount)
        assertEquals("unchanged", clipboard)
        GroupClipboardExport.deliver(GroupClipboardExport.payloadOrNull(200) { "copy" }, openFile = { chooserCount++ }) {
            clipboard = it
        }
        assertEquals(1, chooserCount)
        assertEquals("copy", clipboard)
    }

    @Test fun yamlPreservesStringsAndUniqueOrderedNodeReferences() {
        val secret = "  :#[]\nfixture password  "
        val ss = ShadowsocksBean().endpoint("DIRECT").apply {
            method = "aes-128-gcm"
            password = secret
            plugin = "obfs-local;obfs=http;obfs-host=obfs.example.test"
        }
        val socks = SOCKSBean().endpoint("DIRECT").apply {
            username = "00123"
            password = "false"
        }
        val config = read(GroupYamlExport.build(listOf(ss, socks, SOCKSBean().endpoint("yes"))))
        val proxies = proxies(config)
        val names = listOf("DIRECT 01", "DIRECT 02", "yes")
        assertEquals(names, proxies.map { it["name"] })
        assertEquals(secret, proxies[0]["password"])
        assertEquals("ss", proxies[0]["type"])
        assertEquals(mapOf("mode" to "http", "host" to "obfs.example.test"), proxies[0]["plugin-opts"])
        assertEquals("00123", proxies[1]["username"])
        assertEquals("false", proxies[1]["password"])
    }

    @Test fun yamlAllocatesDuplicateNamesAndSkipsExistingNamesInInputOrder() {
        fun names(vararg values: String, template: String? = null) = proxies(
            read(GroupYamlExport.build(values.map { SOCKSBean().endpoint(it) }, template)),
        ).map { it["name"] }

        assertEquals(listOf("香港 01", "香港 02"), names("香港", "香港"))
        assertEquals(listOf("1-香港 01", "2-香港 01"), names("香港 01", "香港 01"))
        assertEquals(listOf("香港 02", "香港 03", "香港 01"), names("香港", "香港", "香港 01"))
        assertEquals(
            listOf("香港 02", "香港 04", "2-香港 01", "3-香港 01", "1-香港 01", "PASS-RULE 01", "Select 01"),
            names("香港", "香港", "香港 01", "香港 01", "1-香港 01", "PASS-RULE", "Select", template = """
                proxies:
                  - {name: 香港 03, type: socks5, server: template.example.test, port: 1080}
                proxy-groups:
                  - {name: Select, type: select, proxies: [DIRECT]}
            """.trimIndent()).drop(1),
        )
    }

    @Test fun storedClashYamlIsExportedVerbatimWithoutReadingNodesOrTemplate() = runBlocking {
        val source = "\uFEFF# original comment  \r\n---\r\n'proxies':  \r\n" +
            "  - {name: 香港, type: socks5, server: fixture.example.test, port: 1080}\r\n" +
            "  - {name: 香港, type: custom-fixture}\r\n\r\n# no trailing newline  "
        val result = GroupYamlExport.fromSource(source, { error("nodes") }, { error("template") }) { error("link") }
        assertArrayEquals(source.toByteArray(Charsets.UTF_8), checkNotNull(result.document).toByteArray(Charsets.UTF_8))
        assertEquals(0, result.omitted)
        val providerOnly = "{mode: rule, 'proxy-providers': {fixture: {type: file, path: './fixture.yaml'}}}"
        assertEquals(providerOnly, GroupYamlDocument.originalClashYaml(providerOnly))
        val merged = "defaults: &base {proxies: []}\n<<: *base\n"
        assertEquals(merged, GroupYamlDocument.originalClashYaml(merged))
        assertNull(GroupYamlDocument.originalClashYaml("outbounds: [{type: socks5}]"))
        assertNull(GroupYamlDocument.originalClashYaml("payload: |\n  proxies: []"))
        assertNull(GroupYamlDocument.originalClashYaml("proxies: ["))
    }

    @Test fun storedPlainAndWrappedLinksUseNativeConversionAndCountOmissions() = runBlocking {
        val links = listOf(
            "socks5://u:p@one.example.test:1080#香港 01",
            "fixture-unsupported://fixture-that-must-not-leak.example.test",
            "socks5://second.example.test:1080#香港 01",
        )
        val text = "# stored feed\n${links[0]} ${links[1]}\r\n${links[2]}\n"
        for (source in listOf(text, text.encodeUtf8().base64(), text.encodeUtf8().base64Url().trimEnd('='))) {
            val parsed = mutableListOf<String>()
            val result = GroupYamlExport.fromSource(source, { error("local nodes") }, { "mode: rule" }) { link ->
                parsed += link
                when (link) {
                    links[0], links[2] -> SOCKSBean().endpoint("香港 01")
                    else -> error("invalid fixture link")
                }
            }
            assertEquals(links, parsed)
            assertEquals(1, result.omitted)
            assertFalse(checkNotNull(result.document).contains("fixture-that-must-not-leak"))
            assertEquals(listOf("1-香港 01", "2-香港 01"), proxies(read(result)).map { it["name"] })
        }
    }

    @Test fun otherSourcesUseLocalBeansAndEmptyConversionsDoNotReadTemplate() = runBlocking {
        val result = GroupYamlExport.fromSource("outbounds: []", { listOf(SOCKSBean().endpoint("local")) },
            { "mode: rule" }) { error("not a feed") }
        assertEquals("local", proxies(read(result)).single()["name"])
        val empty = GroupYamlExport.fromSource(null, { emptyList() }, { error("template") }) { error("link") }
        assertEquals(0, empty.omitted)
        assertNull(empty.document)
    }

    @Test fun yamlUsesMihomoTransportAndAuthenticationFields() {
        val vmess = VMessBean().endpoint("VMess").apply {
            uuid = fixtureUuid
            alterId = 0
            security = "tls"
            type = "ws"
            sni = "sni.example.test"
            alpn = "h2,http/1.1"
            path = "/socket?ed=512"
            wsMaxEarlyData = 1024
            host = "ws.example.test"
        }
        val vless = VMessBean().endpoint("VLESS").apply {
            uuid = fixtureUuid
            alterId = -1
            security = "tls"
            type = "grpc"
            path = "fixture-service"
            realityPubKey = "AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE"
            realityShortId = "0001"
            packetEncoding = 2
        }
        val hy2 = HysteriaBean().endpoint("HY2").apply {
            serverPorts = "443,5000:5010"
            authPayload = "000001"
            obfuscation = "salamander fixture"
            hopInterval = 20
        }
        val trojan = TrojanBean().endpoint("Trojan").apply { password = "fixture#trojan" }
        val http = HttpBean().endpoint("HTTP").apply { username = "user"; password = "fixture#http" }
        val tuic = TuicBean().endpoint("TUIC").apply { uuid = fixtureUuid; token = "fixture#tuic" }
        val anyTls = AnyTLSBean().endpoint("AnyTLS").apply { password = "fixture#anytls" }
        val result = GroupYamlExport.build(listOf(vmess, vless, hy2, trojan, http, tuic, anyTls))
        assertEquals(0, result.omitted)
        val nodes = proxies(read(result))
        assertEquals("sni.example.test", nodes[0]["servername"])
        assertEquals(listOf("h2", "http/1.1"), nodes[0]["alpn"])
        assertEquals(mapOf("path" to "/socket", "headers" to mapOf("Host" to "ws.example.test"),
            "max-early-data" to 1024, "early-data-header-name" to "Sec-WebSocket-Protocol"), nodes[0]["ws-opts"])
        assertEquals(mapOf("grpc-service-name" to "fixture-service"), nodes[1]["grpc-opts"])
        assertEquals("0001", (nodes[1]["reality-opts"] as Map<*, *>)["short-id"])
        assertEquals("chrome", nodes[1]["client-fingerprint"])
        assertEquals("xudp", nodes[1]["packet-encoding"])
        assertEquals("443,5000-5010", nodes[2]["ports"])
        assertEquals("20", nodes[2]["hop-interval"])
        assertEquals("000001", nodes[2]["password"])
        assertEquals("salamander fixture", nodes[2]["obfs-password"])
        assertEquals(listOf("trojan", "http", "tuic", "anytls"), nodes.drop(3).map { it["type"] })
        assertEquals("fixture#anytls", nodes.last()["password"])
        for (key in listOf("idle-session-timeout", "idle-session-check-interval", "min-idle-session", "client-metadata")) {
            assertFalse(nodes.last().containsKey(key))
        }
        // Optional parser smoke fixture for local verification with Mihomo -t.
        System.getProperty("group.export.fixture")?.let { java.io.File(it).writeText(checkNotNull(result.document)) }
    }

    @Test fun unsupportedNodesAreCountedAndTheirSecretsAreNeverCopiedIntoPartialYaml() {
        val pinned = AnyTLSBean().endpoint("unsupported").apply {
            certificateSha256 = "fixture-pin"
            password = "fixture-pinned-secret"
        }
        val overridden = HttpBean().endpoint("overridden").apply { customOutboundJson = "{}" }
        val socks4 = SOCKSBean().endpoint("SOCKS 4").apply { protocol = SOCKSBean.PROTOCOL_SOCKS4 }
        val result = GroupYamlExport.build(listOf(SOCKSBean().endpoint("SOCKS 5"), pinned, overridden, socks4))
        assertEquals(3, result.omitted)
        assertFalse(checkNotNull(result.document).contains("fixture-pinned-secret"))
        assertEquals("SOCKS 5", proxies(read(result)).single()["name"])
        assertNull(GroupYamlExport.build(listOf(pinned)).document)
        assertEquals(1, GroupYamlExport.build(listOf(pinned)).omitted)
        assertNull(GroupYamlExport.build(emptyList()).document)
        assertEquals(0, GroupYamlExport.build(emptyList()).omitted)
    }

    @Test fun vlessWithoutPacketEncodingIsOmittedRatherThanChangingUdpBehavior() {
        val vless = VMessBean().endpoint("VLESS").apply {
            alterId = -1
            uuid = "00000000-0000-4000-8000-000000000001"
            packetEncoding = 0
        }
        val result = GroupYamlExport.build(listOf(vless))
        assertEquals(1, result.omitted)
        assertNull(result.document)
    }

    @Test fun fullTemplateIsRetainedAndExportPreservesTheStoredHostsTarget() {
        val http = HttpBean().endpoint("Mapped").apply { security = "tls" }
        assertTrue(GroupHostMapping.rewrite(http, mapOf("node.example.test" to listOf("192.0.2.7")), true))
        val template = """
            mixed-port: 7891
            ipv6: true
            log-level: warning
            allow-lan: true
            dns: {enable: true, nameserver: ['https://dns.example.test/dns-query']}
            rule-providers: {sample: {type: file, behavior: classical, path: './fixture.yaml'}}
            proxy-providers: {source: {type: file, path: './nodes.yaml'}}
            rules: ['RULE-SET,sample,Routed', 'MATCH,Main']
            proxy-groups:
              - {name: Main, type: select, proxies: null}
              - {name: Routed, type: select, proxies: [Main]}
              - {name: Filtered, type: url-test, filter: 'Mapped|香港', exclude-filter: 'expired', proxies: []}
              - {name: Providers, type: select, use: [source]}
              - {name: Explicit, type: select, include-all: true, proxies: [DIRECT]}
              - {name: Direct, type: select, proxies: [DIRECT]}
            additional-option: {label: fixture}
        """.trimIndent()
        val result = GroupYamlExport.build(listOf(http), template)
        val config = read(result)
        val original: Map<*, *> = Yaml().load(template)
        assertEquals(original - "proxy-groups", config - "proxy-groups" - "proxies")
        val groups = (config["proxy-groups"] as List<*>).map { it as Map<*, *> }
        val originalGroups = (original["proxy-groups"] as List<*>).map { it as Map<*, *> }
        assertEquals(originalGroups[0] + ("proxies" to listOf("Mapped")), groups[0])
        assertEquals(originalGroups[1], groups[1])
        assertEquals(originalGroups[2] + ("include-all-proxies" to true), groups[2])
        assertEquals(originalGroups.drop(3), groups.drop(3))
        assertEquals("192.0.2.7", proxies(config).single()["server"])
        assertEquals("192.0.2.7", http.serverAddress)
        assertThrows(IllegalStateException::class.java) { GroupYamlExport.build(listOf(http), "broken: [") }
    }

    @Test fun wholeGroupKeepsOriginalClashYamlWhilePlainLinksUseTemplate() = runBlocking {
        val source = "# preserve comments and scalar spelling\r\n" +
            "mode: rule\r\nproxies: [{name: Existing, type: socks5, server: old.example, port: 1080}]\r\n" +
            "dns: {enable: true, nameserver-policy: {'+.example': ['https://dns.example/query']}}\r\n" +
            "hosts: {node.example: '192.0.2.8'}\r\nproxy-groups: [{name: Main, type: select, proxies: [Existing]}]\r\n"
        assertEquals(source, GroupYamlExport.visibleGroupFromSource(
            source, wholeGroup = true, beans = emptyList(), template = "not: [valid",
            sidebands = mapOf("dns" to Yaml().load<Map<*, *>>(source)["dns"],
                "hosts" to Yaml().load<Map<*, *>>(source)["hosts"]),
        ).document)

        val bean = SOCKSBean().endpoint("Plain link node")
        val generated = GroupYamlExport.visibleGroupFromSource(
            "socks5://node.example.test:1080#Plain%20link%20node", wholeGroup = true,
            beans = listOf(bean), template = "mode: rule\nproxies: []\n", sidebands = emptyMap(),
        )
        assertEquals("rule", read(generated)["mode"])
        assertEquals("Plain link node", proxies(read(generated)).single()["name"])

        val subset = GroupYamlExport.visibleGroupFromSource(
            source, wholeGroup = false, beans = listOf(bean), template = "mode: rule\nproxies: []\n",
            sidebands = emptyMap(),
        )
        assertFalse(checkNotNull(subset.document).contains("Existing"))
    }

    @Test fun visibleYamlGroupsReferenceOnlySuccessfullyExportedNodes() {
        val template = """
            proxy-providers: {external: {type: file, path: './nodes.yaml'}}
            proxies: [{name: Template, type: socks5, server: template.test, port: 1080}]
            proxy-groups:
              - {name: Main, type: select, proxies: null, include-all-proxies: true}
              - {name: Combined, type: select, proxies: [DIRECT, Main], include-all-proxies: true}
              - {name: Filtered, type: url-test, proxies: [], filter: '香港', include-all-proxies: true}
              - {name: Routed, type: select, proxies: [Main, Missing]}
            rules: ['MATCH,Routed']
        """.trimIndent()
        val unsupported = SOCKSBean().endpoint("Unsupported").apply { protocol = SOCKSBean.PROTOCOL_SOCKS4 }
        val result = GroupYamlExport.visibleGroup(listOf(
            SOCKSBean().endpoint("香港"), unsupported, SOCKSBean().endpoint("香港"),
            SOCKSBean().endpoint("Main"),
        ), template, emptyMap())
        assertEquals(1, result.omitted)
        val config = read(result)
        assertFalse(config.containsKey("proxy-providers"))
        val names = proxies(config).map { it["name"] }
        assertEquals(listOf("香港 01", "香港 02", "Main 01"), names)
        val groups = (config["proxy-groups"] as List<*>).map { it as Map<*, *> }.associateBy { it["name"] }
        assertEquals(names, groups["Main"]?.get("proxies"))
        assertFalse(checkNotNull(groups["Main"]).containsKey("include-all-proxies"))
        assertEquals(listOf("DIRECT", "Main") + names, groups["Combined"]?.get("proxies"))
        assertEquals(true, groups["Filtered"]?.get("include-all-proxies"))
        assertEquals(listOf("Main"), groups["Routed"]?.get("proxies"))
        assertEquals(listOf("MATCH,Routed"), config["rules"])
    }

    @Test fun bundledConfigRetainsRuleTargetsAndExposesGeneratedNodes() {
        val template = generateSequence(File(System.getProperty("user.dir"))) { it.parentFile }
            .flatMap { sequenceOf(it, File(it, "app"), File(it, "NekoBox/app")) }
            .map { File(it, "src/main/assets/built-in-templates/config.yaml") }
            .first(File::isFile).readText()
        val result = GroupYamlExport.build(listOf(SOCKSBean().endpoint("香港"), SOCKSBean().endpoint("香港")), template)
        val config = read(result)
        val original: Map<*, *> = Yaml().load(template)
        // Avoid printing the template if a regression changes any of its configurable fields.
        assertTrue("CONFIG fields changed", original - "proxy-groups" - "proxies" == config - "proxy-groups" - "proxies")
        assertEquals(listOf("香港 01", "香港 02"), proxies(config).map { it["name"] })
        val groups = (config["proxy-groups"] as List<*>).map { it as Map<*, *> }.associateBy { it["name"] }
        val entry = checkNotNull(groups["🚀 节点选择"])
        assertEquals(listOf("香港 01", "香港 02"), entry["proxies"])
        assertFalse(entry.containsKey("include-all-proxies"))
        assertNull(entry["filter"])
        assertNull(entry["exclude-filter"])
        assertTrue((groups["📲 Telegram"]?.get("proxies") as List<*>).contains(entry["name"]))
        assertTrue((groups["🐟 漏网之鱼"]?.get("proxies") as List<*>).contains(entry["name"]))
        assertEquals(listOf("DIRECT"), groups["🎯 全球直连"]?.get("proxies"))
        assertEquals(listOf("REJECT", "DIRECT"), groups["🛑 广告拦截"]?.get("proxies"))
        System.getProperty("group.export.bundled.fixture")?.let { File(it).writeText(checkNotNull(result.document)) }
    }

    private fun read(result: GroupYamlExport.Result): Map<*, *> = Yaml().load(checkNotNull(result.document))

    private fun proxies(config: Map<*, *>): List<Map<*, *>> = (config["proxies"] as List<*>).map { it as Map<*, *> }
}
