package io.nekohasekai.sagernet.ui

import io.nekohasekai.sagernet.group.GroupDnsPolicy
import io.nekohasekai.sagernet.group.GroupDnsManagement
import io.nekohasekai.sagernet.group.GroupHosts
import io.nekohasekai.sagernet.group.GroupYamlDocument
import io.nekohasekai.sagernet.group.LocalDnsHeader
import java.io.Reader
import org.junit.Assert.*
import org.junit.Test

class LocalGroupDnsSourceTest {
    @Test fun reopeningAnOverlayPreservesLateAndUnmatchedProxyCandidatesWithIndependentSelections() {
        val resolver = "https://resolver.example/dns-query"
        val yaml = "proxies: [{server: edge.example}]\ndns:\n  proxy-server-nameserver-policy:\n" +
            (1..130).joinToString("") { "    n$it.example: $resolver\n" } +
            "    edge.example: [$resolver, tls://dns.example:853]\n"
        val original = requireNotNull(LocalGroupDnsSource.parse(yaml))
        val subset = GroupDnsPolicy(serverRules = mapOf("edge.example" to listOf(resolver))).toEditorText()
        val visible = requireNotNull(LocalGroupDnsSource.parse(GroupYamlDocument.overlaySidebands(yaml,
            original.sidebands.yamlOverrides(subset, null))))
        assertEquals(1, requireNotNull(visible.dnsCandidates()).rows.size)
        val all = requireNotNull(visible.withOriginalDns(original).dnsCandidates())
        assertFalse(all.truncated)
        assertEquals(132, all.rows.size)
        val choice = LocalDnsRowSelection(all, subset, false)
        assertEquals(listOf(130), all.rows.indices.filter(choice::checked))
        choice.setChecked(0, true)
        assertEquals(setOf("n1.example", "edge.example"), GroupDnsPolicy.parse(choice.editorText()).serverRules.keys)
        choice.selectSmart()
        assertEquals(listOf(130, 131), all.rows.indices.filter(choice::checked))
    }

    @Test fun scansWholeDnsAndIncludesMatchingProxyPolicyWithoutSelectingGlobalDefaults() {
        val tcp = "tcp://entry-resolver.example.test:8080"
        val source = requireNotNull(LocalGroupDnsSource.parse("""
            proxies: [{type: socks5, server: edge.entry.example.test, port: 1080}]
            dns:
              nameserver: [https://default.example.test/dns-query]
              fallback: [https://fallback.example.test/dns-query]
              default-nameserver: [1.1.1.1]
              proxy-server-nameserver: [$tcp]
              proxy-server-nameserver-policy: {edge.entry.example.test: '$tcp'}
              nameserver-policy:
                '+.entry.example.test': [$tcp]
                unrelated.example.test: 'tcp://other.example.test:5353'
        """.trimIndent()))
        val detected = requireNotNull(source.dnsCandidates())
        val rows = detected.rows
        assertEquals(setOf("nameserver", "fallback", "default-nameserver", "proxy-server-nameserver",
            "proxy-server-nameserver-policy", "nameserver-policy"), rows.map { it.category.key }.toSet())
        assertTrue(rows[0].matchesNode)
        assertFalse(rows[1].matchesNode)
        assertEquals(tcp, rows[0].selectable)
        val chosen = LocalDnsRowSelection(detected, "", suggestDefaults = true)
        assertTrue(chosen.checked(0) && chosen.checked(1))
        assertEquals(listOf("proxy-server-nameserver-policy", "proxy-server-nameserver"),
            rows.indices.drop(2).filter(chosen::checked).map { rows[it].category.key })
        val policy = GroupDnsPolicy.parse(chosen.editorText())
        assertEquals(listOf(tcp), policy.rules["+.entry.example.test"])
        assertEquals(mapOf("edge.entry.example.test" to listOf(tcp)), policy.serverRules)
        assertEquals(listOf(tcp), policy.servers)
        assertTrue(policy.bootstrap.isEmpty())
        chosen.setChecked(rows.indexOfFirst { it.category.key == "proxy-server-nameserver" }, false)
        assertTrue(GroupDnsPolicy.parse(chosen.editorText()).servers.isEmpty())
        chosen.selectSmart()
        assertEquals(listOf(tcp), GroupDnsPolicy.parse(chosen.editorText()).servers)

        val single = requireNotNull(LocalGroupDnsSource.parse("dns: {nameserver-policy: {'+.unknown.example': '$tcp'}}\n" +
            "proxies: [{server: no-match.example.test}]"))
        val singleRow = requireNotNull(single.dnsCandidates())
        assertFalse(singleRow.rows.single().matchesNode)
        assertTrue(LocalDnsRowSelection(singleRow, "", suggestDefaults = true).checked(0))
    }
    @Test fun fullEditorDoesNotTreatLegacyDnsFragmentsAsDocuments() {
        val hosts = "hosts: {node.example: 192.0.2.1}"
        val dns = "dns: {nameserver: [https://private.example/dns-query]}"
        val surge = "[General]\ndoh-server = https://private.example/dns-query"
        listOf(hosts, dns, "# cached excerpt\n$dns\n$hosts", surge, """{"dns":{"servers":[]}}""").forEach {
            assertTrue(GroupConfigSource.isDnsFragment(it))
        }
        listOf("proxies: [{server: node.example}]\n$hosts", """{"outbounds":[],"dns":{"servers":[]}}""",
            "$surge\n[Proxy]\nNode = socks5, node.example, 1080", "socks5://node.example:1080#node", "",
        ).forEach { assertFalse(GroupConfigSource.isDnsFragment(it)) }
    }

