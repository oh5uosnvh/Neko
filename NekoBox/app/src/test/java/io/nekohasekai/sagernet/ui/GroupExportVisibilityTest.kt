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

    @Test fun ordinarySnapshotSurvivesDatabaseReorderingAndRechecksVisibility() {
        val selection = GroupExportSelection(10, null, setOf(9L), true, listOf("advert"), longArrayOf(2, 5, 6, 9, 1, 8))
        val reordered = storedOrder.reversed()
        val result = selection.rows(
            byGroup = { error("snapshot must not reload group order") },
            byIds = { ids -> reordered.filter { it.id in ids } },
            idOf = Row::id,
        ) { selection.includes(it.id, it.owner, it.status) { it.name } }
        assertEquals(listOf(2L, 5L), result.map(Row::id))
    }

    @Test fun searchSnapshotTakesPrecedenceOverOrdinarySnapshot() {
        val selection = GroupExportSelection(10, longArrayOf(5, 2), emptySet(), false, emptyList(), longArrayOf(2, 5))
        val result = selection.rows({ error("unexpected group read") }, { ids -> storedOrder.filter { it.id in ids } }, Row::id) { true }
        assertEquals(listOf(5L, 2L), result.map(Row::id))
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

    @Test fun linkExportsUseSelectionAndYamlExportsTheSource() {
        val root = generateSequence(File(System.getProperty("user.dir"))) { it.parentFile }
            .flatMap { sequenceOf(it, File(it, "app"), File(it, "NekoBox/app")) }
            .map { File(it, "src/main/java/io/nekohasekai/sagernet/ui") }
            .first { File(it, "ConfigurationGroupActions.kt").isFile }
        val fragment = File(root, "ConfigurationFragment.kt").readText()
        val menu = fragment.substringAfter("private fun showTabGroupMenu(").substringBefore("fun dp(")
        assertTrue(menu.contains("source?.exportMatches(group.id, query, global)"))
        assertTrue(menu.contains("GroupExportSelection(group.id, matches, hiddenIds, hideFailed, blocked, ordered)"))
        for (format in listOf("toClipboard", "toFile")) {
            assertTrue(fragment.contains("export { groupActions.$format(group.displayName(), it) }"))
        }
        assertTrue(menu.contains("R.id.action_quick_export_yaml -> groupActions.toYaml(group.displayName(), group.id)"))
        val actions = File(root, "ConfigurationGroupActions.kt").readText()
        val yaml = actions.substringAfter("private suspend fun originalYaml(").substringBefore("fun toClipboard(")
        assertTrue(yaml.contains("SubscriptionConfigStore.read(groupId)?.content?.let(GroupConfigSource::storedYaml)"))
        assertFalse(actions.contains("GroupYamlExport"))
        assertFalse(actions.contains("Kind.CONFIG"))
        assertTrue(fragment.contains("groupActions.hasOriginalYaml(group.id)"))
        assertTrue(fragment.contains("popup.setItemVisible(R.id.action_quick_export_yaml, true)"))
        assertTrue(actions.contains("openDocument(name, ExportFormat.LINKS, selection)"))
        assertTrue(actions.contains("profiles(pending.selection)"))
        assertTrue(actions.contains("originalYaml(pending.selection.groupId)"))
        assertTrue(actions.contains("selection.searchMatches != null || selection.orderedIds != null"))
        assertTrue(actions.contains("BuiltInTemplates.orderedIds(rows.map"))
        assertTrue(actions.contains("NodeCardOrderStore.awaitPending()"))
        val groups = File(root, "GroupFragment.kt").readText()
        val groupExport = groups.substringAfter("private suspend fun groupExport(").substringBefore("private val exportProfiles")
        assertTrue(groupExport.contains("NodeCardOrderStore.awaitPending()"))
        assertTrue(groupExport.contains("orderedGroupExportRows(context, group, visible)"))
        assertTrue(groupExport.contains("frozenOrder.asSequence().mapNotNull(byId::get).toList()"))
    }
}
