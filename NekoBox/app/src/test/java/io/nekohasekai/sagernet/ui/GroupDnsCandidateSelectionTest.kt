package io.nekohasekai.sagernet.ui

import io.nekohasekai.sagernet.group.ClashDnsCandidates
import io.nekohasekai.sagernet.group.ClashDnsCandidates.Category
import io.nekohasekai.sagernet.group.ClashDnsCandidates.Profile
import io.nekohasekai.sagernet.group.ClashDnsCandidates.Row
import io.nekohasekai.sagernet.group.ClashDnsCandidates.Status
import io.nekohasekai.sagernet.group.GroupDnsPolicy
import io.nekohasekai.sagernet.group.LocalDnsHeader
import org.junit.Assert.*
import org.junit.Test

class GroupDnsCandidateSelectionTest {
    @Test fun selectedLocalEndpointsKeepTheirSourceRuleAndChainOrder() {
        val doh = "https://dns.google/dns-query"
        val tcp = "tcp://192.0.2.53"
        val source = LocalDnsHeader.inspect("""
            dns:
              proxy-server-nameserver: [$doh, $tcp]
              nameserver-policy:
                '+.example': [$tcp, $doh, $tcp]
                specific.example: [$doh, $tcp]
            proxies: []
        """.trimIndent())
        val current = "nameserver-policy: {local.example: 'tls://192.0.2.54', specific.example: '$tcp'}"
        val chosen = GroupDnsPolicy.parse(mergeDetectedPolicy(current, source, linkedSetOf(tcp, doh)))
        assertTrue(chosen.servers.isEmpty())
        assertEquals(listOf("+.example", "specific.example", "local.example"), chosen.rules.keys.toList())
        assertEquals(listOf(tcp, doh, tcp), chosen.rules["+.example"])
        assertEquals(listOf(doh, tcp), chosen.rules["specific.example"])
        val filtered = GroupDnsPolicy.parse(mergeDetectedPolicy(current, source, setOf(tcp)))
        assertTrue(filtered.servers.isEmpty())
        assertEquals(listOf(tcp, tcp), filtered.rules["+.example"])
        assertEquals(listOf(tcp), filtered.rules["specific.example"])
    }

    @Test fun detectKeepsUnlistedManualResolversInPlaceAndAddsOnlyCheckedCandidates() {
        val current = "https://manual.example/path\n$regular"
        assertEquals("$current\n$policy", mergeDetectedDoh(current, "$regular\n$policy", setOf(regular, policy)))
        assertEquals("https://manual.example/path\n$policy", mergeDetectedDoh(current, policy, setOf(regular, policy)))
        assertEquals("https://manual.example/path\n$policy\n$regular", mergeDetectedDoh(current, "$policy\n$regular", setOf(regular, policy)))
    }
    @Test
    fun automaticDraftOnlyUsesTheExplicitlyValidatedChain() {
        val endpoint = "https://policy-resolver.example/dns-query"
        val scanned = Row(Category.SCANNED, null, "https://provider.example/download", Status.SELECTABLE)
        assertEquals(endpoint, detectedDohDraft(Profile(emptyList(), listOf(endpoint), true, false)))
        assertEquals("", detectedDohDraft(Profile(listOf(scanned), emptyList(), true, false)))
        assertEquals("", detectedDohDraft(Profile(listOf(scanned), emptyList(), true, false, malformed = true)))
    }

    @Test fun localResolversRemainVisibleButCannotBeSelectedFromNameserverPolicy() {
        val endpoint = "https://private.example/dns-query"
        val source = LocalDnsHeader.inspect("""
            dns:
              nameserver-policy:
                entry.example: [system, dhcp://auto, udp://127.0.0.1:53, $endpoint]
            proxies: []
        """.trimIndent())
        val profile = requireNotNull(source.localDnsCandidates())
        assertEquals(listOf(ClashDnsCandidates.Status.LOCAL, ClashDnsCandidates.Status.LOCAL,
            ClashDnsCandidates.Status.LOCAL, ClashDnsCandidates.Status.SELECTABLE), profile.rows.map { it.status })
        assertEquals(listOf(endpoint), profile.rows.mapNotNull { it.selectable })
        assertEquals(listOf(endpoint), GroupDnsCandidateSelection(profile, "", suggestDefaults = true).chosen.toList())
    }

