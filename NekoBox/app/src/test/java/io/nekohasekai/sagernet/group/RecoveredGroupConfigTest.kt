package io.nekohasekai.sagernet.group

import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.fmt.AbstractBean
import io.nekohasekai.sagernet.fmt.KryoConverters
import io.nekohasekai.sagernet.ktx.parseConfigNodeLinks
import kotlinx.coroutines.runBlocking
import moe.matsuri.nb4a.proxy.anytls.AnyTLSBean
import moe.matsuri.nb4a.proxy.config.ConfigBean
import org.junit.Assert.*
import org.junit.Test

class RecoveredGroupConfigTest {
    @Test fun recoversAll92ShadowsocksAndPinnedAnyTlsNodesWithTheirCustomConfig() = runBlocking {
        val rows = anyTlsGroup()
        verifyLosslessYaml(rows)
    }

    @Test fun recoversAll62Hy2AndVlessNodesWithRowOverrides() = runBlocking {
        verifyLosslessYaml(vlessGroup())
    }

    @Test fun nativeGraphWithRowOnlyMetadataFallsBackToAnExactLocalEnvelope() = runBlocking {
        val source = """{
            "outbounds": [
                {"type":"socks","tag":"proxy","server":"fixture.example","server_port":1080,"detour":"hop"},
                {"type":"direct","tag":"hop"}
            ]
        }""".trimIndent()
        val bean = ConfigBean().apply {
            type = 0
            config = source
            initializeDefaultValues()
        }
        val row = row(1, bean)
        assertEquals(source, requireNotNull(RecoveredGroupConfig.from(listOf(row), preserveNativeGraph = true)).content)

        // A raw document cannot carry row-only metadata; the fallback must preserve the whole bean.
        bean.customConfigJson = """{"log":{"level":"debug"}}"""
        val recovered = requireNotNull(RecoveredGroupConfig.from(listOf(row), preserveNativeGraph = true))
        assertEquals(listOf(row.id), recovered.profileIds)
        assertEquals(SubscriptionEditorFormat.Format.YAML, SubscriptionEditorFormat.open(recovered.content).format)
        val parsed = RawUpdater.validateEditableConfig(recovered.content).single() as ConfigBean
        assertEquals(source, parsed.config)
        assertArrayEquals(KryoConverters.serialize(bean), KryoConverters.serialize(parsed))
    }

    private suspend fun verifyLosslessYaml(rows: List<ProxyEntity>) {
        val recovered = requireNotNull(RecoveredGroupConfig.from(rows.reversed()))
        assertEquals(rows.map { it.id }, recovered.profileIds)
        val draft = SubscriptionEditorFormat.open(recovered.content)
        assertEquals(SubscriptionEditorFormat.Format.YAML, draft.format)
        assertNull(draft.yamlContext)
        val parsed = RawUpdater.validateEditableConfig(SubscriptionEditorFormat.prepare(draft).text)
        assertEquals(rows.size, parsed.size)
        rows.zip(parsed).forEach { (row, node) ->
            assertEquals(row.requireBean().javaClass, node.javaClass)
            assertTrue("persisted node ${row.id} changed", KryoConverters.serialize(row.requireBean())
                .contentEquals(KryoConverters.serialize(node)))
        }
    }

    private fun row(index: Int, node: AbstractBean) = ProxyEntity(id = index.toLong(), userOrder = index.toLong()).putBean(node)

    private suspend fun anyTlsGroup(): List<ProxyEntity> = buildList {
        add(row(1, parseConfigNodeLinks("ss://YWVzLTEyOC1nY206Zml4dHVyZQ@ss.example:8443#SS").single()))
        repeat(91) { index ->
            add(row(index + 2, AnyTLSBean().apply {
                serverAddress = "anytls-$index.example"
                serverPort = 443
                name = "AnyTLS $index"
                password = "fixture"
                sni = "tls.example"
                certificateSha256 = "a".repeat(64)
                customConfigJson = """{"route":{"final":"direct"}}"""
                initializeDefaultValues()
            }))
        }
    }

    private suspend fun vlessGroup(): List<ProxyEntity> = buildList {
        repeat(21) { index ->
            add(row(index + 1, parseConfigNodeLinks("hy2://fixture@hy2-$index.example:443#HY2-$index").single()))
        }
        repeat(41) { index ->
            val link = "vless://9a000002-0000-4000-8000-000000000002@vless-$index.example:443" +
                "?type=xhttp&security=tls&path=%2Fsynthetic&mode=auto&encryption=none&neko-ech=auto#VLESS-$index"
            add(row(index + 22, parseConfigNodeLinks(link).single().apply {
                customOutboundJson = """{"udp_fragment":true}"""
            }))
        }
    }
}
