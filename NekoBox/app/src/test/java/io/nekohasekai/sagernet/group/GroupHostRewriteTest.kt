package io.nekohasekai.sagernet.group

import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.database.SubscriptionBean
import com.esotericsoftware.kryo.io.ByteBufferInput
import com.esotericsoftware.kryo.io.ByteBufferOutput
import io.nekohasekai.sagernet.fmt.trojan.TrojanBean
import org.junit.Assert.*
import org.junit.Test

class GroupHostRewriteTest {
    @Test
    fun legacyAdoptedResolversAreNotRestoredButManualDnsIs() {
        val bytes = ByteBufferOutput(256)
        bytes.writeInt(2); bytes.writeInt(0); bytes.writeString("fixture")
        bytes.writeBoolean(false); bytes.writeBoolean(false); bytes.writeBoolean(false); bytes.writeString("")
        bytes.writeBoolean(false); bytes.writeInt(1440); bytes.writeInt(1); bytes.writeString("")
        bytes.writeString("https://dns.google/dns-query"); bytes.writeBoolean(true)
        bytes.writeString("https://cloudflare-dns.com/dns-query")
        val bean = SubscriptionBean().apply {
            deserializeFromBuffer(ByteBufferInput(bytes.toBytes()))
        }
        assertEquals("https://dns.google/dns-query", bean.effectiveNodeDns())
        bean.nodeDns = ""
        assertTrue(bean.adoptedNodeDns.isNullOrEmpty())
        assertNull(bean.effectiveNodeDns())
        bean.adoptedNodeDns = "https://scoped.example/dns-query"
        val newBytes = ByteBufferOutput(256).also(bean::serializeToBuffer)
        val restored = SubscriptionBean().apply {
            deserializeFromBuffer(ByteBufferInput(newBytes.toBytes()))
        }
        assertEquals(bean.adoptedNodeDns, restored.effectiveNodeDns())
    }

    @Test fun hostsDetectKeepsOverridesAndUnrelatedEntries() {
        val current = mapOf("kept.example" to listOf("192.0.2.1"), "local.example" to listOf("192.0.2.3"))
        val candidates = mapOf("kept.example" to listOf("192.0.2.2"), "new.example" to listOf("192.0.2.4"))
        assertEquals(current + ("new.example" to listOf("192.0.2.4")),
            GroupDnsManagement.mergeDetectedHosts(current, candidates, candidates.keys))
        assertEquals(current - "kept.example", GroupDnsManagement.mergeDetectedHosts(current, candidates, emptySet()))
    }
    @Test fun exportPreservesTheStoredTargetWithoutChangingRuntimeIdentity() {
        val bean = TrojanBean().apply {
            initializeDefaultValues()
            serverAddress = "node.example"
        }
        val hosts = GroupHosts.parseHosts("node.example:alias.example\nalias.example: ['2001:db8::1', 192.0.2.5]")
        assertTrue(GroupHostMapping.rewrite(bean, hosts, true))
        val mapped = bean.clone()
        assertEquals("192.0.2.5", mapped.serverAddress)
        assertEquals("", mapped.sni)
        assertEquals("node.example", GroupHostMapping.forBuild(mapped).serverAddress)
        assertEquals("192.0.2.5", GroupHostMapping.dialAddress("node.example", hosts))
        assertEquals("node.example", GroupHostMapping.originalAddress(mapped))
        val exported = GroupHostMapping.forPublicExport(mapped, "192.0.2.77") as TrojanBean
        assertEquals("192.0.2.5", exported.serverAddress)
        assertEquals("node.example", exported.sni)
        assertNull(exported.mappedOriginalAddress)
        assertEquals("node.example", mapped.mappedOriginalAddress)
        assertEquals("192.0.2.5", mapped.serverAddress)

        mapped.sni = "manual.example"
        assertTrue(GroupHostMapping.rewrite(mapped, hosts, false))
        assertEquals("node.example", mapped.serverAddress)
        assertEquals("manual.example", mapped.sni)
        assertNull(mapped.mappedOriginalAddress)
        assertEquals("node.example", GroupHostMapping.forPublicExport(mapped).serverAddress)
    }

