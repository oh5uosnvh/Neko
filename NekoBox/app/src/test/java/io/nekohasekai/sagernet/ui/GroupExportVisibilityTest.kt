package io.nekohasekai.sagernet.ui

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupExportVisibilityTest {
    private data class Row(val id: Long, val owner: Long, val status: Int, val name: String)

    private val storedOrder = listOf(
        Row(5, 10, 1, "Zulu"), Row(4, 10, 2, "Failed"), Row(8, 10, 3, "Timed out"),
        Row(6, 10, 1, "AdVeRt notice"), Row(2, 10, 0, "Alpha"), Row(1, 20, 1, "Another group"),
        Row(9, 10, 1, "Pending deletion"),
    )

    private fun select(
        matches: LongArray? = null, hideFailed: Boolean = true,
        blocked: List<String> = NodeNameSearch.keywords("# comment\n Advert，别名"),
        pending: Set<Long> = setOf(9L),
    ): List<Long> {
        val scope = GroupExportSelection(10, matches, pending, hideFailed, blocked)
        return scope.rows(
            byGroup = { id -> assertEquals(10L, id); storedOrder },
            byIds = { ids -> storedOrder.filter { it.id in ids } },
            idOf = Row::id,
        ) { scope.includes(it.id, it.owner, it.status) { it.name } }.map(Row::id)
    }

    @Test fun ordinaryExportKeepsStoredOrderAndExcludesHiddenRows() {
        assertEquals(listOf(5L, 2L), select())
        assertEquals(listOf(5L, 4L, 8L, 6L, 2L, 9L), select(hideFailed = false, blocked = emptyList(), pending = emptySet()))
        assertEquals(listOf(5L, 6L, 2L), select(blocked = emptyList()))
        assertEquals(listOf(5L, 4L, 8L, 2L), select(hideFailed = false))
    }

    @Test fun searchExportKeepsResultOrderAndRechecksGroupAndVisibility() {
        assertEquals(listOf(2L, 5L), select(longArrayOf(2, 1, 6, 8, 9, 4, 999, 5)))
        assertTrue(select(longArrayOf()).isEmpty())
        assertTrue(select(longArrayOf(1, 6, 8, 9, 4)).isEmpty())
    }

    @Test fun searchHydrationIsBoundedAndRestoresOrderAcrossChunks() {
        val ids = (500L downTo 1L).toList()
        val selection = GroupExportSelection(10, ids.toLongArray(), emptySet(), false, emptyList())
        val loaded = selection.rows(byGroup = { error("search must not read all rows") }, byIds = {
            assertTrue(it.size <= 128)
            it.reversed()
        }, idOf = { it }) { true }
        assertEquals(ids, loaded)
    }

    @Test fun linkExportsUseVisibleRowsButYamlUsesOnlyOriginalSource() {
        val root = generateSequence(File(System.getProperty("user.dir"))) { it.parentFile }
            .flatMap { sequenceOf(it, File(it, "app"), File(it, "NekoBox/app")) }
            .map { File(it, "src/main/java/io/nekohasekai/sagernet/ui") }
            .first { File(it, "ConfigurationGroupActions.kt").isFile }
        val fragment = File(root, "ConfigurationFragment.kt").readText()
        val menu = fragment.substringAfter("private fun showTabGroupMenu(").substringBefore("fun dp(")
        assertTrue(menu.contains("source?.exportMatches(group.id, query, global)"))
        assertTrue(menu.contains("GroupExportSelection(group.id, matches, hiddenIds, hideFailed, blocked)"))
        for (format in listOf("toClipboard", "toFile")) {
            assertTrue(fragment.contains("export { groupActions.$format(group.displayName(), it) }"))
        }
        val actions = File(root, "ConfigurationGroupActions.kt").readText()
        assertTrue(menu.contains("menu.findItem(R.id.action_quick_export_yaml).isVisible = yamlRevision != null"))
        assertTrue(menu.contains("it.originalYaml != null"))
        assertTrue(menu.contains("groupActions.toOriginalYaml(group.displayName(), group.id, revision)"))
        assertTrue(actions.contains("openLinkDocument(name, selection)"))
        assertTrue(actions.contains("profiles(pending.selection)"))
        assertTrue(actions.contains("stored?.takeIf { it.updatedAtMs == pending.revision }?.originalYaml"))
        assertTrue(actions.contains("writeDocument(uri) { it.write(original) }"))
        assertFalse(actions.contains("GroupYamlExport"))
        assertFalse(actions.contains("yamlOverrides"))

        val groups = File(root, "GroupFragment.kt").readText()
        assertTrue(groups.contains("CreateDocument(\"text/plain\")"))
        assertFalse(groups.contains("GroupYamlExport"))
        assertFalse(groups.contains("toOriginalYaml"))
        val editor = File(root, "SubscriptionConfigActivity.kt").readText()
        assertFalse(editor.contains("action_config_convert"))
        assertFalse(editor.contains("SubscriptionEditorFormat.convert("))
    }
}
