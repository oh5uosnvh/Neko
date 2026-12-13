package io.nekohasekai.sagernet.ui

import org.junit.Assert.*
import org.junit.Test

class GroupDnsEditorDraftTest {
    @org.junit.Test
    fun detectedDohIsADraftAndNeverOverwritesAnExplicitValue() {
        val resolver = "https://resolver.example/dns-query"
        val empty = GroupDnsEditorDraft(null, "", false, null, "")
        org.junit.Assert.assertTrue(empty.doh.autofill(resolver))
        org.junit.Assert.assertFalse(empty.hasChanges)
        org.junit.Assert.assertNull(empty.doh.overrideForSave)
        org.junit.Assert.assertFalse(empty.dohEnabled)
        org.junit.Assert.assertFalse(empty.doh.autofill("https://another.example/dns-query"))

        val explicitBlank = GroupDnsEditorDraft("", "", true, null, "")
        org.junit.Assert.assertFalse(explicitBlank.doh.autofill(resolver))
        val explicitlyCleared = GroupDnsEditorDraft(null, "", true, null, "")
        explicitlyCleared.doh.clear()
        org.junit.Assert.assertFalse(explicitlyCleared.doh.autofill(resolver))
        val inherited = GroupDnsEditorDraft(null, resolver, true, null, "")
        org.junit.Assert.assertFalse(inherited.doh.autofill(resolver))
        val typed = GroupDnsEditorDraft(null, "", true, null, "")
        typed.doh.edit(" ")
        org.junit.Assert.assertFalse(typed.doh.autofill(resolver))
    }

    @Test fun selectingAnUnchangedPreviewMakesItExplicitAndClearPersistsEmpty() {
        val draft = GroupDnsEditorDraft(null, "", true, null, "")
        assertTrue(draft.doh.autofill(resolver))
        draft.hosts.edit(mapping)
        assertNull(draft.doh.overrideChange)
        assertEquals(mapping, draft.hosts.overrideChange)
        draft.doh.select(resolver, setOf(resolver))
        assertEquals(resolver, draft.doh.overrideChange)
        draft.doh.clear()
        assertTrue(draft.hasChanges)
        assertEquals("", draft.doh.overrideChange)
        assertNull(draft.enabledChange)
    }

    @Test fun typedChangesEnableSaveAndRevertingDisablesIt() {
        val draft = inherited()
        draft.doh.edit(" $resolver\n")
        assertFalse(draft.hasChanges)
        draft.doh.edit("https://manual.example/dns-query")
        assertTrue(draft.hasChanges)
        assertEquals("https://manual.example/dns-query", draft.doh.overrideChange)
        assertNull(draft.hosts.overrideChange)
        draft.doh.edit("")
        assertEquals("", draft.doh.overrideChange)
        draft.doh.edit(resolver)
        assertFalse(draft.hasChanges)
    }
    private val resolver = "https://dns.example/dns-query"
    private val mapping = "node.example: 192.0.2.1"
    private fun inherited() = GroupDnsEditorDraft(null, resolver, true, null, mapping)

    @Test fun independentEditsAndDohTogglePreserveUntouchedInheritance() {
        val draft = inherited()
        assertFalse(draft.hasChanges)
        draft.dohEnabled = false
        assertTrue(draft.hasChanges)
        assertNull(draft.doh.overrideForSave)
        assertNull(draft.hosts.overrideForSave)
        draft.hosts.edit("node.example: 192.0.2.2")
        assertNull(draft.doh.overrideForSave)
        assertEquals("node.example: 192.0.2.2", draft.hosts.overrideForSave)
        draft.hosts.edit(mapping)
        draft.dohEnabled = true
        assertFalse(draft.hasChanges)
    }

    @Test fun explicitClearAndSelectionCanReplaceAnInheritedValue() {
        val draft = GroupDnsEditorDraft(null, "", true, null, mapping)
        draft.doh.clear()
        assertTrue(draft.hasChanges)
        assertEquals("", draft.doh.overrideForSave)
        draft.hosts.select(mapping, setOf("node.example"))
        assertEquals(mapping, draft.hosts.overrideForSave)
        assertEquals(setOf("node.example"), draft.hosts.lastSelection)
        draft.hosts.edit("other.example: 192.0.2.3")
        assertNull(draft.hosts.lastSelection)
    }

    @Test fun hostSwapRebaselinesOnlyHostsUsingThePersistedText() {
        val draft = inherited()
        val endpoints = "$resolver\nhttps://mirror.example/dns-query"
        draft.doh.edit(endpoints)
        draft.hosts.edit(" $mapping\n")
        draft.hosts.markSaved(mapping)
        assertEquals(mapping, draft.hosts.text)
        assertEquals(mapping, draft.hosts.overrideForSave)
        assertFalse(draft.hosts.changed)
        assertTrue(draft.hasChanges)
        assertEquals(endpoints, draft.doh.overrideForSave)
    }

    @Test fun defaultsNeverRecheckExplicitlyClearedOrEditedDoh() {
        val draft = inherited()
        assertTrue(draft.doh.shouldDefaultPolicies)
        draft.doh.select("", emptySet())
        assertFalse(draft.doh.shouldDefaultPolicies)
        draft.doh.edit(resolver)
        assertFalse(draft.doh.shouldDefaultPolicies)
        assertNull(draft.doh.overrideForSave)
        assertFalse(GroupDnsEditorDraft("", "", true, null, "").doh.shouldDefaultPolicies)
    }
}
