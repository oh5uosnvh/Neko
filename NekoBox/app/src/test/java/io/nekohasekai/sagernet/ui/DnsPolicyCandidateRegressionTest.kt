package io.nekohasekai.sagernet.ui

import io.nekohasekai.sagernet.group.ClashDnsCandidates
import io.nekohasekai.sagernet.group.ClashDnsCandidates.Category
import io.nekohasekai.sagernet.group.GroupDnsPolicy
import io.nekohasekai.sagernet.group.GroupHosts
import org.junit.Assert.*
import org.junit.Test

class DnsPolicyCandidateRegressionTest {
    private val a = "https://private-a.example/dns-query"
    private val b = "https://private-b.example/dns-query"

    private fun parse(dns: String, nodes: List<String>) = ClashDnsCandidates.parse(
        "proxies: []\ndns:\n" + dns.trimIndent().prependIndent("  "), nodes)

    @Test fun privateProjectionIncludesBothTablesAndPreservesSourceAndNodeMapping() {
        val profile = parse("""
            enable: true
            nameserver-policy: {first.example: [$a, $b, $a]}
            proxy-server-nameserver-policy:
              first.example: [$b, $a]
              second.example: [$a, $b]
        """, listOf("first.example", "second.example"))
        val projected = requireNotNull(profile.privateCandidates())
        assertEquals(listOf(Category.POLICY, Category.POLICY, Category.POLICY,
            Category.PROXY_POLICY, Category.PROXY_POLICY, Category.PROXY_POLICY, Category.PROXY_POLICY), projected.rows.map { it.category })
        assertEquals(listOf(a, b, a), projected.privatePolicy.rules["first.example"])
        assertEquals(listOf(b, a), projected.privatePolicy.serverRules["first.example"])
        assertEquals(listOf(a, b), projected.privatePolicy.serverRules["second.example"])
        assertTrue(projected.rows.all { it.patterns == listOf(it.policy) })
        val picker = LocalDnsRowSelection(projected, "", true)
        val saved = GroupDnsPolicy.parse(picker.editorText())
        assertEquals(projected.privatePolicy.rules, saved.rules)
        assertEquals(projected.privatePolicy.serverRules, saved.serverRules)
        assertTrue(saved.servers.isEmpty())
        assertEquals(listOf(b, a), saved.serverRules.getValue(GroupHosts.bestMatch(saved.serverRules, "first.example")))
    }

    @Test fun sameEndpointInDifferentTablesIsIndependentlySelected() {
        val profile = parse("""
            enable: true
            nameserver-policy: {node.example: $a}
            proxy-server-nameserver-policy: {node.example: $a}
        """, listOf("node.example"))
        assertEquals(listOf(Category.POLICY, Category.PROXY_POLICY), profile.rows.map { it.category })
        val picker = LocalDnsRowSelection(profile, "", false)
        picker.setChecked(1, true)
        val saved = GroupDnsPolicy.parse(picker.editorText())
        assertTrue(saved.rules.isEmpty())
        assertEquals(mapOf("node.example" to listOf(a)), saved.serverRules)
        assertTrue(saved.servers.isEmpty())
    }

    @Test fun commaSelectorsRestoreOnlyPersistedScopeUntilExplicitlyChecked() {
        val profile = parse("""
            proxy-server-nameserver-policy: {'domain:node.example,domain-suffix:other.example': $a}
        """, listOf("node.example", "edge.other.example"))
        val row = profile.rows.single()
        assertEquals(listOf("node.example", "+.other.example"), row.patterns)
        assertTrue(row.matchesNode)
        val picker = LocalDnsRowSelection(profile, "proxy-server-nameserver-policy: {node.example: '$a'}", false)
        assertTrue(picker.checked(0))
        assertEquals(mapOf("node.example" to listOf(a)), GroupDnsPolicy.parse(picker.editorText()).serverRules)
        picker.setChecked(0, true)
        assertEquals(mapOf("node.example" to listOf(a), "+.other.example" to listOf(a)), GroupDnsPolicy.parse(picker.editorText()).serverRules)
    }

    @Test fun proxyOnlyRowsExposeEveryEndpointButDoNotFlattenConflictingPolicies() {
        val profile = parse("""
            enable: true
            proxy-server-nameserver-policy:
              first.example: [$a, $b]
              second.example: [$b, $a]
        """, listOf("first.example", "second.example"))
        assertEquals(listOf(a, b, b, a), profile.rows.mapNotNull { it.selectable })
        assertEquals(listOf("first.example", "first.example", "second.example", "second.example"), profile.rows.map { it.policy })
        assertTrue(profile.auto.isEmpty())
        assertTrue(requireNotNull(profile.privateCandidates()).rows.isNotEmpty())
        assertTrue(profile.rows.all { it.matchesNode && it.category == Category.PROXY_POLICY })
    }

    @Test fun pickerShowsEveryProxyPolicyEvenWhenOtherTablesFillTheBudget() {
        val ordinary = (1..ClashDnsCandidates.MAX_ROWS + 1).associate { "ordinary-$it.example" to a }
        val all = linkedMapOf("no-match.example" to listOf(a, b), "node.example" to listOf(b, a), "geosite:cn" to a)
        val profile = ClashDnsCandidates.inspectLocalDns(mapOf(
            GroupDnsPolicy.POLICY to ordinary, GroupDnsPolicy.SERVER_POLICY to all,
        ), listOf("node.example"))
        val rows = profile.rows.filter { it.category == Category.PROXY_POLICY }
        assertEquals(listOf("no-match.example", "no-match.example", "node.example", "node.example", "geosite:cn"),
            rows.map { it.policy })
        assertEquals(listOf(a, b, b, a), rows.mapNotNull { it.selectable })
        assertEquals(listOf(false, false, true, true, false), rows.map { it.matchesNode })
        assertEquals(ClashDnsCandidates.Status.DISPLAY_ONLY, rows.last().status)
    }

    @Test fun unsafeAndUnsupportedPolicyRowsCannotBeSavedAsResolvers() {
        val profile = parse("""
            enable: true
            proxy-server-nameserver-policy:
              node.example: [$a, 'https://unsafe.example/dns-query#PROXY']
              'geosite:cn': $b
        """, listOf("node.example"))
        assertEquals(listOf(a), profile.rows.mapNotNull { it.selectable })
        assertTrue(profile.privatePolicy.serverRules.isEmpty())
        assertNull(profile.privateCandidates())
    }
}
