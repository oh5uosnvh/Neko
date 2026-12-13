package io.nekohasekai.sagernet.group

import com.google.gson.JsonParser
import io.nekohasekai.sagernet.fmt.shadowsocks.ShadowsocksBean
import io.nekohasekai.sagernet.fmt.trojan.TrojanBean
import io.nekohasekai.sagernet.fmt.v2ray.VMessBean
import io.nekohasekai.sagernet.fmt.v2ray.buildSingBoxOutboundStandardV2RayBean
import kotlinx.coroutines.runBlocking
import moe.matsuri.nb4a.proxy.xhttp.XhttpBean
import moe.matsuri.nb4a.proxy.xhttp.buildSingBoxOutboundXhttpBean
import org.junit.Assert.*
import org.junit.Test
import org.yaml.snakeyaml.Yaml

class GroupYamlPrivateProtocolsTest {
    private val id = "9a000001-0000-4000-8000-000000000001"

    @Test fun nativeYamlRoundTripKeepsMarkersTransportAndCredentials() = runBlocking {
        val source = """
            proxies:
              - {name: X365, type: vless, server: a.example.test, port: 443, uuid: '${id}%23X365',
                 packet-encoding: none, tls: true, servername: tls.example.test, network: xhttp,
                 xhttp-opts: {path: '/some%2Fpath', mode: packet-up, host: edge.example.test, extra: {no_sse_header: true}}}
              - {name: Turbo, type: ss, server: b.example.test, port: 1443, cipher: aes-128-gcm,
                 password: 'example%2Bkeep%23viewTurbo'}
              - {name: Fast, type: fastup, server: c.example.test, port: 2443, password: 'example%23fastup', mpw: example-mpw,
                 sni: tls.example.test, skip-cert-verify: true}
              - {name: Blackstone, type: xhttp, server: landing.example.test, port: 8443,
                 gateway: '[2001:db8::1]:9443', uuid: decoy, password: 'key%23keep:310102', auth: '0203',
                 fake-net: {tcp: fixture-session}, padding-len: '12-61', outbound-extra: '{"connect_timeout":"9s"}'}
              - {name: Plain, type: vless, server: d.example.test, port: 443, uuid: '$id', network: xhttp,
                 xhttp-opts: {path: /plain, mode: stream-up}}
            """.trimIndent()
        val imported = checkNotNull(RawUpdater.parseRaw(source))
        assertEquals(5, imported.size)
        val result = GroupYamlExport.build(imported)
        assertEquals(0, result.omitted)
        val yaml = checkNotNull(result.document)
        val proxies = Yaml().load<Map<String, List<Map<String, Any>>>>(yaml).getValue("proxies")
        assertEquals(listOf("vless", "ss", "trojan", "xhttp", "vless"), proxies.map { it["type"] })
        assertNull(proxies[3]["network"])
        assertEquals("xhttp", proxies[0]["network"])
        val reparsed = checkNotNull(RawUpdater.parseRaw(yaml))
        val x365 = reparsed[0] as VMessBean
        assertTrue(x365.isX365)
        assertEquals("$id#x365", x365.uuid)
        assertEquals(0, x365.packetEncoding)
        assertEquals("xhttp", x365.type)
        assertEquals("/some%2Fpath", x365.path)
        assertEquals("packet-up", x365.xhttpMode)
        assertEquals("edge.example.test", x365.host)
        assertEquals("tls.example.test", x365.sni)
        assertEquals(JsonParser.parseString("""{"no_sse_header":true}"""), JsonParser.parseString(x365.xhttpExtra))
        assertEquals("example%2Bkeep#viewTurbo", (reparsed[1] as ShadowsocksBean).password)
        val fastup = reparsed[2] as TrojanBean
        assertEquals("example#fastup", fastup.password)
        assertEquals("example-mpw", fastup.mpw)
        assertEquals("tls.example.test", fastup.sni)
        assertEquals(true, fastup.allowInsecure)
        val blackstone = reparsed[3] as XhttpBean
        assertEquals("2001:db8::1", blackstone.serverAddress)
        assertEquals(9443, blackstone.serverPort)
        assertEquals("landing.example.test", blackstone.landingServer)
        assertEquals(8443, blackstone.landingPort)
        assertEquals("key%23keep:310102", blackstone.password)
        assertEquals("fixture-session", blackstone.sess)
        assertEquals("0203", blackstone.auth)
        assertEquals("decoy", blackstone.uuid)
        assertEquals("12-61", blackstone.paddingLen)
        assertEquals(JsonParser.parseString("""{"connect_timeout":"9s"}"""), JsonParser.parseString(blackstone.outboundExtraJson))
        val plain = reparsed[4] as VMessBean
        assertFalse(plain.isX365)
        assertEquals(id, plain.uuid)
        assertEquals("xhttp", plain.type)
        assertEquals("stream-up", plain.xhttpMode)
        assertEquals("vless", buildSingBoxOutboundStandardV2RayBean(x365, false).type)
        assertEquals("vless_xhttp", buildSingBoxOutboundStandardV2RayBean(plain, false).type)
        assertEquals("xhttp", buildSingBoxOutboundXhttpBean(blackstone).asMap()["type"])
        assertEquals(5, checkNotNull(RawUpdater.parseSubscription(yaml)).size)
        assertEquals(yaml, GroupYamlExport.build(reparsed).document)
    }

    @Test fun explicitAliasesAppendOnlyOneTerminalMarker() = runBlocking {
        val nodes = checkNotNull(RawUpdater.parseRaw("""
            proxies:
              - {name: x, type: x365, server: a.example.test, port: 443, uuid: '$id'}
              - {name: s, type: viewTurbo, server: b.example.test, port: 443, cipher: aes-128-gcm, password: 'fixture#viewTurbo'}
              - {name: f, type: fastup, server: c.example.test, port: 443, password: 'fixture%23part'}
              - {name: plain, type: ss, server: d.example.test, port: 443, cipher: aes-128-gcm, password: 'fixture%23viewTurbo-tail'}
            """.trimIndent()))
        assertEquals("$id#x365", (nodes[0] as VMessBean).uuid)
        assertEquals("fixture#viewTurbo", (nodes[1] as ShadowsocksBean).password)
        assertEquals("fixture%23part#fastup", (nodes[2] as TrojanBean).password)
        assertEquals("fixture%23viewTurbo-tail", (nodes[3] as ShadowsocksBean).password)
    }

    @Test fun localGatewayOnlyNodeDoesNotAcquireLandingEndpoint() = runBlocking {
        val local = XhttpBean().apply {
            initializeDefaultValues()
            name = "gateway-only"
            serverAddress = "a.example.test"
            serverPort = 8443
            auth = "0203"
        }
        val yaml = checkNotNull(GroupYamlExport.build(listOf(local)).document)
        val imported = checkNotNull(RawUpdater.parseRaw(yaml)).single() as XhttpBean
        assertEquals(local.serverAddress, imported.serverAddress)
        assertEquals(local.serverPort, imported.serverPort)
        assertEquals("", imported.landingServer)
        assertEquals(0, imported.landingPort)
    }
}
