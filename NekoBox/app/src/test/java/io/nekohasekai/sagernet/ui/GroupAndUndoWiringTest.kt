package io.nekohasekai.sagernet.ui

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupAndUndoWiringTest {
    private val app = generateSequence(File(System.getProperty("user.dir"))) { it.parentFile }
        .flatMap { sequenceOf(it, File(it, "app"), File(it, "NekoBox/app")) }
        .first { File(it, "src/main/res/layout/layout_group.xml").isFile }

    private fun source(path: String) = File(app, "src/main/java/io/nekohasekai/sagernet/$path.kt").readText()

    @Test fun pickerOpensAtCurrentGroupBeforeTheFirstFrame() {
        val controller = source("ui/TopBarController")
        val show = controller.substringAfter("private inner class PickerSession").substringAfter("fun show()")
        val selected = show.indexOf("adapter.ids.indexOf(selectedItemGroupId())")
        val position = show.indexOf("layout.scrollToPositionWithOffset(position, 0)")
        assertTrue(selected >= 0 && position > selected && position < show.indexOf("popup.showAsDropDown("))
        assertFalse(controller.contains("pickerViewport"))
    }

    @Test fun groupSnapshotIsPublishedOnlyByTheAttachedAdapter() {
        val fragment = source("ui/GroupFragment")
        val setup = fragment.substringAfter("override fun onViewCreated(").substringBefore("touchHelper = ItemTouchHelper(")
        assertTrue(setup.indexOf("groupListView.adapter = groupAdapter") in 0 until setup.indexOf("adapter.reload()"))
        val reload = fragment.substringAfter("suspend fun reload()").substringBefore("override fun onCreateViewHolder")
        assertTrue(reload.contains("groupListView.adapter !== this@GroupAdapter"))
        assertTrue(reload.indexOf("snapshot = groups") in 0 until reload.indexOf("updateDisplayedGroups()"))
        val projection = fragment.substringAfter("private fun applyRows(").substringBefore("override fun onCreateViewHolder")
        assertTrue(projection.indexOf("rows = next") in 0 until projection.indexOf("diff.dispatchUpdatesTo(this)"))
        assertFalse(projection.contains("notifyDataSetChanged()"))
    }

    @Test fun deletionHistoryIsGoneAndLiveUndoStillUsesTheBatchId() {
        for (menu in listOf("add_profile_menu", "add_route_menu", "add_group_menu")) {
            assertFalse(File(app, "src/main/res/menu/$menu.xml").readText().contains("recover_deleted"))
        }
        val snackbar = source("widget/DurableUndoSnackbar")
        assertFalse(snackbar.contains("offerLatest"))
        assertTrue(snackbar.contains("DurableDeleteManager.undo(batch.id)"))
    }

    @Test fun configurationStagesEveryNodeDeletionBeforeCommitAndIgnoresReplacedSnackbars() {
        val fragment = source("ui/ConfigurationFragment")
        val stage = fragment.substringAfter("private suspend fun stageNodeDeletion(")
            .substringBefore("private fun refreshStagedNodeDeletion()")
        assertTrue(stage.contains("DurableDeleteManager.previewNodeDeletion("))
        assertTrue(stage.contains("pendingNodeDeletion.undo()"))
        assertTrue(stage.contains("if (nodeUndo !== transientBottomBar) return"))
        assertTrue(stage.indexOf("settleNodeUndo()") in 0 until stage.indexOf("pendingNodeDeletion.stage(fresh)"))
        val dismissed = stage.substringAfter("override fun onDismissed(").substringBefore("nodeUndo = bar")
        assertTrue(dismissed.contains("commitNodeDeletion()"))
        assertFalse(dismissed.contains("pendingNodeDeletion.undo()"))
        assertFalse(fragment.contains("ProfileManager.deleteProfilesUndoable("))
        assertFalse(fragment.contains("ProfileManager.applyCleanup("))
        val database = source("database/DurableDeleteManager")
        val preview = database.substringAfter("internal suspend fun previewNodeDeletion(")
            .substringBefore("internal suspend fun commitNodeDeletion(")
        assertFalse(preview.contains("store.removeNodes("))
        assertTrue(fragment.contains("ids.filterNot { it in hidden }"))
    }

    @Test fun confirmedTabClearStagesAllNodesThroughTheSameAnimatedUndo() {
        val actions = source("ui/ConfigurationGroupActions")
        val clear = actions.substringAfter("fun clear(group:").substringBefore("fun delete(group:")
        assertTrue(clear.contains("setPositiveButton(R.string.yes) { _, _ -> host.stageGroupClear(group.id) }"))
        val fragment = source("ui/ConfigurationFragment")
        val staging = fragment.substringAfter("internal fun stageGroupClear(").substringBefore("private suspend fun stageNodeDeletion(")
        assertTrue(staging.contains("getIdsByGroup(groupId)"))
        assertTrue(staging.contains("stageNodeDeletion(ids, groupId, review = review)"))
        assertTrue(fragment.contains("membership.removals.asReversed().forEach { notifyItemRangeRemoved("))
        assertTrue(fragment.contains("membership.insertions.forEach { notifyItemRangeInserted("))
    }

    @Test fun routeToolbarOpensEditorDirectlyAndKeepsOnlyStandardActions() {
        fun resource(path: String) = File(app, "src/main/res/$path.xml").readText()
        val ids = Regex("android:id=\"@\\+id/(\\w+)\"")
            .findAll(resource("menu/add_route_menu")).map { it.groupValues[1] }.toList()
        assertEquals(listOf("action_new_route", "action_reset_route", "action_manage_assets"), ids)
        assertFalse(resource("xml/route_preferences").contains("routeRuleUrl"))
        assertFalse(resource("xml/global_preferences").contains("showBottomBar"))
        assertTrue(source("ui/MainActivity").contains("vpnControlBar.isVisible = fragment is ConfigurationFragment"))
    }
}
