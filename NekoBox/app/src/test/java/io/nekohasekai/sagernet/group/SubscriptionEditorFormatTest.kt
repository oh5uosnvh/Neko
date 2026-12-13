package io.nekohasekai.sagernet.group

import com.google.gson.JsonParser
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.fmt.shadowsocks.ShadowsocksBean
import io.nekohasekai.sagernet.fmt.trojan.TrojanBean
import io.nekohasekai.sagernet.fmt.v2ray.VMessBean
import io.nekohasekai.sagernet.group.SubscriptionEditorFormat.Format
import io.nekohasekai.sagernet.ktx.parseConfigNodeLinks
import java.io.File
import java.net.URI
import kotlinx.coroutines.runBlocking
import moe.matsuri.nb4a.proxy.anytls.AnyTLSBean
import moe.matsuri.nb4a.proxy.config.ConfigBean
import moe.matsuri.nb4a.proxy.xhttp.XhttpBean
import okio.ByteString.Companion.encodeUtf8
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.yaml.snakeyaml.Yaml

class SubscriptionEditorFormatTest {
    @get:Rule val temp = TemporaryFolder()
    private val bundledTemplate by lazy {
        listOf(File("src/main/assets"), File("NekoBox/app/src/main/assets"), File("app/src/main/assets"))
            .map { File(it, "built-in-templates/config.yaml") }.first(File::isFile).readText()
    }

    private suspend fun convert(draft: SubscriptionEditorFormat.Draft) =
        SubscriptionEditorFormat.convert(draft) { bundledTemplate }

    private val socks = "socks5://node.example:1080#First\n"
    private val extra = "socks5://other.example:1080#Extra\n"
    private val doh = "https://resolver.example/dns-query"
    private val automaticEchYaml = """
        proxies:
          - {type: socks5, name: First, server: node.example, port: 1080}
          - {name: Fixture, type: vless, server: edge.example, port: 443, tls: true,
             uuid: '9a000002-0000-4000-8000-000000000002', network: xhttp, packet-encoding: xudp,
             xhttp-opts: {path: /fixture, mode: auto}, ech-opts: {enable: true}}
    """.trimIndent()

    @Test fun defaultConversionRoundTripsAutomaticEchUsingNativeExport() = runBlocking {
        val before = RawUpdater.validateEditableConfig(automaticEchYaml)
        val portable = ProxyEntity().putBean(before.first())
        val automatic = ProxyEntity().putBean(before.last())
        val draft = SubscriptionEditorFormat.open(automaticEchYaml)
        val links = convert(draft)
        assertEquals(Format.LINKS, links.format)
        val lines = links.text.lineSequence().filter(String::isNotBlank).toList()
        assertEquals(listOf(portable.exportLink(universal = false),
            automatic.exportLink(universal = false, allowNekoEch = true)), lines)
        assertFalse(lines.any { it.startsWith("sn://") })
        assertTrue(SubscriptionEditorFormat.hasNekoSpecificLink(links.text))
        assertFalse(SubscriptionEditorFormat.hasNekoSpecificLink(lines.first()))
        val after = parseConfigNodeLinks(links.text)
        assertEquals(before.size, after.size)
        assertTrue(before.zip(after).all { (a, b) -> SubscriptionEditorFormat.sameNode(a, b) })
        val ech = after.last() as VMessBean
        assertEquals(true, ech.enableECH)
        assertTrue(ech.echConfig.isNullOrBlank())
        assertEquals(false, (parseConfigNodeLinks(lines.last().replace("neko-ech=auto", "ech=")).single() as VMessBean).enableECH)
        assertEquals(automaticEchYaml, convert(links).text)
        val standaloneYaml = convert(links.copy(yamlContext = null))
        assertEquals(mapOf("enable" to true), proxyRows(standaloneYaml.text).last()["ech-opts"])
        assertEquals(lines, convert(standaloneYaml).text.lineSequence().filter(String::isNotBlank).toList())

        // The editor extension must not leak into external standard exports or recovery.
        assertFalse(automatic.haveStandardLink())
        assertEquals("", automatic.exportLink(universal = false))
        assertEquals("", automatic.toStdLink())
        assertNull(SubscriptionEditorFormat.standardLink(automatic))
    }

