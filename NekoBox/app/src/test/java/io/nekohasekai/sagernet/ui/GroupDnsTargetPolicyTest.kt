package io.nekohasekai.sagernet.ui

import io.nekohasekai.sagernet.GroupType
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.group.ClashDnsCandidates
import io.nekohasekai.sagernet.group.GroupDnsPolicy
import io.nekohasekai.sagernet.group.StoredSubscriptionConfig
import org.junit.Assert.*
import org.junit.Test

class GroupDnsTargetPolicyTest {
    private val links = "socks5://node.example:1080#Fixture\n"
    private val proxies = "proxies: [{type: socks5, name: Fixture, server: node.example, port: 1080}]\n"
    private val policy = "dns: {nameserver-policy: {node.example: tcp://192.0.2.53}}\n"

    @Test fun onlyManualOverridesMakeLinkOnlyGroupsDiscoverable() {
        val group = ProxyGroup(id = 1, type = GroupType.SUBSCRIPTION,
            dohOverride = "https://private.example/dns-query", hostsOverride = "node.example: 192.0.2.1",
            importedDnsYaml = policy, importedHostsYaml = "node.example: 192.0.2.2")
        for (snapshot in listOf(null, StoredSubscriptionConfig(1, links, "", 1),
            StoredSubscriptionConfig(1, links, "", 1, editorYaml = policy),
            StoredSubscriptionConfig(1, policy, "", 1),
        )) {
            val source = LocalGroupDnsSource.fromSnapshot(snapshot)
            assertNull(source)
            assertTrue(GroupDnsTargetPolicy.canPick(group, source) { emptyList() })
            assertFalse(GroupDnsTargetPolicy.canPick(group.copy(dohOverride = null, hostsOverride = null), null) { emptyList() })
        }
        val retained = requireNotNull(LocalGroupDnsSource.fromSnapshot(
            StoredSubscriptionConfig(1, links, "", 1, editorYaml = policy + proxies),
        ))
        assertEquals(policy + proxies, retained.text)
        assertTrue(GroupDnsTargetPolicy.canPick(group.copy(dohOverride = null, hostsOverride = null), retained) { retained.inlineNodes })
        assertFalse(GroupDnsTargetPolicy.canPick(group.copy(type = -999), retained) { retained.inlineNodes })
    }

    @Test fun genericResolversDoNotQualifyButMatchingTcpSuffixDoes() {
        val group = ProxyGroup(id = 2)
        for (header in listOf("", "dns: {enable: false, nameserver-policy: {node.example: tcp://192.0.2.53}}\n",
            "dns: {nameserver: [https://doh.pub/dns-query], fallback: [tls://1.1.1.1:853], default-nameserver: [119.29.29.29]}\n",
            "dns: {nameserver-policy: {unrelated.example: tcp://192.0.2.53}}\n",
            "dns: {nameserver-policy: {node.example: system}}\n",
            "dns: {nameserver-policy: {node.example: [tcp://192.0.2.53, system]}}\n",
            "dns: {nameserver-policy: {node.example: 'https://dns.google/dns-query'}}\n",
            "dns: {nameserver-policy: {'+.example': 'tcp://192.0.2.53', node.example: 'https://dns.google/dns-query'}}\n")) {
            val source = requireNotNull(LocalGroupDnsSource.parse(header + proxies))
            assertFalse(GroupDnsTargetPolicy.canPick(group, source) { source.inlineNodes })
            assertTrue(GroupDnsTargetPolicy.canPick(group.copy(hostsOverride = "node.example: 192.0.2.8"), source) {
                error("Explicit Hosts should not require imported nodes")
            })
        }
        val suffix = "dns: {nameserver-policy: {'+.v51124-5.qpon': 'tcp://resolver.example:8080'}}\n"
        val source = requireNotNull(LocalGroupDnsSource.parse(proxies.replace("node.example", "node.v51124-5.qpon") + suffix))
        val candidates = requireNotNull(source.dnsCandidates())
        assertTrue(GroupDnsTargetPolicy.canPick(group, source) { source.inlineNodes })
        assertFalse(GroupDnsTargetPolicy.canPick(group, source) { listOf("stale.example") })
        assertFalse(GroupDnsTargetPolicy.canPick(group.copy(dohOverride = ""), source) { source.inlineNodes })
        val selected = LocalDnsRowSelection(candidates, "", suggestDefaults = true).editorText()
        assertEquals(mapOf("+.v51124-5.qpon" to listOf("tcp://resolver.example:8080")), io.nekohasekai.sagernet.group.GroupDnsPolicy.parse(selected).rules)
    }