    @Test fun storedEffectiveAddressTracksRewriteChainsAndMappingOff() {
        val bean = TrojanBean().apply { initializeDefaultValues(); serverAddress = "a.example" }
        val first = GroupHosts.parseHosts("a.example: b.example\nb.example: 192.0.2.10")
        assertTrue(GroupHostMapping.rewrite(bean, first, true))
        assertEquals("192.0.2.10", GroupHostMapping.effectiveServerAddress(bean))

        // Rewriting from the new effective mapping restores the logical source before reapplying.
        val second = GroupHosts.parseHosts("a.example: c.example\nc.example: 192.0.2.20")
        assertTrue(GroupHostMapping.rewrite(bean, second, true))
        assertEquals("192.0.2.20", GroupHostMapping.effectiveServerAddress(bean))
        assertEquals("a.example", GroupHostMapping.originalAddress(bean))

        assertTrue(GroupHostMapping.rewrite(bean, second, false))
        assertEquals("a.example", GroupHostMapping.effectiveServerAddress(bean))
        assertNull(bean.mappedOriginalAddress)
    }

    @Test fun manualServerEditIsNotRevertedWhenMappingTurnsOff() {
        val bean = TrojanBean().apply { initializeDefaultValues(); serverAddress = "a.example" }
        assertTrue(GroupHostMapping.rewrite(bean, mapOf("a.example" to listOf("192.0.2.10")), true))
        bean.serverAddress = "manual.example"
        assertTrue(GroupHostMapping.rewrite(bean, emptyMap(), false))
        assertEquals("manual.example", GroupHostMapping.effectiveServerAddress(bean))
        assertNull(bean.mappedOriginalAddress)
    }

    @Test fun subscriptionAndImportShareOnlyTheProvenPolicyAndKeepOptOuts() {
        val nodes = moe.matsuri.nb4a.proxy.config.ConfigBean().apply {
            type = 1
            config = """{"type":"wireguard","peers":[{"address":"edge.example"},{"address":"edge.example"}]}"""
            serverAddress = "127.0.0.1" // never use the bean placeholder as the entry
        }
        val entries = GroupHostMapping.entryAddresses(nodes)
        assertEquals(listOf("edge.example"), entries)
        val privateDns = "https://resolver.example/dns-query"
        val yaml = """
            proxies: [{type: socks5, server: edge.example, port: 1080}]
            hosts: {edge.example: 192.0.2.7, other.example: 192.0.2.8}
            dns:
              enable: true
              nameserver: [https://dns.google/dns-query]
              nameserver-policy:
                edge.example: [$privateDns, $privateDns]
                'geosite:cn': https://other.example/dns-query
        """.trimIndent()
        val chain = ClashDnsCandidates.parse(yaml, entries).auto
        assertEquals(listOf(privateDns), chain)
        assertEquals(mapOf("edge.example" to listOf("192.0.2.7")), GroupHosts.fromImportedFile(yaml, entries))
        val unknownFirst = yaml.replace("edge.example: [$privateDns, $privateDns]", "'rule-set:unknown': $privateDns")
        assertTrue(ClashDnsCandidates.parse(unknownFirst, entries).auto.isEmpty())
        val sub = SubscriptionBean().apply { initializeDefaultValues() }
        val group = ProxyGroup(type = io.nekohasekai.sagernet.GroupType.SUBSCRIPTION, subscription = sub)
        assertFalse(group.requiresNodeDnsAdoption()) // nodes-only subscriptions still dial normally
        sub.adoptedNodeDns = chain.joinToString("\n")
        assertTrue(group.requiresNodeDnsAdoption())
        assertEquals(chain, group.effectiveNodeDnsList())
        sub.autoAdoptNodeDns = false
        sub.initializeDefaultValues()
        assertTrue(group.effectiveNodeDnsList().isEmpty())
        val local = ProxyGroup()
        assertEquals(chain, local.effectiveNodeDnsList { chain })
        local.dohEnabled = false
        assertTrue(local.effectiveNodeDnsList { error("opt out") }.isEmpty())
        local.dohEnabled = true
        local.dohOverride = ""
        assertTrue(local.effectiveNodeDnsList { error("explicit empty") }.isEmpty())
        local.outboundDns = "tls://stale.example"
        assertNull(local.manualNodeDns())
        assertTrue(local.effectiveNodeDnsList { error("explicit empty") }.isEmpty())
        local.saveManualNodeDns("tls://manual.example")
        assertNull(local.dohOverride)
        assertEquals(listOf(local.outboundDns), local.effectiveNodeDnsList { error("manual") })
    }

    @Test fun managedDohSwitchDoesNotDisableIndependentManualDns() {
        val group = ProxyGroup(dohOverride = "https://managed.example/dns-query")
        assertEquals(listOf("https://managed.example/dns-query"), group.effectiveNodeDnsList())
        group.dohEnabled = false
        assertTrue(group.effectiveNodeDnsList().isEmpty())
        group.saveManualNodeDns("https://manual.example/dns-query")
        assertEquals(listOf("https://manual.example/dns-query"), group.effectiveNodeDnsList())
    }
}