    @Test fun automaticEchNoticeRequiresTheExactQueryParameter() {
        val link = "vless://9a000002-0000-4000-8000-000000000002@edge.example:443"
        assertFalse(SubscriptionEditorFormat.hasNekoSpecificLink("$link?type=xhttp#neko-ech=auto"))
        assertFalse(SubscriptionEditorFormat.hasNekoSpecificLink("$link?type=xhttp&host=neko-ech=auto"))
        assertFalse(SubscriptionEditorFormat.hasNekoSpecificLink("$link?type=xhttp&neko-ech=automatic"))
        assertTrue(SubscriptionEditorFormat.hasNekoSpecificLink("$link?type=xhttp&neko-ech=auto#Fixture"))
        assertFalse(SubscriptionEditorFormat.hasNekoSpecificLink("$link#sn://not-a-node"))
        assertTrue(SubscriptionEditorFormat.hasNekoSpecificLink("$link\nsn://anytls?fixture"))
    }

    @Test fun automaticEchDoesNotPermitOtherLossyNodesOrUniversalFallback() = runBlocking {
        val source = automaticEchYaml + "\n" + """
              - {type: anytls, name: Pinned, server: pin.example, port: 443, password: pass,
                 fingerprint: '0000000000000000000000000000000000000000000000000000000000000000'}
        """.trimIndent().prependIndent("  ")
        val draft = SubscriptionEditorFormat.open(source)
        val failure = runCatching { convert(draft) }.exceptionOrNull()
        assertTrue(failure is SubscriptionEditorFormat.UnsupportedConversion)
        assertEquals(1, (failure as SubscriptionEditorFormat.UnsupportedConversion).count)
        assertEquals(source, SubscriptionEditorFormat.prepare(draft).text)
    }

    private val yaml = """
        # keep original formatting when possible
        dns: {enable: true, nameserver-policy: {'node.example,other.example': ['$doh']}}
        hosts: {node.example: '192.0.2.10'}
        proxies:
          - {type: socks5, name: First, server: node.example, port: 1080, vendor-option: Keep}
        rules: ['MATCH,DIRECT']
    """.trimIndent()

    @Test fun base64IsOpenedAndPastedAsPlainLinks() = runBlocking {
        val raw = "# 测试\r\n${socks}"
        val encoded = raw.encodeUtf8()
        for (wrapper in listOf(encoded.base64().chunked(13).joinToString("\r\n"), encoded.base64Url().trimEnd('='))) {
            val opened = SubscriptionEditorFormat.open("\uFEFF$wrapper")
            assertEquals(Format.LINKS, opened.format)
            assertEquals(raw, opened.text)
            assertEquals(opened, SubscriptionEditorFormat.edited(wrapper, Format.YAML, null))
            val out = convert(opened)
            assertEquals(Format.YAML, out.format)
            assertEquals("socks5", proxyRows(out.text).single()["type"])
            assertEquals("First", parseConfigNodeLinks(convert(out).text).single().name)
        }
        assertTrue(runCatching { SubscriptionEditorFormat.open("////") }.isFailure)
    }

    @Test fun largeWrappedBase64KeepsEveryLineAndRejectsAMixedTail() = runBlocking {
        val raw = buildString {
            append("\uFEFF# comment\r\n")
            repeat(30_000) { append("  socks5://node-$it.example:1080#Node-$it\r\n") }
        }
        fun wrap(text: String) = text.encodeUtf8().base64().chunked(76).joinToString("\r\n")
        assertEquals(raw.removePrefix("\uFEFF"), SubscriptionEditorFormat.open(wrap(raw)).text)
        val mixed = wrap(raw + "proxies: []")
        assertEquals(mixed, SubscriptionEditorFormat.edited(mixed, Format.LINKS, null).text)
    }

    @Test fun storedLinksRejectMalformedUtf8WithoutRejectingLiteralReplacementCharacter() {
        val raw = "socks5://example.test:1080#A\uFFFDB"
        val valid = raw.encodeUtf8().base64()
        assertEquals(raw, SubscriptionEditorFormat.storedLinks(valid))
        val malformed = "socks5://example.test:1080#A".encodeToByteArray() + byteArrayOf(0xc3.toByte(), 0x28)
        val invalid = java.util.Base64.getEncoder().encodeToString(malformed)
        assertNull(SubscriptionEditorFormat.storedLinks(invalid))
    }