    @Test fun providerOnlyAndSourceFallbackDoNotNeedInlineNodes() {
        val provider = "proxy-providers: {fixture: {type: file, path: fixture.yaml}}\n"
        val source = requireNotNull(LocalGroupDnsSource.fromSnapshot(
            StoredSubscriptionConfig(1, provider, "", 1, editorYaml = policy),
        ))
        assertEquals(provider, source.text)
        assertTrue(source.inlineNodes.isEmpty())
        assertFalse(GroupDnsTargetPolicy.canPick(ProxyGroup(id = 1), source) { emptyList() })
        assertNull(source.dnsCandidates())
        val withPolicy = requireNotNull(LocalGroupDnsSource.parse(provider + policy))
        assertTrue(GroupDnsTargetPolicy.canPick(ProxyGroup(id = 1), withPolicy) { listOf("node.example") })
    }

    @Test fun matchingProxySuffixChecksAllThreeResolversButNotGlobalDuplicatesOrLookalikes() {
        val chain = listOf("https://resolver.example/dns-query", "https://192.0.2.53/dns-query", "https://198.51.100.53/dns-query")
        val source = requireNotNull(LocalGroupDnsSource.parse("""
            dns:
              proxy-server-nameserver-policy:
                '+.tx.bilibili.com': [${chain.joinToString()}]
                '+.other.example': ${chain[0]}
              proxy-server-nameserver: [${chain[1]}]
              nameserver: [${chain[2]}]
            proxies: [{type: anytls, server: jptv1.tx.bilibili.com, sni: other.example}]
        """.trimIndent()))
        val profile = requireNotNull(source.matchingDnsPolicy { source.inlineNodes })
        assertTrue(profile.matchesPrivateNode)
        assertEquals(mapOf("+.tx.bilibili.com" to chain), profile.privatePolicy.serverRules)
        val picker = LocalDnsRowSelection(profile, "", suggestDefaults = true)
        fun checked() = profile.rows.indices.filter(picker::checked)
        assertEquals(listOf(0, 1, 2, 4), checked())
        picker.clear(); assertTrue(checked().isEmpty()); picker.selectSmart()
        assertEquals(listOf(0, 1, 2, 4), checked())
        val saved = GroupDnsPolicy.parse(picker.editorText())
        assertEquals(mapOf("+.tx.bilibili.com" to chain), saved.serverRules)
        assertTrue(saved.rules.isEmpty())
        assertEquals(listOf(chain[1]), saved.servers)
        val unrelated = requireNotNull(source.dnsCandidates(listOf("nottx.bilibili.com", "tx.bilibili.com.invalid")))
        assertFalse(unrelated.matchesPrivateNode)
        assertEquals(listOf(chain[1]), LocalDnsRowSelection(unrelated, "", true).endpoints().toList())
    }

    @Test fun hostsMustApplyToNodeAndBeEnabledInTheSource() {
        val hosts = "hosts: {'+.example': 192.0.2.8}\n"
        val source = requireNotNull(LocalGroupDnsSource.parse(proxies + hosts))
        assertTrue(GroupDnsTargetPolicy.canPick(ProxyGroup(id = 1), source) { source.inlineNodes })
        assertFalse(GroupDnsTargetPolicy.canPick(ProxyGroup(id = 1, hostsOverride = ""), source) { source.inlineNodes })
        assertFalse(GroupDnsTargetPolicy.canPick(ProxyGroup(id = 1), source) { listOf("unrelated.test") })
        assertTrue(source.matchingHosts { source.inlineNodes })
        assertFalse(source.matchingHosts { listOf("notexample", "example.test") })
        assertFalse(requireNotNull(LocalGroupDnsSource.parse(proxies + hosts + "dns: {use-hosts: false}\n"))
            .matchingHosts { listOf("node.example") })
        assertNull(source.matchingDnsPolicy { error("Do not query nodes when there is no policy") })
    }

