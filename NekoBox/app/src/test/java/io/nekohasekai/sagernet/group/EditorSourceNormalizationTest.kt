package io.nekohasekai.sagernet.group

import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.fmt.KryoConverters
import io.nekohasekai.sagernet.fmt.toUniversalLink
import io.nekohasekai.sagernet.group.SubscriptionEditorFormat.Format
import io.nekohasekai.sagernet.ktx.parseConfigNodeLinks
import kotlinx.coroutines.runBlocking
import moe.matsuri.nb4a.proxy.anytls.AnyTLSBean
import okio.ByteString.Companion.encodeUtf8
import org.junit.Assert.*
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import org.junit.Test

class EditorSourceNormalizationTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun expandsLegacyRecordsInPlaceIncludingWrappedSources() = runBlocking {
        val raw = "anytls://token@fixture.example:8443?provider-key=keep#Test"
        val bean = parseConfigNodeLinks(raw).single()
        val legacy = bean.toUniversalLink()
        val prefix = "\r\n# literal sn://not-a-record\r\n$raw\r\n"
        val source = "$prefix  $legacy\r\n"
        val expected = "$prefix  ${ProxyEntity().putBean(bean).toStdLink(compact = true)}\r\n"
        for (input in listOf(source, source.encodeUtf8().base64())) {
            val opened = SubscriptionEditorFormat.open(input)
            assertEquals(Format.LINKS, opened.format)
            assertEquals(expected, opened.text)
            val saved = SubscriptionEditorFormat.prepare(SubscriptionEditorFormat.edited(input, Format.LINKS, null))
            assertEquals(opened, saved)
            assertEquals(opened, SubscriptionEditorFormat.open(saved.text))
        }
        assertTrue(runCatching { SubscriptionEditorFormat.open(source + "broken row") }.isFailure)
    }

    @Test fun cachedLinksKeepLiteralFragmentsAndValidateLegacyRows() = runBlocking {
        val portable = "socks5://proxy.example:1080#SN://literal"
        val cached = requireNotNull(SubscriptionEditorFormat.storedLinks(portable.encodeUtf8().base64()))
        val draft = SubscriptionEditorFormat.openLinks(cached, null)
        assertSame(cached, draft.text)
        for (scheme in listOf("sn", "sN", "Sn", "SN")) {
            val broken = "$portable\n$scheme://missing-type?not-a-payload"
            assertTrue(runCatching { SubscriptionEditorFormat.openLinks(broken, null) }.isFailure)
        }
    }

    @Test fun incompatibleRecordChangesTheWholeFormatWithoutLosingSiblingsOrMetadata() = runBlocking {
        val raw = "anytls://token@fixture.example:8443#First"
        val pinned = (parseConfigNodeLinks(raw).single() as AnyTLSBean).apply {
            name = "Pinned"
            certificateSha256 = "ab".repeat(32)
            customConfigJson = """{"log":{"level":"warn"}}"""
        }
        val draft = SubscriptionEditorFormat.open("$raw\n${pinned.toUniversalLink()}\n")
        assertEquals(Format.YAML, draft.format)
        val saved = SubscriptionEditorFormat.prepare(draft)
        assertEquals(saved, SubscriptionEditorFormat.open(saved.text))
        val nodes = RawUpdater.validateEditableConfig(saved.text)
        assertEquals(listOf("First", "Pinned"), nodes.map { it.name })
        assertArrayEquals(KryoConverters.serialize(pinned), KryoConverters.serialize(nodes.last()))
        assertTrue(runCatching { SubscriptionEditorFormat.convert(saved) { error("no template needed") } }
            .exceptionOrNull() is SubscriptionEditorFormat.UnsupportedConversion)
    }

    @Test fun privateMarkersAndTransportFieldsSurviveYamlSaveAndReopen() = runBlocking {
        val source = """
            proxies:
              - {name: First, type: ss, server: entry.example, port: 8443, cipher: aes-128-gcm,
                 password: 'k%2B%23viewTurbo', plugin: obfs, plugin-opts: {mode: tls, host: tls.example}}
              - {name: Second, type: vless, server: entry.example, port: 443, tls: true, uuid: 'test%23X365',
                 network: xhttp, xhttp-opts: {mode: packet-up, path: '/a%2Fb', host: edge.example},
                 reality-opts: {public-key: Abc, short-id: '01ab'}, client-fingerprint: chrome}
              - {name: Third, type: trojan, server: entry.example, port: 443, password: 'k%23fastup',
                 mpw: separate, sni: tls.example, network: grpc, grpc-opts: {grpc-service-name: 'edge/test'}}
            proxy-groups: [{name: Select, type: select, proxies: [Third, Second, First]}]
            rules: ['MATCH,Select']
        """.trimIndent()
        val initial = SubscriptionEditorFormat.open(source)
        val links = SubscriptionEditorFormat.convert(initial) { error("unexpected template") }
        val saved = SubscriptionEditorFormat.prepare(links)
        assertEquals(listOf("ss", "vless", "trojan"), saved.text.lines().filter(String::isNotBlank).map { it.substringBefore("://") })
        val nodes = RawUpdater.validateEditableConfig(source)
        val parsed = parseConfigNodeLinks(saved.text)
        assertEquals(nodes.size, parsed.size)
        assertTrue(nodes.indices.all { SubscriptionEditorFormat.sameNode(nodes[it], parsed[it]) })
        val store = SubscriptionConfigFileStore(temp.newFolder("snapshot"))
        store.save(1, saved.text, SubscriptionConfigFileStore.LOCAL_EDIT_USER_AGENT, editorYaml = saved.yamlContext)
        val stored = requireNotNull(store.read(1))
        val reopened = SubscriptionEditorFormat.open(stored.content, stored.editorYaml)
        assertEquals(source, SubscriptionEditorFormat.convert(reopened) { error("lost original") }.text)
    }
}