    @Test fun savesAndReopensEitherRepresentationWhileKeepingDnsAndHosts() = runBlocking {
        val store = SubscriptionConfigFileStore(temp.newFolder("editor"))
        val opened = SubscriptionEditorFormat.open(yaml)
        val links = convert(opened)
        assertEquals(Format.LINKS, links.format)
        assertTrue(links.text.lineSequence().filter(String::isNotBlank).all { "://" in it })
        assertEquals(yaml, convert(links).text)

        val edited = SubscriptionEditorFormat.prepare(links.copy(text = extra + links.text))
        store.save(1, edited.text, SubscriptionConfigFileStore.LOCAL_EDIT_USER_AGENT,
            ownedProfileIds = listOf(7, 6), editorYaml = edited.yamlContext)
        val stored = checkNotNull(store.read(1))
        assertEquals(listOf(7L, 6L), stored.ownedProfileIds)
        assertEquals(edited, SubscriptionEditorFormat.open(stored.content, stored.editorYaml))
        assertEquals(listOf(doh), RawUpdater.extractClashNameserverPolicyDoh(stored.configurationText,
            parseConfigNodeLinks(stored.content)))
        assertEquals(listOf("192.0.2.10"), GroupHosts.fromSubscription(stored.configurationText)["node.example"])
        val convertedBack = convert(edited)
        val rows = proxyRows(convertedBack.text)
        assertEquals(listOf("Extra", "First"), rows.map { it["name"] })
        assertEquals("Keep", rows[1]["vendor-option"])
        assertTrue(convertedBack.text.contains("MATCH,DIRECT"))

        store.save(1, convertedBack.text, SubscriptionConfigFileStore.LOCAL_EDIT_USER_AGENT)
        val yamlSnapshot = checkNotNull(store.read(1))
        assertNull(yamlSnapshot.editorYaml)
        assertEquals(convertedBack, SubscriptionEditorFormat.open(yamlSnapshot.content, yamlSnapshot.editorYaml))
        store.restore(1, stored)
        assertEquals(stored.editorYaml, store.read(1)?.editorYaml)
    }

    @Test fun dnsBaselineSurvivesLinkEditsAndNewOverlaysLandBeforeProxies() = runBlocking {
        val node = "proxies: [{name: first, type: socks5, server: node.example, port: 1080}]\n"
        val dns = "dns: {nameserver-policy: {node.example: 'tcp://192.0.2.53'}}\n"
        val opened = SubscriptionEditorFormat.open(dns + node)
        val baseline = SubscriptionEditorDns.text(opened)
        assertEquals(listOf("tcp://192.0.2.53"), GroupDnsPolicy.parse(baseline).rules["node.example"])
        val links = convert(opened)
        val updated = SubscriptionEditorFormat.prepare(links.copy(text = extra + links.text))
        assertNull(SubscriptionEditorDns.change(baseline, updated))
        assertTrue(requireNotNull(updated.yamlContext).indexOf("dns:") < updated.yamlContext.indexOf("proxies:"))
        assertEquals("", SubscriptionEditorDns.change(baseline, SubscriptionEditorFormat.open(node)))
        val changed = SubscriptionEditorDns.change(baseline, SubscriptionEditorFormat.open(dns.replace(".53", ".54") + node))
        assertEquals(listOf("tcp://192.0.2.54"), GroupDnsPolicy.parse(requireNotNull(changed)).rules["node.example"])

        val changedOnlyIgnored = SubscriptionEditorFormat.open(dns.replace("dns: {", "dns: {proxy-server-nameserver: [system], ") + node)
        assertNull(SubscriptionEditorDns.change(baseline, changedOnlyIgnored))

        val overlay = mapOf("dns" to mapOf("nameserver-policy" to mapOf("node.example" to "https://dns.google/dns-query")))
        val fromMissing = SubscriptionEditorFormat.overlay(SubscriptionEditorFormat.open(node), overlay)
        val fromAfterProxies = SubscriptionEditorFormat.overlay(SubscriptionEditorFormat.open(node + dns), overlay)
        for (draft in listOf(fromMissing, fromAfterProxies)) {
            assertEquals(listOf("https://dns.google/dns-query"), LocalDnsHeader.inspect(draft.text).rules["node.example"])
        }
    }