    @Test fun localPolicyPrefillsAndChecksTheSameRulesAndSavesTheirScope() {
        val source = LocalDnsHeader.inspect("""
            dns:
              proxy-server-nameserver: [$regular]
              proxy-server-nameserver-policy: {first.example: $regular}
              nameserver-policy:
                first.example: [$longPolicy, $policy]
                second.example: [$policy, $longPolicy]
            proxies: []
        """.trimIndent())
        val profile = requireNotNull(source.localDnsCandidates())
        val draft = GroupDnsEditorDraft(null, "", true, null, "")
        assertTrue(draft.doh.autofill(profile.privatePolicy.toEditorText()))
        val choices = GroupDnsCandidateSelection(profile, selectedPolicyEndpoints(draft.doh.text)).chosen
        assertEquals(listOf(longPolicy, policy), choices.toList())
        assertNull(draft.doh.overrideChange)
        draft.doh.acceptPreview()
        val saved = GroupDnsPolicy.parse(requireNotNull(draft.doh.overrideChange))
        assertEquals(source.rules, saved.rules)
        assertTrue(saved.servers.isEmpty())
        assertTrue(saved.serverRules.isEmpty())
        draft.doh.clear()
        assertFalse(draft.doh.autofill(profile.privatePolicy.toEditorText()))
        assertTrue(GroupDnsCandidateSelection(profile, selectedPolicyEndpoints(draft.doh.text), draft.doh.canAutofill).chosen.isEmpty())
    }

    @Test fun proxySmartPreviewCanBeAcceptedEditedClearedOrCancelled() {
        val source = requireNotNull(LocalGroupDnsSource.parse("""
            proxies: [{server: node.example}]
            dns:
              proxy-server-nameserver: [tcp://192.0.2.53, https://dns.google/dns-query]
              nameserver: [https://ordinary.example/dns-query]
              nameserver-policy: {node.example: https://private.example/dns-query}
        """.trimIndent()))
        val profile = requireNotNull(source.dnsCandidates())
        val preview = localDnsPreview(profile)
        val parsed = GroupDnsPolicy.parse(preview)
        assertEquals(listOf("tcp://192.0.2.53", "https://dns.google/dns-query"), parsed.servers)
        assertEquals(listOf("https://private.example/dns-query"), parsed.rules["node.example"])
        val draft = GroupDnsEditorDraft(null, "", true, null, "")
        assertTrue(draft.doh.autofill(preview))
        assertNull(draft.doh.overrideChange) // Closing the manager does not save the preview.
        val selection = LocalDnsRowSelection(profile, draft.doh.text, draft.doh.shouldDefaultPolicies)
        assertTrue(profile.rows.indices.filter { profile.rows[it].category == Category.PROXY }.all(selection::checked))
        draft.doh.acceptPreview()
        assertEquals(preview, draft.doh.overrideChange)
        draft.doh.clear()
        assertEquals("", draft.doh.overrideChange)
        assertFalse(draft.doh.autofill(preview))
        assertFalse(LocalDnsRowSelection(profile, draft.doh.text, draft.doh.shouldDefaultPolicies).checked(
            profile.rows.indexOfFirst { it.category == Category.PROXY }))
        assertFalse(GroupDnsEditorDraft("", "", true, null, "").doh.autofill(preview))
        val manual = GroupDnsEditorDraft(null, "", true, null, "")
        manual.doh.edit("https://manual.example/dns-query")
        assertFalse(manual.doh.autofill(preview))
    }

