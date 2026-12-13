package io.nekohasekai.sagernet.group

import io.nekohasekai.sagernet.fmt.socks.SOCKSBean
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class GroupYamlSidebandsTest {
    @Test fun visibleGroupYamlCannotReintroduceTemplateNodesOrProviders() {
        val bean = SOCKSBean().apply {
            initializeDefaultValues()
            name = "Visible"
            serverAddress = "visible.example"
            serverPort = 1080
        }
        val result = GroupYamlExport.visibleGroup(listOf(bean), """
            proxies: [{name: Hidden, type: socks5, server: hidden.example, port: 1080}]
            proxy-providers: {foreign: {type: file, path: foreign.yml}}
            proxy-groups:
              - {name: Select, type: select, proxies: [Hidden, Visible, DIRECT], use: [foreign]}
              - {name: Auto, type: url-test, include-all: true}
        """.trimIndent(), mapOf("hosts" to mapOf("fixture.example" to "192.0.2.1")))
        val root = GroupHosts.loadDocument(requireNotNull(result.document))
        assertEquals(0, result.omitted)
        val nodes = root["proxies"] as List<*>
        assertEquals("Visible", (nodes.single() as Map<*, *>)["name"])
        assertFalse(root.containsKey("proxy-providers"))
        val groups = root["proxy-groups"] as List<*>
        val select = groups[0] as Map<*, *>
        val auto = groups[1] as Map<*, *>
        assertEquals(listOf("Visible", "DIRECT"), select["proxies"])
        assertFalse(select.containsKey("use"))
        assertEquals(true, auto["include-all-proxies"])
        assertFalse(auto.containsKey("include-all"))
        assertNotNull(root["hosts"])
    }

    private val yaml = """
        proxies: [{name: Fixture, type: socks5, server: entry.example, port: 1080}]
        dns:
          enable: true
          prefer-h3: false
          nameserver-policy:
            entry.example: [https://private.example/dns-query, https://dns.google/dns-query]
            'rule-set:custom': [https://other.example/dns-query]
            'domain-suffix:edge.example': [tls://first.example, tls://second.example]
          proxy-server-nameserver-policy:
            entry.example: [https://private-node.example/dns-query, https://dns.google/dns-query]
        hosts:
          entry.example: [192.0.2.1, '2001:db8::1']
          another.example: entry.example
    """.trimIndent()
    private val imported = GroupYamlSidebands.read(yaml)
    private val template = "dns: {enable: true, nameserver: [114.114.114.114]}\nhosts: {not-the-group.example: 192.0.2.99}\n"

    @Test fun absentRefreshAndPrivateBackupFormatKeepFullSidebands() {
        val legacy = GroupYamlSidebands.stored(GroupYamlSidebands.serialize(imported.dns), GroupYamlSidebands.serialize(imported.hosts))
        val refreshed = legacy.merged(GroupYamlSidebands.read("socks5://entry.example:1080"))
            .merged(GroupYamlSidebands.read("proxies: []\ndns: {}\nhosts: {}"))
        assertEquals(imported.dns, refreshed.dns)
        assertEquals(imported.hosts, refreshed.hosts)
        val profile = requireNotNull(refreshed.dnsProjection(listOf("entry.example"))?.privateCandidates())
        assertEquals(listOf("https://private.example/dns-query", "https://dns.google/dns-query"),
            profile.privatePolicy.rules["entry.example"])
        assertEquals(listOf("https://private-node.example/dns-query", "https://dns.google/dns-query"),
            profile.privatePolicy.serverRules["entry.example"])
        assertEquals(listOf("https://private-node.example/dns-query", "https://dns.google/dns-query"),
            profile.rows.filter { it.category == ClashDnsCandidates.Category.PROXY_POLICY }.mapNotNull { it.selectable })
        assertNull(refreshed.dnsProjection(listOf("unrelated.example"))?.privateCandidates())
        assertEquals(listOf("192.0.2.1", "2001:db8::1"), refreshed.hostsProjection()["entry.example"])
        assertTrue(imported.withoutOverrides("", "").yamlOverrides(null, null).isEmpty())
    }

    @Test fun overlayHonorsNewSelectorOrderEvenWhenMapsCompareEqual() {
        val newest = yaml.replace("    'rule-set:custom': [https://other.example/dns-query]\n", "")
            .replace("  nameserver-policy:\n", "  nameserver-policy:\n    'rule-set:custom': [https://other.example/dns-query]\n")
        val merged = imported.merged(GroupYamlSidebands.read(newest))
        val overlay = GroupYamlDocument.overlaySidebands(yaml, merged.yamlOverrides(null, null))
        val rules = GroupYamlSidebands.read(overlay).dns?.get("nameserver-policy") as Map<*, *>
        assertEquals(listOf("rule-set:custom", "entry.example", "domain-suffix:edge.example"), rules.keys.toList())
        assertEquals(listOf("tls://first.example", "tls://second.example"), rules["domain-suffix:edge.example"])
    }

    @Test fun fullAndFilteredYamlKeepSourceSettingsAndExplicitBlanksMaskBoth() = runBlocking {
        val bean = SOCKSBean().apply { initializeDefaultValues(); name = "Filtered"; serverAddress = "entry.example"; serverPort = 1080 }
        for (filtered in listOf(false, true)) {
            for (clear in listOf(false, true)) {
                val result = GroupYamlExport.fromSource(yaml.takeUnless { filtered }, { listOf(bean) }, { template },
                    sidebandOverrides = imported.yamlOverrides("".takeIf { clear }, "".takeIf { clear }),
                ) { error("Native rows and existing YAML do not parse links") }
                val root = GroupHosts.loadDocument(requireNotNull(result.document))
                assertEquals(if (filtered) "Filtered" else "Fixture", ((root["proxies"] as List<*>).single() as Map<*, *>)["name"])
                assertEquals(imported.dns.takeUnless { clear }, root["dns"])
                assertEquals(imported.hosts.takeUnless { clear }, root["hosts"])
            }
        }
    }

    @Test fun editorReopenAndConversionKeepOrderedFullPoliciesWithoutResurrectingClears() = runBlocking {
        val links = SubscriptionEditorFormat.convert(SubscriptionEditorFormat.open(yaml)) { template }
        val reopened = SubscriptionEditorFormat.overlay(SubscriptionEditorFormat.open(links.text), imported.yamlOverrides(null, null))
        for (draft in listOf(links, reopened)) {
            val restored = SubscriptionEditorFormat.convert(draft) { template }
            assertEquals(imported.hosts, GroupYamlSidebands.read(restored.text).hosts)
            val restoredDns = requireNotNull(GroupYamlSidebands.read(restored.text).dns)
            assertEquals(imported.dns, restoredDns)
            for (key in listOf("nameserver-policy", "proxy-server-nameserver-policy")) {
                assertEquals((imported.dns?.get(key) as Map<*, *>).keys.toList(), (restoredDns[key] as Map<*, *>).keys.toList())
            }
        }
        val masks = imported.yamlOverrides("", "")
        val clearedLinks = SubscriptionEditorFormat.convert(SubscriptionEditorFormat.open(yaml), masks) { template }
        val restored = SubscriptionEditorFormat.convert(clearedLinks, masks) { template }
        val prepared = SubscriptionEditorFormat.prepare(links, masks)
        for (text in listOf(restored.text, requireNotNull(prepared.yamlContext))) {
            val root = GroupHosts.loadDocument(text)
            assertFalse(root.containsKey("dns"))
            assertFalse(root.containsKey("hosts"))
        }
    }

    @Test fun templateDnsStaysInYamlUntilExplicitlyClearedButIsNotAnImportedPolicy() = runBlocking {
        val source = SubscriptionEditorFormat.open("socks5://entry.example:1080#Fixture\n")
        val own = "dns: {nameserver-policy: {entry.example: https://private.example/dns-query}}\n"
        val document = SubscriptionEditorFormat.convert(source) { own }.text
        assertEquals(GroupHosts.loadDocument(own)["dns"], GroupHosts.loadDocument(document)["dns"])
        assertNull(GroupYamlSidebands.read(document).dns)
        assertNull(ClashDnsCandidates.parseOrScanInteractive(document, listOf("entry.example")).privateCandidates())
        assertNotNull(GroupYamlSidebands.read(document.replace("private.example", "new.example")).dns)
        val clear = GroupYamlDocument.overlaySidebands(document, mapOf("dns" to null))
        assertFalse(GroupHosts.loadDocument(clear).containsKey("dns"))
    }

    @Test fun freshLegacyFragmentOverridesConflictingOlderHostsSidecar() {
        val legacy = GroupYamlSidebands.fromLegacySnapshot(
            "hosts: {entry.example: 192.0.2.53, other.example: 192.0.2.54}",
            "dns: {nameserver: [https://example.test/dns-query]}\nhosts: {entry.example: 192.0.2.52}",
            allowFragment = true,
        )
        assertEquals(listOf("192.0.2.52"), legacy.hostsProjection()["entry.example"])
        assertEquals(listOf("192.0.2.54"), legacy.hostsProjection()["other.example"])
    }
    @Test fun builtinPublicResolversNeverBecomePrivateEvenUnderAnExactSelector() {
        val publicOnly = """
            proxies: [{name: Fixture, type: socks5, server: entry.example, port: 1080}]
            dns:
              enable: true
              nameserver-policy:
                entry.example: [https://114.114.114.114/dns-query, tls://dns.google]
        """.trimIndent()
        val profile = requireNotNull(GroupYamlSidebands.read(publicOnly).dnsProjection(listOf("entry.example")))
        assertTrue(profile.auto.isEmpty())
        assertNull(profile.privateCandidates())
    }
}