    @Test fun privateProtocolOptionsAreNeverSilentlyLost() = runBlocking {
        val source = """
            proxies:
              - {name: X365, type: vless, server: a.example, port: 443, uuid: '9a000001-0000-4000-8000-000000000001%23X365',
                 packet-encoding: none, tls: true, servername: tls.example, network: xhttp,
                 xhttp-opts: {path: '/some%2Fpath', mode: packet-up, host: edge.example, extra: {no_sse_header: true}}}
              - {name: Turbo, type: ss, server: b.example, port: 1443, cipher: aes-128-gcm, password: 'key%2Bkeep%23viewTurbo'}
              - {name: Fast, type: fastup, server: c.example, port: 2443, password: 'key%23fastup', mpw: separate,
                 sni: tls.example, skip-cert-verify: true}
              - {name: Blackstone, type: xhttp, server: landing.example, port: 8443, gateway: '[2001:db8::1]:9443',
                 uuid: decoy, password: 'key%23keep:310102', auth: '0203', fake-net: {tcp: example},
                 padding-len: '12-61', outbound-extra: '{"connect_timeout":"9s"}'}
        """.trimIndent()
        val opened = SubscriptionEditorFormat.open(source)
        val before = RawUpdater.validateEditableConfig(source)
        // Explicit conversion must represent every private option without a local envelope or fail atomically.
        val result = runCatching { convert(opened) }
        val after = result.getOrNull()?.let { links ->
            assertFalse(links.text.lineSequence().any { it.startsWith("sn://", ignoreCase = true) })
            parseConfigNodeLinks(links.text).also { nodes ->
                assertEquals(before.size, nodes.size)
                assertTrue(before.zip(nodes).all { (a, b) -> SubscriptionEditorFormat.sameNode(a, b) })
            }
        } ?: run {
            assertTrue(result.exceptionOrNull() is SubscriptionEditorFormat.UnsupportedConversion)
            assertEquals(source, SubscriptionEditorFormat.prepare(opened).text)
            before
        }
        assertTrue((after[0] as VMessBean).isX365)
        assertEquals("key%2Bkeep#viewTurbo", (after[1] as ShadowsocksBean).password)
        assertEquals("separate", (after[2] as TrojanBean).mpw)
        assertEquals("0203", (after[3] as XhttpBean).auth)
    }

    @Test fun flowYamlWithLeadingCommentAndLocalEnvelopeHaveCorrectBoundaries() = runBlocking {
        val flow = "# comment\n---\n{dns: {enable: true}, proxies: [{type: socks5, server: node.example, port: 1080}]}"
        val opened = SubscriptionEditorFormat.open(flow)
        assertEquals(Format.YAML, opened.format)
        assertEquals(flow, convert(convert(opened)).text)
        val oppa = SubscriptionEditorFormat.edited("oppa://key@node.example:443?pre-connect=3#Oppa\n", Format.LINKS, null)
        val yamlDraft = convert(oppa)
        assertEquals("nekopro", proxyRows(yamlDraft.text).single()["type"])
        val node = RawUpdater.validateEditableConfig(yamlDraft.text).single() as ConfigBean
        assertEquals(3, JsonParser.parseString(node.config).asJsonObject["pre_connect"].asInt)
        assertTrue(runCatching { RawUpdater.parseSubscription(yamlDraft.text) }.isFailure)
        assertEquals(node, parseConfigNodeLinks(oppa.text).single())
        val failure = runCatching { convert(yamlDraft) }.exceptionOrNull()
        assertTrue(failure is SubscriptionEditorFormat.UnsupportedConversion)
        assertEquals(1, (failure as SubscriptionEditorFormat.UnsupportedConversion).count)
    }

