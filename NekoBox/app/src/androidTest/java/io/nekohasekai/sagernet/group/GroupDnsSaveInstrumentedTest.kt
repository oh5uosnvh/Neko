package io.nekohasekai.sagernet.group

import androidx.test.ext.junit.runners.AndroidJUnit4
import io.nekohasekai.sagernet.GroupType
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.database.SubscriptionBean
import io.nekohasekai.sagernet.fmt.AndroidConfigBuildEnvironment
import io.nekohasekai.sagernet.fmt.scopedDoh
import io.nekohasekai.sagernet.fmt.unscopedNodeDns
import io.nekohasekai.sagernet.ktx.applyDefaultValues
import io.nekohasekai.sagernet.ui.GroupDnsEditorDraft
import io.nekohasekai.sagernet.ui.localDnsCandidates
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GroupDnsSaveInstrumentedTest {
    @Test fun inheritedNodePolicyAndHostsReachDialerWithoutOpeningTheEditor() = runBlocking(Dispatchers.IO) {
        val groups = SagerDatabase.groupDao
        val id = groups.createGroup(ProxyGroup(name = "Inherited node policy", type = GroupType.SUBSCRIPTION,
            subscription = SubscriptionBean().applyDefaultValues()))
        try {
            val yaml = """
                proxies: [{name: fixture, type: socks5, server: edge.nodes.example, port: 1080}]
                dns:
                  proxy-server-nameserver-policy:
                    '+.nodes.example': [https://resolver.example/dns-query, https://192.0.2.10/dns-query, https://192.0.2.11/dns-query]
                hosts: {other.example: 192.0.2.12}
            """.trimIndent()
            assertEquals(1, RawUpdater.applyEditedSubscriptionConfig(requireNotNull(groups.getById(id)), yaml, expectedSnapshotAtMs = 0L))
            val fresh = requireNotNull(groups.getById(id))
            assertNull(fresh.dohOverride)
            assertNull(fresh.hostsOverride)
            val policy = AndroidConfigBuildEnvironment.scopedDoh(fresh)
            assertTrue(policy.rules.isEmpty())
            assertTrue(policy.servers.isEmpty())
            assertEquals(listOf("https://resolver.example/dns-query", "https://192.0.2.10/dns-query", "https://192.0.2.11/dns-query"),
                policy.serverRules["+.nodes.example"])
            assertEquals(listOf("192.0.2.12"), AndroidConfigBuildEnvironment.groupHosts(fresh)["other.example"])
            val dial = io.nekohasekai.sagernet.fmt.TcpEntryDnsConfig.load(fresh, AndroidConfigBuildEnvironment)
            assertNotNull(dial.forHost("edge.nodes.example"))
            assertNull(dial.forHost("unrelated.example"))
            fresh.dohEnabled = false
            assertTrue(AndroidConfigBuildEnvironment.scopedDoh(fresh).isEmpty)
        } finally {
            SagerDatabase.proxyDao.deleteByGroup(id)
            groups.deleteById(id)
            SubscriptionConfigStore.delete(id)
        }
    }

    @Test fun yamlEditorChoiceStaysLocalAcrossSnapshotReplacement() = runBlocking(Dispatchers.IO) {
        val groups = SagerDatabase.groupDao
        val id = groups.createGroup(ProxyGroup(name = "Local header fixture", type = GroupType.SUBSCRIPTION,
            subscription = SubscriptionBean().applyDefaultValues()))
        try {
            fun current() = requireNotNull(groups.getById(id))
            val yaml = """
                dns:
                  proxy-server-nameserver: [tcp://resolver.example:8080]
                  nameserver-policy:
                    entry.example: [https://first.example/dns-query, https://second.example/dns-query]
                proxies: [{name: fixture, type: socks5, server: entry.example, port: 1080}]
            """.trimIndent()
            val choice = LocalDnsHeader.inspect(yaml).toEditorText()
            assertTrue(choice.isNotEmpty())
            assertFalse(choice.contains("proxy-server-nameserver"))
            assertEquals(1, RawUpdater.applyEditedSubscriptionConfig(current(), yaml, expectedSnapshotAtMs = 0L,
                localDnsOverride = choice))
            assertEquals(choice, current().dohOverride)

            // Simulate a subsequent download replacing only the persisted subscription source.
            SubscriptionConfigStore.save(id, yaml.replace("tcp://resolver.example:8080", "https://remote.example/dns-query"),
                "test-remote")
            val policy = AndroidConfigBuildEnvironment.scopedDoh(current())
            assertTrue(policy.servers.isEmpty())
            assertEquals(listOf("https://first.example/dns-query", "https://second.example/dns-query"),
                policy.rules["entry.example"])

            val withoutDns = yaml.substringAfter("proxies:").let { "proxies:$it" }
            val revision = requireNotNull(SubscriptionConfigStore.read(id)).updatedAtMs
            assertEquals(1, RawUpdater.applyEditedSubscriptionConfig(current(), withoutDns, expectedSnapshotAtMs = revision,
                localDnsOverride = ""))
            assertEquals("", current().dohOverride)
            assertTrue(AndroidConfigBuildEnvironment.scopedDoh(current()).isEmpty)
        } finally {
            SagerDatabase.proxyDao.deleteByGroup(id)
            groups.deleteById(id)
            SubscriptionConfigStore.delete(id)
        }
    }

    @Test fun displaySwapPreservesInheritanceAndSavedChangesStillAffectRuntime() = runBlocking(Dispatchers.IO) {
        val groups = SagerDatabase.groupDao
        val id = groups.createGroup(ProxyGroup(name = "Display swap fixture", type = GroupType.SUBSCRIPTION,
            subscription = SubscriptionBean().applyDefaultValues()))
        val yaml = """
            proxies: [{name: fixture, type: socks5, server: entry.example, port: 1080}]
            hosts: {entry.example: 192.0.2.1}
        """.trimIndent()
        try {
            fun current() = requireNotNull(groups.getById(id))
            fun bean() = SagerDatabase.proxyDao.getByGroup(id).single().requireBean()
            fun runtime() = GroupDnsManagement.runtimeState(current(), dns = true, hosts = true)
            assertEquals(1, RawUpdater.applyEditedSubscriptionConfig(current(), yaml, expectedSnapshotAtMs = 0L))
            val inherited = runtime()
            assertTrue(GroupDnsManagement.swapHosts(id))
            assertEquals("192.0.2.1", bean().serverAddress)
            assertEquals("entry.example", GroupHostMapping.forBuild(bean()).serverAddress)
            assertNull(current().hostsOverride)
            assertEquals(inherited, runtime())
            assertFalse(GroupDnsManagement.swapHosts(id))
            assertEquals("entry.example", bean().serverAddress)
            assertEquals(inherited, runtime())

            GroupDnsManagement.save(id, null, null, "# same answer\nentry.example: 192.0.2.1")
            assertEquals(inherited, runtime())
            GroupDnsManagement.save(id, null, null, "entry.example: 192.0.2.2")
            val changedHosts = runtime()
            assertNotEquals(inherited, changedHosts)
            GroupDnsManagement.save(id, "https://resolver.example/dns-query", null, null)
            val changedDns = runtime()
            assertNotEquals(changedHosts, changedDns)
            GroupDnsManagement.save(id, null, false, null)
            assertEquals(changedHosts, runtime())
        } finally {
            SagerDatabase.proxyDao.deleteByGroup(id)
            groups.deleteById(id)
            SubscriptionConfigStore.delete(id)
        }
    }

    @Test fun typedDnsAndHostsSurviveManagerSaveAndDaoReload() = runBlocking(Dispatchers.IO) {
        val groups = SagerDatabase.groupDao
        val id = groups.createGroup(ProxyGroup(name = "Manual group resolver fixture"))
        try {
            val dns = """
                proxy-server-nameserver: [tcp://resolver.example:8080]
                proxy-server-nameserver-policy: {'+.video.example': [https://dns1.example/dns-query, https://192.0.2.10/dns-query, https://192.0.2.11/dns-query]}
            """.trimIndent()
            val hosts = "node.example: edge.example\nedge.example: cdn.video.example"
            fun open(group: ProxyGroup) = GroupDnsEditorDraft(group.dohOverride, group.dohOverride.orEmpty(),
                group.dohEnabled, group.hostsOverride, group.hostsOverride.orEmpty())
            val draft = open(requireNotNull(groups.getById(id)))
            draft.doh.edit(dns)
            draft.hosts.edit(hosts)
            GroupDnsManagement.save(id, draft.doh.overrideChange, draft.enabledChange, draft.hosts.overrideChange)

            val saved = requireNotNull(groups.getById(id))
            val reopened = open(saved)
            assertEquals(dns, reopened.doh.text)
            assertEquals(hosts, reopened.hosts.text)
            assertFalse(reopened.hasChanges)
            val policy = AndroidConfigBuildEnvironment.scopedDoh(saved)
            assertEquals(listOf("tcp://resolver.example:8080"), policy.servers)
            assertEquals(listOf("https://dns1.example/dns-query", "https://192.0.2.10/dns-query",
                "https://192.0.2.11/dns-query"), policy.serverRules.getValue("+.video.example"))
            assertEquals("cdn.video.example", GroupHostMapping.dialAddress("node.example",
                AndroidConfigBuildEnvironment.groupHosts(saved)))
        } finally {
            groups.deleteById(id)
        }
    }

    @Test fun saveAndReimportPreserveExplicitChoicesAndClear() = runBlocking(Dispatchers.IO) {
        val groups = SagerDatabase.groupDao
        val id = groups.createGroup(ProxyGroup(name = "DNS save fixture", type = GroupType.SUBSCRIPTION,
            subscription = SubscriptionBean().apply { autoAdoptNodeDns = true }.applyDefaultValues()))
        try {
            fun current() = requireNotNull(groups.getById(id))
            suspend fun reimport(source: String) {
                val revision = SubscriptionConfigStore.read(id)?.updatedAtMs ?: 0L
                assertEquals(1, RawUpdater.applyEditedSubscriptionConfig(current(), source, expectedSnapshotAtMs = revision))
            }
            suspend fun save(draft: GroupDnsEditorDraft) {
                GroupDnsManagement.save(id, draft.doh.overrideChange, draft.enabledChange, draft.hosts.overrideChange)
            }

            val resolver = "https://scoped.example/dns-query"
            val manual = "https://manual.example/dns-query"
            val base = "proxies: [{name: fixture, type: socks5, server: entry.example, port: 1080}]\ndns:\n  enable: true\n"
            val scoped = base + "  nameserver-policy: {entry.example: $resolver}\nhosts: {entry.example: 192.0.2.2}\n"
            val defaultOnly = base + "  nameserver: [https://ordinary.example/dns-query]\n"
            fun runtimePolicy() = AndroidConfigBuildEnvironment.scopedDoh(current())
            reimport(scoped)
            reimport("socks5://entry.example:1080#fixture")
            assertEquals(listOf(resolver), runtimePolicy().rules["entry.example"])
            assertTrue(AndroidConfigBuildEnvironment.unscopedNodeDns(current(), runtimePolicy()).isEmpty())
            assertEquals(listOf("192.0.2.2"), AndroidConfigBuildEnvironment.groupHosts(current())["entry.example"])

            val draft = GroupDnsEditorDraft(null, "", true, null, "")
            val detected = requireNotNull(LocalDnsHeader.inspect(scoped.substringAfter("\n")).localDnsCandidates())
            val preview = detected.privatePolicy.toEditorText()
            assertTrue(draft.doh.autofill(preview))
            assertFalse(draft.hasChanges)
            draft.hosts.edit("entry.example: 192.0.2.1")
            save(draft)
            assertNull(current().dohOverride)
            assertEquals(listOf(resolver), runtimePolicy().rules["entry.example"])

            draft.doh.acceptPreview()
            save(draft)
            assertEquals(preview, current().dohOverride)
            reimport(defaultOnly)
            assertEquals(resolver, current().subscription?.adoptedNodeDns)
            assertNotNull(current().importedDnsYaml)
            assertNotNull(current().importedHostsYaml)
            assertEquals(listOf(resolver), runtimePolicy().rules["entry.example"])
            assertTrue(current().effectiveNodeDnsList().isEmpty())

            val edit = GroupDnsEditorDraft(preview, preview, true, current().hostsOverride, draft.hosts.text)
            edit.doh.edit("\nhttps://invalid.example:65536/private-fixture")
            edit.dohEnabled = false
            val error = runCatching { save(edit) }.exceptionOrNull() as GroupDnsManagement.InvalidDns
            assertEquals(2, error.lineNumber)
            assertEquals(preview, current().dohOverride)
            assertTrue(current().dohEnabled)

            edit.doh.edit(manual)
            edit.dohEnabled = true
            save(edit)
            assertEquals(manual, current().dohOverride)
            val clear = GroupDnsEditorDraft(manual, manual, true, current().hostsOverride, draft.hosts.text)
            clear.doh.clear()
            clear.hosts.clear()
            save(clear)
            reimport(scoped)
            val cleared = current()
            assertEquals("", cleared.dohOverride)
            assertEquals("", cleared.hostsOverride)
            assertTrue(runtimePolicy().isEmpty)
            assertTrue(AndroidConfigBuildEnvironment.unscopedNodeDns(cleared, runtimePolicy()).isEmpty())
            assertTrue(AndroidConfigBuildEnvironment.groupHosts(cleared).isEmpty())
            assertEquals(mapOf("dns" to null, "hosts" to null),
                GroupDnsManagement.yamlOverrides(cleared, SubscriptionConfigStore.read(id)))
        } finally {
            SagerDatabase.proxyDao.deleteByGroup(id)
            groups.deleteById(id)
            SubscriptionConfigStore.delete(id)
        }
    }
}