    @Test fun invalidOrEmptyOverridesDoNotMakeAnUnconfiguredGroupDiscoverable() {
        fun pick(group: ProxyGroup) = GroupDnsTargetPolicy.canPick(group, null) { error("No source") }
        assertFalse(pick(ProxyGroup(dohOverride = "dns: {enable: false}", hostsOverride = "# empty")))
        assertFalse(pick(ProxyGroup(dohOverride = "https://bad.example:65536/dns-query", hostsOverride = "[")))
        assertTrue(pick(ProxyGroup(outboundDns = "https://dns.google/dns-query", dohEnabled = false)))
        assertTrue(pick(ProxyGroup(hostsOverride = "alias.example: 192.0.2.1")))
    }

    @Test fun automaticPreviewExcludesUnrelatedRulesButExplicitPickerStillSeesThem() {
        val source = requireNotNull(LocalGroupDnsSource.parse(proxies + """
            dns:
              nameserver-policy:
                node.example: [tcp://192.0.2.53, https://dns.google/dns-query]
                unrelated.example: tcp://192.0.2.54
              nameserver: [https://dns.google/dns-query]
        """.trimIndent()))
        val profile = requireNotNull(source.dnsCandidates())
        assertEquals(mapOf("node.example" to listOf("tcp://192.0.2.53", "https://dns.google/dns-query")),
            profile.privatePolicy.rules)
        assertEquals(4, profile.rows.count { it.selectable != null })
        assertTrue(profile.auto.isEmpty()) // The subscription refresh rule is unchanged.
    }

    @Test fun manualResolversCanBeAdoptedWithoutChangingSmartSelectionOrDiscovery() {
        val yaml = """
            dns:
              nameserver-policy: {node.example: tcp://192.0.2.53}
              proxy-server-nameserver: [https://dns.google/dns-query]
              default-nameserver: [1.1.1.1]
              nameserver: [tls://223.5.5.5:853]
              fallback: [https://doh.pub/dns-query]
        """.trimIndent() + "\n"
        val source = requireNotNull(LocalGroupDnsSource.parse(proxies + yaml))
        val profile = requireNotNull(source.dnsCandidates())
        assertEquals(5, profile.rows.count { it.selectable != null })
        val selection = LocalDnsRowSelection(profile, "", suggestDefaults = true)
        val smart = selection.editorText()
        assertEquals(mapOf("node.example" to listOf("tcp://192.0.2.53")), GroupDnsPolicy.parse(smart).rules)
        assertEquals(listOf("https://dns.google/dns-query"), GroupDnsPolicy.parse(smart).servers)
        assertTrue(GroupDnsPolicy.parse(smart).bootstrap.isEmpty())
        val manuallySelected = profile.rows.indices.filter {
            profile.rows[it].category != ClashDnsCandidates.Category.POLICY
        }
        manuallySelected.forEach { selection.setChecked(it, true) }
        val saved = selection.editorText()
        assertEquals(listOf("https://dns.google/dns-query", "tls://223.5.5.5:853", "https://doh.pub/dns-query"),
            GroupDnsPolicy.parse(saved).servers)
        assertEquals(listOf("1.1.1.1"), GroupDnsPolicy.parse(saved).bootstrap)
        val reopened = LocalDnsRowSelection(profile, saved, suggestDefaults = false)
        assertTrue(manuallySelected.all(reopened::checked))
        reopened.selectSmart()
        assertEquals(smart, reopened.editorText())
    }
}
