package io.nekohasekai.sagernet.group

import org.junit.Assert.assertArrayEquals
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
    fun onlyActualYamlQualifiesAndClassificationLeavesEveryByteIntact() {
        val source = "\uFEFF# keep me  \r\n---\r\nproxies:\r\n  - {name: '测试🙂', type: socks5, server: node.example, port: 1080}\r\n# no final newline"
        assertArrayEquals(source.encodeToByteArray(), OriginalYamlSource.find(source)?.encodeToByteArray())
        assertEquals("{proxies: []}", OriginalYamlSource.find("{proxies: []}"))
        for (notYaml in listOf(
            "", "socks5://node.example:1080#sample", "c29ja3M1Oi8vbm9kZS5leGFtcGxlOjEwODA=",
            "{\"proxies\":[]}", "{\"outbounds\":[]}", "proxies: [", "proxies: null", "dns: {}",
            "[Interface]\nPrivateKey = sample", "# proxies: []\n<not-yaml>",
        )) assertNull(notYaml, OriginalYamlSource.find(notYaml))
    }

    @Test
    fun originalIsIndependentOfEditsAndRollsBackWithSnapshotButNotAcrossAFeedChange() {
        val store = SubscriptionConfigFileStore(tempFolder.newFolder())
        val original = "\uFEFF# original\r\nproxies: []\r\n"
        val links = "socks5://node.example:1080#edited"
        val generatedView = "# working view\nproxies: []\n"
        store.save(1, original, "test-client", originalYaml = OriginalYamlSource.find(original))
        val remote = checkNotNull(store.read(1))
        assertEquals(original, remote.originalYaml)
        store.save(1, links, SubscriptionConfigFileStore.LOCAL_EDIT_USER_AGENT,
            editorYaml = generatedView, originalYaml = remote.originalYaml)
        val edited = checkNotNull(store.read(1))
        assertEquals(generatedView, edited.configurationText)
        assertArrayEquals(original.encodeToByteArray(), edited.originalYaml?.encodeToByteArray())
        store.save(1, links, "test-client", originalYaml = OriginalYamlSource.find(links))
        assertNull(store.read(1)?.originalYaml)
        store.restore(1, edited)
        assertEquals(original, store.read(1)?.originalYaml)
        assertEquals(edited.updatedAtMs, store.read(1)?.updatedAtMs)
        store.save(2, generatedView, SubscriptionConfigFileStore.LOCAL_EDIT_USER_AGENT)
        store.save(3, original, SubscriptionConfigStore.IMPORT_USER_AGENT) // Clipboard has no file provenance.
        assertNull(store.read(2)?.originalYaml)
        assertNull(store.read(3)?.originalYaml)
        store.delete(1)
        assertNull(store.read(1))
    }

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
    fun legacySnapshotsExposeOnlyRecognizableSubscriptionYaml() {
        val directory = tempFolder.newFolder("legacy-yaml")
        val yaml = "\uFEFF# keep\r\nproxies: []\r\n"
        val store = SubscriptionConfigFileStore(directory)
        for ((index, userAgent) in listOf("clash-meta", "content-uri", "imported", "local-edit", "").withIndex()) {
            val id = index + 1L
            directory.resolve("group_$id.conf").writeText(yaml)
            directory.resolve("group_$id.meta.json").writeText("userAgent=$userAgent\nupdatedAtMs=15\n")
            val snapshot = checkNotNull(store.read(id))
            assertEquals(yaml, snapshot.content)
            assertEquals(yaml.takeIf { index < 2 }, snapshot.originalYaml)
            store.restore(id, snapshot)
            assertEquals(snapshot.originalYaml, store.read(id)?.originalYaml)
        }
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