    @Test fun acceptedProxySmartSelectionReachesRuntimeResolver() {
        val source = requireNotNull(LocalGroupDnsSource.parse("""
            proxies: [{server: node.example}]
            dns:
              proxy-server-nameserver: [tcp://192.0.2.53:5353]
        """.trimIndent()))
        val profile = requireNotNull(source.dnsCandidates())
        val draft = GroupDnsEditorDraft(null, "", true, null, "")
        assertTrue(draft.doh.autofill(localDnsPreview(profile)))
        val picker = LocalDnsRowSelection(profile, draft.doh.text, draft.doh.shouldDefaultPolicies)
        picker.selectSmart()
        draft.doh.select(picker.editorText(), picker.endpoints())
        val group = io.nekohasekai.sagernet.database.ProxyGroup(id = 82, dohOverride = draft.doh.overrideChange)
        val tcp = io.nekohasekai.sagernet.fmt.TcpEntryDnsConfig.load(group,
            object : io.nekohasekai.sagernet.fmt.ConfigBuildEnvironment {})
        val dns = com.google.gson.JsonParser.parseString(requireNotNull(tcp.forHost("node.example")))
            .asJsonObject.getAsJsonObject("dns")
        val servers = dns.getAsJsonArray("servers").map { it.asJsonObject }.associateBy { it["tag"].asString }
        val policy = servers.getValue(dns["final"].asString)
        val endpoint = servers.getValue(policy.getAsJsonArray("fallback").single().asString)
        assertEquals("tcp", endpoint["type"].asString)
        assertEquals("192.0.2.53", endpoint["server"].asString)
        assertEquals(5353, endpoint["server_port"].asInt)
    }

    @Test fun proxyPreviewExcludesUnsafeAndTruncatedSources() {
        val source = requireNotNull(LocalGroupDnsSource.parse("""
            proxies: [{server: node.example}]
            dns:
              proxy-server-nameserver: [system, 'udp://127.0.0.1:53', tcp://192.0.2.53]
        """.trimIndent()))
        val profile = requireNotNull(source.dnsCandidates())
        assertEquals(listOf("tcp://192.0.2.53"), GroupDnsPolicy.parse(localDnsPreview(profile)).servers)
        val truncated = Profile(profile.rows, emptyList(), true, true)
        assertEquals("", localDnsPreview(truncated))
    }

    private val regular = "https://ordinary.example/dns-query"
    private val longPolicy = "https://dns.example/dns-query/" + "x".repeat(400)
    private val policy = "https://policy.example/dns-query"
    private val invalid = "https://unavailable.example/dns-query"
    private val profile = Profile(listOf(
        Row(Category.POLICY, "entry.example", regular, Status.SELECTABLE),
        Row(Category.POLICY, "+.example", longPolicy, Status.SELECTABLE),
        Row(Category.POLICY, "another.example", longPolicy, Status.SELECTABLE),
        Row(Category.POLICY, "policy.example", policy, Status.SELECTABLE),
        Row(Category.POLICY, "local.example", invalid, Status.LOCAL),
    ), listOf(longPolicy), true, false)

    @Test fun explicitValuesPreselectAndDuplicateRowsShareOneEndpoint() {
        val selection = GroupDnsCandidateSelection(profile, "$regular\n$invalid\n")
        assertEquals(listOf(regular), selection.chosen.toList())
        selection.setChecked(longPolicy, true)
        selection.setChecked(longPolicy, false)
        selection.setChecked(invalid, true)
        selection.setChecked(policy, true)
        selection.setChecked(longPolicy, true)
        assertEquals(listOf(regular, policy, longPolicy), selection.chosen.toList())
    }

    @Test fun managerCanRemoveSelectedCandidatesButAnUntouchedEmptyPickerCannotClear() {
        val selection = GroupDnsCandidateSelection(profile, "")
        assertTrue(selection.chosen.isEmpty())
        assertFalse(selection.canConfirm(allowEmpty = true))
        assertFalse(selection.canConfirm(allowEmpty = false))
        val existing = GroupDnsCandidateSelection(profile, regular)
        existing.setChecked(regular, false)
        assertTrue(existing.canConfirm(allowEmpty = true))
        assertFalse(existing.canConfirm(allowEmpty = false))
    }