    @Test fun onlyClashYamlDocumentsSupplyInlineHostsContext() {
        listOf(
            null,
            "https://example.test/subscribe",
            "socks5://node.example:1080#node\n# https://private.example/dns-query",
            "[General]\ndoh-server = https://private.example/dns-query",
            """{"proxies":[{"server":"node.example"}],"hosts":{"node.example":"192.0.2.1"}}""",
            """{"outbounds":[],"dns":{"servers":["https://private.example/dns-query"]}}""",
            "hosts: {node.example: 192.0.2.1}",
            "proxies: []\nhosts: {node.example: 192.0.2.1}",
            "proxies: [\nhosts: {node.example: 192.0.2.1}",
        ).forEach { assertNull(LocalGroupDnsSource.parse(it)) }
        val body = "{proxies: [{server: node.example}], hosts: {node.example: 192.0.2.1, other.example: 192.0.2.2}}"
        val nodes = requireNotNull(LocalGroupDnsSource.parse(body)).inlineNodes
        assertEquals(listOf("node.example"), nodes)
        assertEquals(mapOf("node.example" to listOf("192.0.2.1")),
            GroupHosts.nodeRelevantHosts(GroupDnsManagement.draftHosts(body), nodes))
        assertNotNull(LocalGroupDnsSource.parse("\uFEFF# comment\n---\nproxies: [{server: node.example}]"))
    }

    @Test fun candidatesUseOnlyNameserverPolicyBeforeProxies() {
        val body = """
            # proxies: this is not a key
            note: |
              proxies: also not a key
            extras:
              proxies: []
              dns: {proxy-server-nameserver: [https://nested.example/dns-query]}
            dns:
              enable: true
              default-nameserver: [1.1.1.1]
              nameserver: [https://ordinary.example/dns-query]
              fallback: [https://fallback.example/dns-query]
              proxy-server-nameserver-policy: {ignored.example: tcp://192.0.2.3}
              proxy-server-nameserver: [https://dns.google/dns-query, tcp://192.0.2.53:5353]
              nameserver-policy:
                '+.other.example': [tcp://192.0.2.53:5353, https://dns.google/dns-query]
                '+.example': https://second.example/dns-query
            proxies: [{server: node.example}]
        """.trimIndent()
        val profile = requireNotNull(LocalDnsHeader.inspect(body).localDnsCandidates())
        val policy = profile.privatePolicy
        assertTrue(policy.servers.isEmpty())
        assertTrue(profile.rows.all { it.category.key == "nameserver-policy" })
        assertEquals(listOf("+.other.example", "+.example"), policy.rules.keys.toList())
        assertEquals(listOf("tcp://192.0.2.53:5353", "https://dns.google/dns-query"), policy.rules["+.other.example"])
        assertTrue(policy.serverRules.isEmpty())
        assertTrue(policy.bootstrap.isEmpty())
        assertTrue(profile.auto.isEmpty())
        assertTrue(profile.recommended.isEmpty())
        assertEquals(policy.toEditorText(), GroupDnsPolicy.parse(policy.toEditorText()).toEditorText())
    }

    @Test fun detectionNeverRequiresValidNodesOrReadsTheirBody() {
        val header = "dns: {nameserver-policy: {node.example: tcp://192.0.2.53}}\n"
        val truncated = header + "proxies: [{bad: 'unterminated"
        val expected = listOf("tcp://192.0.2.53")
        assertNull(LocalGroupDnsSource.parse(truncated))
        assertEquals(expected, LocalDnsHeader.inspect(truncated).rules["node.example"])
        assertEquals(expected, LocalDnsHeader.inspect("{dns: {nameserver-policy: {node.example: tcp://192.0.2.53}}, proxies: [").rules["node.example"])

        // A realistic parser read-ahead budget, not a fake EOF: a second large read fails.
        val available = header + "proxies:\n" + "  - {name: node, server: node.example}\n".repeat(160)
        val limit = 2048
        var read = 0
        val reader = object : Reader() {
            override fun read(buffer: CharArray, offset: Int, length: Int): Int {
                if (length == 0) return 0
                assertTrue("inspected the node body past the look-ahead budget", read < limit)
                val size = minOf(length, limit - read)
                available.toCharArray(buffer, offset, read, read + size)
                read += size
                return size
            }
            override fun close() = Unit
        }
        assertEquals(expected, LocalDnsHeader.inspect(reader, header).rules["node.example"])
        assertTrue(read in header.length..limit)
    }

    @Test fun noInferenceFromProvidersCommentsTemplateOrFieldsAfterProxies() {
        val header = "dns: {nameserver-policy: {node.example: tcp://192.0.2.53}}"
        val markedTemplate = GroupYamlDocument.dump(GroupHosts.loadDocument("$header\nproxies: []"), templateDns = true)
        listOf(
            "proxy-providers: {fixture: {url: 'https://private.example/dns-query'}}\n# $header",
            "extra: {$header}\nproxies: []",
            "defaults: &defaults {$header}\n<<: *defaults\nproxies: []",
            "proxies: []\n$header",
            "dns: {enable: false, nameserver-policy: {node.example: tcp://192.0.2.53}}\nproxies: []",
            "[General]\ndoh-server = https://private.example/dns-query",
            """{"outbounds":[],"dns":{"servers":["tls://private.example"]}}""",
            "dns: {proxy-server-nameserver: tcp://192.0.2.53}\nproxies: []",
            markedTemplate,
        ).forEach { assertNull(it, LocalDnsHeader.inspect(it).localDnsCandidates()) }
        assertEquals(listOf("tcp://192.0.2.54"),
            LocalDnsHeader.inspect(markedTemplate.replace("192.0.2.53", "192.0.2.54")).rules["node.example"])
    }
}
