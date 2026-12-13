package io.nekohasekai.sagernet.ui

import io.nekohasekai.sagernet.group.SubscriptionEditorFormat
import io.nekohasekai.sagernet.group.SubscriptionEditorFormat.Format
import io.nekohasekai.sagernet.group.SubscriptionConfigFileStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LinkEditorDnsTest {
    @get:Rule val temp = TemporaryFolder()
    private val endpoint = "tcp://resolver.example.test:5353"
    private val links = "anytls://test@node.example.test:443#proxies-dns\n"
    private val fragment = "dns: {nameserver-policy: {node.example.test: '$endpoint'}}\n" +
        "hosts: {node.example.test: '192.0.2.1'}\n"

    @Test fun linksInspectOnlyRetainedSettingsAndYamlUsesOnlyVisibleText() {
        val full = fragment + "proxies: [{server: node.example.test}]\n"
        for (context in listOf(fragment, full)) {
            val source = requireNotNull(LocalGroupDnsSource.forEditor(Format.LINKS, context) { error("read node URIs") })
            assertEquals(listOf(endpoint), source.dnsCandidates(listOf("node.example.test"))?.privatePolicy?.rules?.get("node.example.test"))
            assertEquals(listOf("192.0.2.1"), source.sidebands.hostsProjection()["node.example.test"])
        }
        assertNull(LocalGroupDnsSource.forEditor(Format.LINKS, null) { error("read node URIs") })
        assertNull(LocalGroupDnsSource.forEditor(Format.YAML, full) { links })
        assertNull(LocalGroupDnsSource.forEditor(Format.JSON, full) { error("read JSON") })
        assertNull(LocalGroupDnsSource.parse(fragment)) // Not an eligible standalone Clash source.
    }

    @Test fun convertedLinkSidecarRestoresDohAndHostsIntoTheirOwnEditorFields() = runBlocking {
        val sourceYaml = "proxies: [{type: anytls, name: Node, server: node.example.test, port: 443, password: test}]\n" +
            "dns: {nameserver-policy: {node.example.test: ['$endpoint']}}\n" +
            "hosts: {node.example.test: '192.0.2.44'}\n"
        val linksDraft = SubscriptionEditorFormat.convert(SubscriptionEditorFormat.open(sourceYaml)) {
            error("YAML to links conversion does not need a template")
        }
        assertEquals(Format.LINKS, linksDraft.format)
        val stored = SubscriptionConfigFileStore(temp.newFolder("roundtrip"))
        stored.save(1L, linksDraft.text, "test", editorYaml = linksDraft.yamlContext)
        val reopened = SubscriptionEditorFormat.open(
            requireNotNull(stored.read(1L)).content, requireNotNull(stored.read(1L)).editorYaml,
        )
        val source = requireNotNull(LocalGroupDnsSource.forEditor(reopened.format, reopened.yamlContext) {
            error("Links editor must not parse node URIs as YAML")
        })
        val doh = requireNotNull(source.matchingDnsPolicy { listOf("node.example.test") })
            .privatePolicy.toEditorText()
        val hosts = source.sidebands.hostsProjection()
        assertTrue(doh.contains(endpoint))
        assertEquals(listOf("192.0.2.44"), hosts["node.example.test"])
        assertTrue(GroupDnsEditorDraft(null, doh, true, null,
            "node.example.test: 192.0.2.44").doh.text.contains(endpoint))
    }

    @Test fun manualSettingsRoundTripOffScreenAndClearDoesNotTouchLinks() = runBlocking {
        val blank = SubscriptionEditorFormat.open(links)
        val edited = blank.copy(text = links.replace("#proxies-dns", "#unsaved"))
        val form = GroupDnsEditorDraft(null, "", true, null, "")
        form.doh.edit(endpoint)
        form.hosts.edit("node.example.test: 192.0.2.1")
        val settings = io.nekohasekai.sagernet.group.GroupYamlSidebands.Empty
            .yamlOverrides(form.doh.overrideChange, form.hosts.overrideChange)
        val saved = SubscriptionEditorFormat.prepare(SubscriptionEditorFormat.overlay(edited, settings))
        assertEquals(edited.text, saved.text)
        assertTrue(GroupConfigSource.isDnsFragment(requireNotNull(saved.yamlContext)))
        val store = SubscriptionConfigFileStore(temp.newFolder())
        store.save(1L, saved.text, "test", editorYaml = saved.yamlContext)
        val snapshot = requireNotNull(store.read(1L))
        val reopened = SubscriptionEditorFormat.open(snapshot.content, snapshot.editorYaml)
        assertEquals(saved, reopened)
        val source = requireNotNull(LocalGroupDnsSource.forEditor(reopened.format, reopened.yamlContext) { error("read URIs") })
        assertEquals(listOf(endpoint), source.sidebands.dns?.get("proxy-server-nameserver"))
        assertEquals(listOf("192.0.2.1"), source.sidebands.hostsProjection()["node.example.test"])
        val persisted = GroupDnsEditorDraft(endpoint, endpoint, true, form.hosts.text, form.hosts.text)
        persisted.doh.clear()
        persisted.hosts.clear()
        val masks = source.sidebands.yamlOverrides(persisted.doh.overrideChange, persisted.hosts.overrideChange)
        assertEquals(edited, SubscriptionEditorFormat.prepare(SubscriptionEditorFormat.overlay(reopened, masks)))
    }
}
