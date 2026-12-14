package io.nekohasekai.sagernet.group

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SubscriptionConfigStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun roundTripsExactSourceAndRollsBackWithoutDeletingImportedHosts() {
        val store = SubscriptionConfigFileStore(tempFolder.newFolder("formats"))
        val yaml = "\uFEFF# café\r\nproxies: []\r\n\r\n"
        val json = "{ \"outbounds\": [] }\r\n  "
        val links = "socks5://proxy.example:1080#sample\n"
        store.save(9, yaml, "imported", 12, listOf(5, 2))
        store.saveImportedHosts(9, "hosts: {}\n")
        val old = store.read(9)!!
        assertEquals(yaml, old.content)
        store.save(9, json, "test-client", 13)
        assertEquals(json, store.read(9)?.content)
        store.save(9, links, SubscriptionConfigFileStore.LOCAL_EDIT_USER_AGENT, 14)
        assertEquals(links, store.read(9)?.content)
        store.restore(9, old)
        val recovered = store.read(9)!!
        assertEquals(yaml, recovered.content)
        assertEquals(12L, recovered.updatedAtMs)
        assertEquals("imported", recovered.userAgent)
        assertEquals(listOf(5L, 2L), recovered.ownedProfileIds)
        store.restore(9, null)
        assertNull(store.read(9))
        assertEquals("hosts: {}\n", store.readImportedHosts(9))
        store.delete(9)
        assertNull(store.readImportedHosts(9))
    }

    @Test fun discoveryCountsEachCommittedGroupOnceRegardlessOfImportTransport() {
        val store = SubscriptionConfigFileStore(tempFolder.newFolder("discovery"))
        val nodes = listOf("entry.example")
        val basic = "proxies: [{type: socks5, server: entry.example, port: 1080}]\n"
        val full = "dns: {enable: true, nameserver-policy: {entry.example: 'https://private.example/dns-query'}}\n" +
            basic + "hosts: {entry.example: 192.0.2.1}\n"
        store.save(1, full, SubscriptionConfigStore.IMPORT_USER_AGENT, ownedProfileIds = listOf(1L))
        store.save(2, full, "synthetic-http-client") // same YAML body, distinct subscription group
        store.save(3, basic + "hosts: {unrelated.example: 192.0.2.3}", "synthetic-http-client")
        store.save(4, basic, "synthetic-http-client")
        val suggestOnly = "dns: {enable: true, nameserver-policy: {review.example: 'https://review.example/dns-query'}}\n" + basic
        store.save(5, suggestOnly, "synthetic-http-client")
        assertTrue(ClashDnsCandidates.snapshotPolicy(suggestOnly, nodes).preferred)
        assertTrue(ClashDnsCandidates.snapshotPolicy(suggestOnly, nodes).auto.isEmpty())
        val detected = (1L..5L).filter { id -> !LocalDnsHeader.active(null, store.read(id), null).isEmpty }
        assertEquals(listOf(1L, 2L, 5L), detected)
    }

    @Test fun localSaveAndRemoteSnapshotEachSupplyOnlyTheirActiveDnsView() {
        val store = SubscriptionConfigFileStore(tempFolder.newFolder("dns-generations"))
        val links = "socks5://entry.example:1080#fixture"
        val localEndpoint = "tcp://192.0.2.53"
        val remoteEndpoint = "https://dns.google/dns-query"
        fun yaml(endpoint: String) = "dns: {nameserver-policy: {entry.example: '$endpoint'}}\nproxies: []\n"
        val legacy = "nameserver-policy: {entry.example: ['tcp://192.0.2.99']}"
        store.save(1, links, SubscriptionConfigFileStore.LOCAL_EDIT_USER_AGENT, editorYaml = yaml(localEndpoint))
        val saved = requireNotNull(store.read(1))
        assertEquals(links, saved.content)
        assertEquals(yaml(localEndpoint), saved.editorYaml)
        assertEquals(listOf(localEndpoint), LocalDnsHeader.active(null, saved, legacy).rules["entry.example"].orEmpty())

        store.save(1, yaml(remoteEndpoint), "synthetic-http-client")
        val refreshed = requireNotNull(store.read(1))
        assertFalse(store.isLocalEdit(1))
        assertNull(refreshed.editorYaml)
        assertEquals(listOf(remoteEndpoint), LocalDnsHeader.active(null, refreshed, legacy).rules["entry.example"].orEmpty())
        assertTrue(LocalDnsHeader.active(GroupDnsPolicy.Empty, refreshed, legacy).isEmpty)
        assertEquals(listOf(localEndpoint), LocalDnsHeader.active(LocalDnsHeader.inspect(yaml(localEndpoint)), refreshed, legacy).rules["entry.example"].orEmpty())

        store.save(1, links, "synthetic-http-client")
        assertTrue(LocalDnsHeader.active(null, store.read(1), legacy).isEmpty)
        assertEquals(listOf("tcp://192.0.2.99"), LocalDnsHeader.active(null, null, legacy).rules["entry.example"].orEmpty())
        store.restore(1, saved)
        assertTrue(store.isLocalEdit(1))
        assertEquals(listOf(localEndpoint), LocalDnsHeader.active(null, store.read(1), legacy).rules["entry.example"].orEmpty())
    }

    @Test
    fun legacyLocallyEditedSnapshotsDoNotInventOriginalYamlProvenance() {
        val directory = tempFolder.newFolder("legacy-yaml-edit")
        directory.resolve("group_11.conf").writeText("proxies: []\n")
        directory.resolve("group_11.meta.json").writeText("userAgent=local-edit\n")
        assertNull(SubscriptionConfigFileStore(directory).read(11)?.rawYamlForExport())
    }

    @Test
    fun readsAndReplacesLegacySnapshot() {
        val directory = tempFolder.newFolder("legacy")
        directory.resolve("group_7.conf").writeText("legacy\r\n")
        directory.resolve("group_7.meta.json").writeText("userAgent=clash-meta\nupdatedAtMs=15\n")
        val store = SubscriptionConfigFileStore(directory)
        assertEquals("legacy\r\n", store.read(7)?.content)
        assertEquals("clash-meta", store.read(7)?.userAgent)
        assertEquals(15L, store.read(7)?.updatedAtMs)
        store.save(7, "new\n", "local-edit")
        assertEquals("new\n", store.read(7)?.content)
        assertTrue(store.isLocalEdit(7))
    }

    @Test
    fun absentSourceIsDifferentFromCorruptOrIncompleteSource() {
        val directory = tempFolder.newFolder("absent")
        val store = SubscriptionConfigFileStore(directory)
        store.saveImportedHosts(1, "hosts: {}")
        assertFalse(store.hasSourceFiles(1))
        directory.resolve("group_1.meta.json").writeText("userAgent=legacy")
        assertNull(store.read(1))
        assertTrue(store.hasSourceFiles(1))
        directory.resolve("group_2.snapshot").writeText("corrupt")
        assertNull(store.read(2))
        assertTrue(store.hasSourceFiles(2))
    }

    @Test
    fun newWritesAdvanceTheRevisionEvenIfTheClockIsBehind() {
        val store = SubscriptionConfigFileStore(tempFolder.newFolder("revision"))
        val future = System.currentTimeMillis() + 60_000
        store.save(1, "first", "imported", future)
        store.save(1, "second", "local-edit")
        assertEquals(future + 1L, store.read(1)?.updatedAtMs)
        store.save(1, "third", "local-edit")
        assertEquals(future + 2L, store.read(1)?.updatedAtMs)
    }

    @Test
    fun savesReadsAndDeletesSubscriptionConfigAtomically() {
        val store = SubscriptionConfigFileStore(tempFolder.newFolder("sub_configs"))
        val sampleYaml = """
            dns:
              enable: true
              proxy-server-nameserver:
                - https://private.doh.example/dns-query#DIRECT
            proxies:
              - { name: HK-01, type: anytls, server: entry.example, port: 443 }
        """.trimIndent()

        store.save(groupId = 7L, content = sampleYaml, userAgent = "FlClash/v0.9.4", updatedAtMs = 1700000000000L)
        assertTrue(store.exists(7L))
        assertTrue(!store.isLocalEdit(7L))

        val loaded = store.read(7L)
        assertNotNull(loaded)
        assertEquals(sampleYaml, loaded!!.content)
        assertEquals("FlClash/v0.9.4", loaded.userAgent)
        assertEquals(1700000000000L, loaded.updatedAtMs)

        store.save(groupId = 7L, content = sampleYaml, userAgent = SubscriptionConfigFileStore.LOCAL_EDIT_USER_AGENT)
        assertTrue(store.isLocalEdit(7L))

        store.save(groupId = 8L, content = sampleYaml, userAgent = "clash-meta")
        store.deleteAll()
        assertNull(store.read(7L))
        assertNull(store.read(8L))
    }

    @Test
    fun locatesAndExtractsDnsSnippetAcrossYamlAndSurgeFormats() {
        val yaml = """
            mixed-port: 7890
            dns:
              enable: true
              proxy-server-nameserver:
                - https://private-doh.example/dns-query
            proxies:
              - { name: HK, type: ss, server: 1.2.3.4, port: 8388 }
        """.trimIndent()

        assertTrue(SubscriptionConfigStore.findDnsSectionOffset(yaml) > 0)
        val snippet = SubscriptionConfigStore.extractDnsSectionSnippet(yaml)
        assertNotNull(snippet)
        assertTrue(snippet!!.contains("proxy-server-nameserver"))
        assertTrue(!snippet.contains("proxies:"))
        val compactJson = "\uFEFF{\"note\":\"😀\",\"dns\":{\"servers\":[]},\"outbounds\":[]}"
        assertEquals(compactJson.indexOf("\"dns\""), SubscriptionConfigStore.findDnsSectionOffset(compactJson))
        assertEquals("\"dns\":{\"servers\":[]}", SubscriptionConfigStore.extractDnsSectionSnippet(compactJson))
        assertEquals("doh-server = example.invalid", SubscriptionConfigStore.extractDnsSectionSnippet(
            "[General]\r\ndoh-server = example.invalid\r\n[Proxy]\r\n",
        ))
    }

}
