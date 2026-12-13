package io.nekohasekai.sagernet.group

import io.nekohasekai.sagernet.group.ClashDnsCandidates.Category
import io.nekohasekai.sagernet.group.ClashDnsCandidates.Status
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClashDnsCandidatesTest {
    @Test fun laterFullYamlWinsOverNodesOnlyAndUnrelatedDnsButRelevantHostsAloneQualify() {
        val nodes = listOf("entry.example")
        val stub = "proxies: [{type: socks5, server: entry.example, port: 1080}]\n"
        val generic = stub + "dns: {enable: true, nameserver: [https://dns.google/dns-query]}\n"
        val unrelated = generic + "hosts: {other.example: 192.0.2.3}"
        val full = generic + "hosts: {entry.example: 192.0.2.4}"
        assertEquals(listOf(false, false, false, true), listOf(stub, generic, unrelated, full).map {
            ClashDnsCandidates.snapshotPolicy(it, nodes).preferred
        })
        assertTrue(ClashDnsCandidates.snapshotPolicy(full, nodes).auto.isEmpty())
        val scoped = stub + "dns: {enable: true, nameserver-policy: {entry.example: 'https://resolver.example/dns-query'}}"
        assertTrue(ClashDnsCandidates.snapshotPolicy(scoped, nodes).preferred)
        assertEquals(listOf("https://resolver.example/dns-query"), ClashDnsCandidates.snapshotPolicy(scoped, nodes).auto)
    }

    private fun profile(dns: String) = ClashDnsCandidates.parse(
        "proxies: [{name: entry, type: socks5, server: entry.example, port: 1080}]\ndns:\n" +
            dns.trimIndent().prependIndent("  "),
    )

    @Test fun onlyNameserverPolicySuppliesClashCandidatesAndAutomaticResolvers() {
        val first = "https://first.example/dns-query"
        val second = "https://second.example/dns-query"
        val policy = "enable: true\nnameserver-policy: {entry.example: [$first, $second]}"
        val unrelated = """
            listen: ':7874'
            respect-rules: true
            proxy-server-nameserver-policy: {entry.example: https://ignored.example/dns-query}
            nameserver: [https://default.example/dns-query]
            fallback: [https://fallback.example/dns-query]
            direct-nameserver: [https://direct.example/dns-query]
            default-nameserver: [1.1.1.1]
        """.trimIndent()
        for (nodeResolvers in listOf("", "[system]", "['udp://127.0.0.1:7874']",
            "[https://ignored.example/dns-query]", "{invalid: field}",
            (1..ClashDnsCandidates.MAX_ROWS + 1).joinToString(prefix = "[", postfix = "]") { "https://r$it.example/dns-query" },
        )) {
            val result = profile("$policy\n$unrelated\nproxy-server-nameserver: $nodeResolvers")
            assertFalse(result.truncated)
            assertEquals(listOf(first, second), result.rows.mapNotNull { it.selectable })
            assertEquals(listOf(Category.POLICY, Category.POLICY), result.rows.map { it.category })
            assertEquals((if (nodeResolvers == "[https://ignored.example/dns-query]")
                listOf("https://ignored.example/dns-query") else emptyList()) + listOf(first, second), result.auto)
            assertEquals(listOf(first, second), result.recommended)
            assertEquals(listOf(first, second), result.smart)
            assertEquals(mapOf("entry.example" to listOf(first, second)), result.privatePolicy.rules)
            assertEquals(listOf("https://ignored.example/dns-query"), result.privatePolicy.serverRules["entry.example"])
        }
        val ignoredOnly = profile("enable: true\n$unrelated\nproxy-server-nameserver: [$first]")
        assertTrue(ignoredOnly.hasDns)
        assertTrue(ignoredOnly.rows.isEmpty())
        assertEquals(listOf(first), ignoredOnly.auto)
        assertTrue(ignoredOnly.recommended.isEmpty())
        assertTrue(ignoredOnly.smart.isEmpty())
        assertTrue(ignoredOnly.privatePolicy.rules.isEmpty())
        assertEquals(listOf("https://ignored.example/dns-query"), ignoredOnly.privatePolicy.serverRules["entry.example"])
    }

    @Test fun privateCandidatesIncludeEveryMatchingProxyServerNameserverPolicyChain() {
        val first = "https://first.private.example/dns-query"
        val second = "tls://second.private.example:853"
        val yaml = """
            proxies: [{name: entry, type: socks5, server: entry.example, port: 1080}]
            dns:
              enable: true
              proxy-server-nameserver-policy:
                entry.example: [$first, $second]
                '+.entry.example': https://fallback.private.example/dns-query
              nameserver-policy:
                entry.example: https://regular.private.example/dns-query
        """.trimIndent()
        val source = requireNotNull(ClashDnsCandidates.parse(yaml).privateCandidates())
        assertEquals(listOf(Category.POLICY, Category.PROXY_POLICY, Category.PROXY_POLICY),
            source.rows.map { it.category })
        assertEquals(mapOf("entry.example" to listOf(first, second)), source.privatePolicy.serverRules)
        // The editor must show the suffix too, but it cannot override the exact runtime rule.
        val dns = requireNotNull(GroupYamlSidebands.read(yaml).dns)
        val picker = ClashDnsCandidates.inspectLocalDns(dns, listOf("entry.example"))
        assertEquals(listOf(Category.POLICY, Category.PROXY_POLICY, Category.PROXY_POLICY, Category.PROXY_POLICY),
            picker.rows.map { it.category })
        assertEquals(listOf("https://regular.private.example/dns-query", first, second,
            "https://fallback.private.example/dns-query"), picker.rows.mapNotNull { it.selectable })
        assertEquals(source.privatePolicy.serverRules, picker.privatePolicy.serverRules)
    }

    @Test fun proxyServerNameserversAreAdoptedAsAnOrderedValidatedChain() {
        val first = "https://one.example/dns-query"
        val second = "tls://two.example:853"
        val valid = profile("enable: true\nproxy-server-nameserver: [$first, $second]")
        assertEquals(listOf(first, second), valid.proxyAuto)
        assertEquals(listOf(first, second), valid.auto)
        assertEquals(listOf(first, second), valid.privateCandidates()?.proxyAuto)

        for (invalid in listOf(
            "[system, $first]", "[udp://127.0.0.1:53, $first]", "[$first, null]",
            (1..GroupDnsPolicy.MAX_SERVERS + 1).joinToString(prefix = "[", postfix = "]") { "https://r$it.example/dns-query" },
        )) {
            assertTrue(profile("enable: true\nproxy-server-nameserver: $invalid").proxyAuto.isEmpty())
        }
        assertTrue(profile("enable: false\\nproxy-server-nameserver: [$first]").proxyAuto.isEmpty())
    }

    @Test fun interactiveInspectionDoesNotRescanUnsupportedStructuredRowsOutOfContext() {
        val result = ClashDnsCandidates.parseOrScanInteractive("""
            proxies: [{server: entry.example}]
            dns:
              enable: true
              nameserver-policy: {entry.example: 'https://resolver.example/dns-query#PROXY'}
              # https://unrelated.example/dns-query
        """.trimIndent())
        assertEquals(listOf(Status.UNSAFE), result.rows.map { it.status })
        assertTrue(result.auto.isEmpty())
    }

    @Test
    fun onlyTheEffectivePolicyForEveryAcceptedDomainCanFillDoh() {
        val doh = "https://resolver.example/dns-query"
        val base = "proxies: [{server: edge.nodes.example}, {server: second.nodes.example}]\ndns:\n"
        fun parse(dns: String, nodes: List<String>? = null) = ClashDnsCandidates.parse(base +
            (if (dns.startsWith("enable:")) "" else "  enable: true\n") + dns.trimIndent().prependIndent("  "), nodes)
        assertEquals(listOf("https://dns.google/dns-query", doh), parse("""
            proxy-server-nameserver: [https://dns.google/dns-query]
            nameserver-policy:
              '+.nodes.example': $doh
              unrelated.example: https://dns.google/dns-query
        """).auto)
        assertEquals(listOf(doh), parse("""
            nameserver-policy:
              '+.nodes.example': $doh
        """, listOf("EDGE.NODES.EXAMPLE.", "192.0.2.8")).auto)
        for (dns in listOf(
            "proxy-server-nameserver: [$doh]",
            "default-nameserver: [$doh]",
            "fallback: [$doh]",
            "nameserver: [$doh]",
            "nameserver-policy: {unrelated.example: $doh}",
            "nameserver-policy: {edge.nodes.example: $doh}",
            "nameserver-policy: {'+.nodes.example': $doh, edge.nodes.example: https://other.example/dns-query}",
            "nameserver-policy: {'+.nodes.example': $doh, edge.nodes.example: https://1.1.1.1/dns-query}",
            "nameserver-policy: {'+.nodes.example': https://127.0.0.1/dns-query}",
            "nameserver-policy: {'+.nodes.example': https://dns.google/dns-query}",
            "nameserver-policy: {'*': $doh}",
            "enable: false\nnameserver-policy: {'+.nodes.example': $doh}",
        )) assertEquals(if (dns.startsWith("proxy-server-nameserver:")) listOf(doh) else emptyList(), parse(dns).auto)
        assertTrue(parse("nameserver-policy: {'+.nodes.example': $doh}", listOf("outside.example")).auto.isEmpty())
        assertTrue(parse("nameserver-policy: {'+.nodes.example': $doh}", emptyList()).auto.isEmpty())
        assertTrue(ClashDnsCandidates.parse(base + "  nameserver-policy: {'+.nodes.example': $doh}").auto.isEmpty())
    }

    @Test
    fun unsafeAndUnsupportedCandidatesCannotBeSelected() {
        val result = profile("""
            nameserver-policy:
              entry.example:
                - https://good.example/dns-query
                - 'https://unsafe.example/dns-query#PROXY'
                - 'https://creds@unsafe.example/dns-query'
                - 'https://unsafe.example/dns-query?secret=x'
                - 'https://[::ffff:127.0.0.1]/dns-query'
                - 'https://router.local/dns-query'
                - 'tls://10.0.0.20'
                - 'tcp://0177.0.0.1'
                - https://missing-path.example
                - dhcp://eth0
                - http://unsupported.example/dns-query
                - [nested-list]
        """)
        assertEquals(listOf("https://good.example/dns-query"), result.rows.mapNotNull { it.selectable })
        assertEquals(listOf(Status.SELECTABLE, Status.UNSAFE, Status.UNSAFE, Status.UNSAFE, Status.LOCAL,
            Status.LOCAL, Status.LOCAL, Status.UNSAFE, Status.UNSUPPORTED, Status.LOCAL,
            Status.UNSUPPORTED, Status.INVALID), result.rows.map { it.status })
    }

    @Test
    fun noDnsIsNotAnEmptyDnsSectionAndPreviewIsBounded() {
        assertFalse(ClashDnsCandidates.parse("proxies: []").hasDns)
        assertFalse(ClashDnsCandidates.parse("socks5://entry.example:1080").hasDns)
        assertTrue(profile("enable: false").hasDns)
        assertTrue(profile("enable: false").rows.isEmpty())
        assertTrue(ClashDnsCandidates.parse("proxies: []\ndns: [broken]").malformed)
        assertTrue(ClashDnsCandidates.parse("proxies: []\ndns: {}\ndns: {}").malformed)
        val endpoints = (1..ClashDnsCandidates.MAX_ROWS + 1).joinToString { "https://r$it.example/dns-query" }
        val tooMany = profile("nameserver-policy: {entry.example: [$endpoints]}")
        assertTrue(tooMany.truncated)
        assertEquals(ClashDnsCandidates.MAX_ROWS, tooMany.rows.size)
        assertTrue(tooMany.auto.isEmpty())
    }

    @Test
    fun clientFallbackOrderPrefersCompleteProfiles() {
        // The default chain must try a full-profile client before a nodes-only one, so a
        // provider that gates the dns section behind FlClash/Verge is still readable.
        val chain = ClashDnsCandidates.CLIENT_USER_AGENTS
        assertTrue(chain.size >= 2)
        assertTrue(chain.first().contains("FlClash", ignoreCase = true))
        assertTrue(chain.any { it.contains("clash-verge", ignoreCase = true) })
        assertTrue(chain.any { it == "clash-meta" })
        assertEquals(chain.size, chain.distinct().size)
    }

    @Test
    fun nodesOnlyProfileIsNotTreatedAsDns() {
        val nodesOnly = """
            proxies:
              - {name: a, type: anytls, server: node.example, port: 443}
        """.trimIndent()
        val profile = ClashDnsCandidates.parse(nodesOnly)
        assertFalse(profile.hasDns)
        assertTrue(profile.auto.isEmpty())
        assertTrue(profile.rows.isEmpty())
    }

    @Test
    fun acceptsH3WithPathStripsBomAndRejectsYamlAliasBomb() {
        val h3Result = profile("enable: true\nnameserver-policy: {entry.example: 'h3://dns.example/dns-query'}")
        assertEquals(listOf("h3://dns.example/dns-query"), h3Result.auto)
        assertEquals(Status.SELECTABLE, h3Result.rows.single().status)

        val bomProfile = "\uFEFFproxies: [{name: a, type: socks5, server: entry.example, port: 1080}]\n" +
            "dns:\n  enable: true\n  nameserver-policy: {entry.example: 'https://dns.example/dns-query'}\n"
        assertEquals(listOf("https://dns.example/dns-query"), ClashDnsCandidates.parse(bomProfile).auto)

        // Billion-laughs style nested alias expansion must safely fail as malformed without hanging.
        val aliasBomb = buildString {
            appendLine("a: &a [x, x, x, x, x, x, x, x, x, x]")
            appendLine("b: &b [*a, *a, *a, *a, *a, *a, *a, *a, *a, *a]")
            appendLine("c: &c [*b, *b, *b, *b, *b, *b, *b, *b, *b, *b]")
            appendLine("dns: { proxy-server-nameserver: [*c] }")
        }
        assertTrue(ClashDnsCandidates.parse(aliasBomb).malformed)
    }

    @Test
    fun recognizesMihomoDirectFlagsSingBoxJsonAndSurgeDohProfiles() {
        val mihomoFlags = profile("""
            enable: true
            prefer-h3: false
            nameserver-policy:
              entry.example:
                - 'https://private-a.example/dns-query#DIRECT'
                - 'https://private-b.example/dns-query#DIRECT&h3=true'
        """)
        assertEquals(
            listOf(
                "https://private-a.example/dns-query",
                "h3://private-b.example/dns-query",
            ),
            mihomoFlags.auto,
        )

        val singBoxJson = """
            {
              "dns": {
                "servers": [
                  { "type": "https", "tag": "dns-node", "server": "doh.private.example", "server_port": 8443, "path": "/dns-query/secret" },
                  { "type": "https", "tag": "dns-remote", "server": "dns.google", "detour": "proxy" }
                ]
              },
              "outbounds": [
                { "type": "socks", "tag": "proxy", "server": "entry.example", "server_port": 1080 }
              ]
            }
        """.trimIndent()
        val parsedSingBox = ClashDnsCandidates.parse(singBoxJson)
        assertTrue(parsedSingBox.hasDns)
        assertEquals(
            listOf("https://doh.private.example:8443/dns-query/secret"),
            parsedSingBox.rows.mapNotNull { it.selectable },
        )

        val surgeConf = """
            [General]
            doh-server = https://surge-doh.example/dns-query
            dns-server = system, 223.5.5.5
            [Proxy]
            NodeA = socks5, entry.example, 1080
        """.trimIndent()
        val parsedSurge = ClashDnsCandidates.parse(surgeConf)
        assertTrue(parsedSurge.hasDns)
        assertEquals(
            listOf("https://surge-doh.example/dns-query", "223.5.5.5"),
            parsedSurge.rows.mapNotNull { it.selectable },
        )

        val commentedRaw = """
            # Provider private DoH: https://hidden-doh.example:9443/dns-query/uuid-1
            ss://YWVzLTI1Ni1nY206cGFzcw==@entry.example:8388#HK
        """.trimIndent()
        val interactive = ClashDnsCandidates.parseOrScanInteractive(commentedRaw)
        assertTrue(interactive.hasDns)
        assertEquals(
            listOf("https://hidden-doh.example:9443/dns-query/uuid-1"),
            interactive.rows.mapNotNull { it.selectable },
        )
    }
}