    @Test fun loopbackAndGlobalDefaultsLeavePickerUncheckedUnlessExplicitlySelected() {
        val text = """
            proxies: [{server: entry.example}]
            dns:
              enable: true
              listen: ':7874'
              proxy-server-nameserver: ['udp://127.0.0.1:7874']
              nameserver: [$regular]
              fallback: [$policy]
              default-nameserver: [$longPolicy]
        """.trimIndent()
        val parsed = io.nekohasekai.sagernet.group.ClashDnsCandidates.parseOrScanInteractive(text)
        assertTrue(parsed.rows.isEmpty())
        val draft = GroupDnsEditorDraft(null, "", true, null, "")
        assertFalse(draft.doh.autofill(detectedDohDraft(parsed)))
        assertTrue(GroupDnsCandidateSelection(parsed, draft.doh.text).chosen.isEmpty())
        assertTrue(GroupDnsCandidateSelection(parsed, regular).chosen.isEmpty())
    }

    @Test fun sharedPrivatePolicyIsPreselectedWithoutSilentlyAdoptingIt() {
        val text = """
            proxies: [{server: actual-node.example}]
            dns:
              enable: true
              nameserver: [https://doh.pub/dns-query, https://dns.alidns.com/dns-query]
              nameserver-policy:
                normal.example: [$longPolicy, $policy]
                pro.example: [$longPolicy, $policy]
        """.trimIndent()
        val parsed = io.nekohasekai.sagernet.group.ClashDnsCandidates.parse(text)
        assertTrue(parsed.auto.isEmpty())
        assertEquals(listOf(longPolicy, policy), parsed.recommended)
        val draft = GroupDnsEditorDraft(null, "", true, null, "")
        assertTrue(draft.doh.autofill(recommendedDohDraft(parsed)))
        assertFalse(draft.hasChanges)
        assertEquals(listOf(longPolicy, policy), GroupDnsCandidateSelection(parsed, "", true).chosen.toList())
        assertEquals(listOf(policy), GroupDnsCandidateSelection(parsed, policy, true).chosen.toList())
        draft.doh.clear()
        assertTrue(GroupDnsCandidateSelection(parsed, draft.doh.text, draft.doh.canAutofill).chosen.isEmpty())

        val conflicting = text.replace("pro.example: [$longPolicy, $policy]", "pro.example: [$policy, $longPolicy]")
        assertTrue(io.nekohasekai.sagernet.group.ClashDnsCandidates.parse(conflicting).recommended.isEmpty())
        val mixed = text.replace(policy, "https://doh.pub/dns-query")
        assertTrue(io.nekohasekai.sagernet.group.ClashDnsCandidates.parse(mixed).recommended.isEmpty())
    }

    @Test fun smartSelectsOrderedMatchingPolicyWithoutAdoptingOrSelectingGlobalDns() {
        val public = "https://doh.pub/dns-query"
        val text = """
            proxies: [{server: edge.nodes.example}, {server: unmatched.example}]
            dns:
              enable: true
              proxy-server-nameserver: [system]
              nameserver: [$regular]
              default-nameserver: [1.1.1.1]
              nameserver-policy:
                '+.nodes.example': [$policy, $public, $policy]
                unrelated.example: $longPolicy
        """.trimIndent()
        val parsed = ClashDnsCandidates.parse(text)
        assertEquals("", detectedDohDraft(parsed))
        assertEquals("", recommendedDohDraft(parsed))
        assertEquals(listOf(policy, public), GroupDnsCandidateSelection(parsed, "", true).chosen.toList())
        val selection = GroupDnsCandidateSelection(parsed, longPolicy, true)
        assertEquals(listOf(longPolicy), selection.chosen.toList())
        selection.selectSmart()
        assertEquals(listOf(policy, public), selection.chosen.toList())
        selection.clear()
        assertTrue(selection.chosen.isEmpty())

        val conflict = text.replace("unrelated.example: $longPolicy", "unmatched.example: $longPolicy")
        val local = text.replace(public, "127.0.0.1")
        val lossy = text.replace(public, "'$public#ecs=192.0.2.1/24'")
        val disabled = text.replace("enable: true", "enable: false")
        val dynamic = text.replace("'+.nodes.example':", "'geosite:example': $regular\n    '+.nodes.example':")
        listOf(conflict, local, lossy, disabled, dynamic).forEach { body ->
            val unavailable = GroupDnsCandidateSelection(ClashDnsCandidates.parse(body), regular)
            unavailable.selectSmart()
            assertTrue(unavailable.chosen.isEmpty())
        }
    }
}