    @Test fun rejectsPartialInputsRatherThanDeletingNodes() = runBlocking {
        val incomplete = "$yaml\n".replace("rules:", "  - {type: direct, name: unsupported}\nrules:")
        val mixed = SubscriptionEditorFormat.edited(socks + "not a node\n", Format.LINKS, null)
        assertTrue(runCatching { convert(mixed) }.isFailure)
        val badYaml = SubscriptionEditorFormat.open(incomplete)
        val failure = runCatching { convert(badYaml) }.exceptionOrNull()
        assertTrue(failure is SubscriptionEditorFormat.UnsupportedConversion)
        assertEquals(1, (failure as SubscriptionEditorFormat.UnsupportedConversion).count)
        val onlyUnsupported = SubscriptionEditorFormat.open("proxies: [{type: direct, name: NotANode}]")
        assertEquals(1, (runCatching { convert(onlyUnsupported) }.exceptionOrNull()
            as SubscriptionEditorFormat.UnsupportedConversion).count)
        assertTrue(runCatching { SubscriptionEditorFormat.prepare(badYaml) }.isFailure)
        val rawJson = SubscriptionEditorFormat.edited("""{"outbounds":[]}""", Format.YAML, null)
        assertTrue(runCatching { SubscriptionEditorFormat.prepare(rawJson) }.isFailure)
    }

    @Test fun standardAnyTlsVMessAndVlessSurviveBothDirections() = runBlocking {
        val source = """
            proxies:
              - name: 'AnyTLS 中文 #1'
                type: anytls
                server: anytls.example
                port: 443
                password: 'p:a@ss+#%'
                sni: anytls-tls.example
                alpn: [h2, http/1.1]
                skip-cert-verify: true
              - name: 'VMess 中文 #2'
                type: vmess
                server: vmess.example
                port: 443
                uuid: '9a000001-0000-4000-8000-000000000001'
                alterId: 0
                cipher: auto
                tls: true
                servername: vmess-tls.example
                client-fingerprint: chrome
                alpn: [h2, http/1.1]
                network: ws
                ws-opts: {path: '/ws%2Fpath', headers: {Host: ws.example}}
              - name: 'VLESS 中文 #3'
                type: vless
                server: vless.example
                port: 443
                uuid: '9a000002-0000-4000-8000-000000000002'
                flow: xtls-rprx-vision
                tls: true
                servername: vless-tls.example
                packet-encoding: xudp
                client-fingerprint: firefox
                reality-opts: {public-key: 'AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA', short-id: '01ab'}
        """.trimIndent()
        val before = RawUpdater.validateEditableConfig(source)
        val links = SubscriptionEditorFormat.convert(SubscriptionEditorFormat.open(source)) {
            error("YAML to links does not use a template")
        }
        val lines = links.text.lineSequence().filter(String::isNotBlank).toList()
        assertEquals(listOf("anytls", "vmess", "vless"), lines.map { it.substringBefore("://") })
        assertEquals(before.map { ProxyEntity().putBean(it).exportLink(universal = false) }, lines)
        val fromLinks = parseConfigNodeLinks(links.text)
        assertEquals(before.map { it.name }, fromLinks.map { it.name })
        assertTrue(before.zip(fromLinks).all { (a, b) -> SubscriptionEditorFormat.sameNode(a, b) })
        assertEquals("p:a@ss+#%", (fromLinks[0] as AnyTLSBean).password)
        assertEquals("/ws%2Fpath", (fromLinks[1] as VMessBean).path)
        assertEquals("01ab", (fromLinks[2] as VMessBean).realityShortId)
        assertEquals(source, SubscriptionEditorFormat.convert(links) { error("Reuse the original YAML") }.text)

        val standaloneYaml = convert(links.copy(yamlContext = null))
        assertEquals(listOf("anytls", "vmess", "vless"), proxyRows(standaloneYaml.text).map { it["type"] })
        val roundTrip = parseConfigNodeLinks(convert(standaloneYaml).text)
        assertEquals(fromLinks.size, roundTrip.size)
        assertTrue(fromLinks.zip(roundTrip).all { (a, b) -> SubscriptionEditorFormat.sameNode(a, b) })
    }

