package io.nekohasekai.sagernet.group

import io.nekohasekai.sagernet.fmt.KryoConverters
import io.nekohasekai.sagernet.fmt.v2ray.VMessBean
import io.nekohasekai.sagernet.fmt.v2ray.buildSingBoxOutboundStandardV2RayBean
import kotlinx.coroutines.runBlocking
import moe.matsuri.nb4a.SingBoxOptions.Outbound_VMessOptions
import moe.matsuri.nb4a.SingBoxOptions.V2RayTransportOptions_WebsocketOptions
import org.junit.Assert.assertEquals
import org.junit.Test

class ClashVmessWebSocketImportTest {
    @Test
    fun flowMappingPrefersExactModernPathAndNestedHost() = runBlocking<Unit> {
        val yaml = """
            {proxies: [{ws-opts: {path: '/new%2Fws?token=fixture', Path: /alias, headers: {hOsT: modern.example}},
              ws-path: /legacy, ws-headers: {Host: legacy.example}, name: flow, network: ws, port: 443,
              server: entry.example, uuid: '12345678-1234-1234-1234-123456789abc', type: vmess}]}
        """.trimIndent()

        assertWebSocket(parse(yaml), "/new%2Fws?token=fixture", "modern.example")
    }

    @Test
    fun blockMappingAcceptsMixedCasePathAndIgnoresInactiveTransports() = runBlocking<Unit> {
        val yaml = """
            proxies:
              - ws-opts:
                  Path: /mixed-case
                  headers: {HOST: modern.example}
                h2-opts: {path: /h2, host: [h2.example]}
                network: WS
                xhttp-opts: {path: /xhttp, host: xhttp.example}
                http-opts: {path: [/http], headers: {Host: [http.example]}}
                ws-headers: {host: legacy.example}
                grpc-opts: {grpc-service-name: wrong}
                ws-path: /legacy
                server: entry.example
                port: 443
                uuid: '12345678-1234-1234-1234-123456789abc'
                type: vmess
                name: block
        """.trimIndent()

        val bean = RawUpdater.parseRaw(yaml).orEmpty().single() as VMessBean
        assertWebSocket(bean, "/mixed-case", "modern.example")
    }

    @Test
    fun legacyPathAndHostSurvivePersistenceAndOutboundGeneration() = runBlocking<Unit> {
        val yaml = """
            proxies:
              - ws-headers: {HOST: legacy.example}
                ws-opts: {headers: {X-Other: ignored}}
                type: vmess
                server: entry.example
                ws-path: /legacy%2Fws
                uuid: '12345678-1234-1234-1234-123456789abc'
                port: 443
                network: ws
        """.trimIndent()

        val bean = parse(yaml)
        assertWebSocket(bean, "/legacy%2Fws", "legacy.example")
        val restored = checkNotNull(KryoConverters.vmessDeserialize(KryoConverters.serialize(bean)))
        assertWebSocket(restored, "/legacy%2Fws", "legacy.example")

        val outbound = buildSingBoxOutboundStandardV2RayBean(restored, globalAllowInsecure = false) as Outbound_VMessOptions
        val transport = outbound.transport as V2RayTransportOptions_WebsocketOptions
        assertEquals("ws", transport.type)
        assertEquals("/legacy%2Fws", transport.path)
        assertEquals(mapOf("Host" to "legacy.example"), transport.headers)
    }

    @Test
    fun explicitEmptyModernPathWinsAndUpgradeSurvivesLateNetworkField() = runBlocking<Unit> {
        val yaml = """
            proxies:
              - ws-opts: {path: '', Path: /alias, v2ray-http-upgrade: true}
                ws-path: /legacy
                ws-headers: {host: legacy.example}
                name: upgrade
                type: vmess
                uuid: '12345678-1234-1234-1234-123456789abc'
                server: entry.example
                port: 443
                network: ws
        """.trimIndent()

        val bean = parse(yaml)
        assertEquals("httpupgrade", bean.type)
        assertEquals("", bean.path)
        assertEquals("legacy.example", bean.host)
    }

    private suspend fun parse(yaml: String) = RawUpdater.parseSubscription(yaml).orEmpty().single() as VMessBean

    private fun assertWebSocket(bean: VMessBean, path: String, host: String) {
        assertEquals("ws", bean.type)
        assertEquals(path, bean.path)
        assertEquals(host, bean.host)
    }
}