    @Test fun fullTemplateAndDnsHostsSidecarKeepTheirSettings() = runBlocking {
        val nameWithCollision = "socks5://one.example:1080#DIRECT\nsocks5://two.example:1080#DIRECT\n"
        val links = SubscriptionEditorFormat.open(nameWithCollision)
        val template = root(bundledTemplate)
        val full = convert(links)
        val rendered = root(full.text)
        assertEquals(template.keys, rendered.keys)
        for (key in template.keys - setOf("proxies", "proxy-groups")) assertEquals(template[key], rendered[key])
        assertTrue((rendered["rules"] as List<*>).size > 100)
        assertTrue((rendered["rule-providers"] as Map<*, *>).isNotEmpty())
        val expectedGroups = (template["proxy-groups"] as List<*>).map { it as Map<*, *> }
        val renderedGroups = (rendered["proxy-groups"] as List<*>).map { it as Map<*, *> }
        assertEquals(expectedGroups.first()["name"], renderedGroups.first()["name"])
        assertEquals(true, renderedGroups.first()["include-all-proxies"])
        assertEquals(expectedGroups.drop(1), renderedGroups.drop(1))
        assertEquals(listOf("DIRECT", "DIRECT"), proxyRows(full.text).map { it["name"] })
        assertEquals("mixed-port", rendered.keys.first())

        val fragment = "dns: {nameserver: ['$doh']}\nhosts: {node.example: '192.0.2.10'}\n"
        val recovered = SubscriptionEditorFormat.open(socks, fragment)
        val fromRecovery = convert(recovered)
        val restored = root(fromRecovery.text)
        assertEquals(root(fragment)["dns"], restored["dns"])
        assertEquals(root(fragment)["hosts"], restored["hosts"])
        assertEquals(rendered["rules"], restored["rules"])
        assertEquals(rendered["rule-providers"], restored["rule-providers"])
        assertEquals(fromRecovery.text, convert(convert(fromRecovery)).text)
        assertTrue(runCatching {
            SubscriptionEditorFormat.convert(links) { "proxies: [{type: socks5, name: foreign}]" }
        }.isFailure)
    }

    @Test fun fortyOneAnyTlsUrisIgnoreRetiredSessionOptionsButKeepTlsAndCredentials() = runBlocking {
        val retired = setOf("idle-session-timeout", "idle-session-check-interval", "min-idle-session", "client-metadata")
        val yaml = "proxies:\n" + (1..41).joinToString("\n") { i ->
            "  - {type: anytls, name: Node$i, server: node$i.example, port: 8443, password: 'p:a@ss+#%$i', " +
                "sni: tls$i.example, alpn: [h2, http/1.1], client-fingerprint: firefox, skip-cert-verify: true, " +
                "idle-session-timeout: 30s, idle-session-check-interval: 20s, min-idle-session: 2, client-metadata: legacy}"
        }
        val draft = SubscriptionEditorFormat.open(yaml)
        val links = convert(draft)
        assertEquals(Format.LINKS, links.format)
        val lines = links.text.lines().filter(String::isNotBlank)
        assertEquals(41, lines.size)
        lines.forEachIndexed { index, line ->
            val uri = URI(line)
            assertEquals("anytls", uri.scheme)
            assertEquals("node${index + 1}.example", uri.host)
            assertEquals(8443, uri.port)
            assertEquals("p:a@ss+#%${index + 1}", uri.userInfo)
            val keys = uri.query.split('&').map { it.substringBefore('=') }
            assertTrue("Node${index + 1} contains a retired option", keys.none { it in retired })
        }
        // Reparse the links without their original YAML: nothing may supply missing TLS fields.
        val parsed = parseConfigNodeLinks(links.text)
        assertEquals(41, parsed.size)
        parsed.forEachIndexed { index, node ->
            val bean = node as AnyTLSBean
            assertEquals("Node${index + 1}", bean.name)
            assertEquals("p:a@ss+#%${index + 1}", bean.password)
            assertEquals("tls${index + 1}.example", bean.sni)
            assertEquals("h2,http/1.1", bean.alpn)
            assertEquals("firefox", bean.utlsFingerprint)
            assertEquals(true, bean.allowInsecure)
        }
        val standalone = proxyRows(convert(links.copy(yamlContext = null)).text)
        assertEquals(41, standalone.size)
        assertTrue(standalone.all { row -> row.keys.none { it in retired } })
    }

    private fun root(text: String): Map<String, Any?> = Yaml().load(text)

    @Suppress("UNCHECKED_CAST")
    private fun proxyRows(text: String): List<Map<String, Any>> = root(text).getValue("proxies") as List<Map<String, Any>>
}
