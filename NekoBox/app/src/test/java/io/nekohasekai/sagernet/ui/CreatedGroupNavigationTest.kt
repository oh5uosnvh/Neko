package io.nekohasekai.sagernet.ui

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class CreatedGroupNavigationTest {
    private val ui = generateSequence(File(System.getProperty("user.dir"))) { it.parentFile }
        .flatMap { sequenceOf(File(it, "app"), File(it, "NekoBox/app")) }
        .map { File(it, "src/main/java/io/nekohasekai/sagernet/ui") }
        .first { File(it, "ConfigurationFragment.kt").isFile }

    @Test fun hotPagerWaitsForTheNewIdAndIgnoresAutomaticCallbacksUntilCentered() {
        val selection = ConfigurationGroupSelection()
        selection.request(42L)
        assertEquals(-1, selection.pendingPosition(listOf(4L, 8L)))
        assertFalse(selection.acceptsPagerCallback(position = 0, currentPosition = 0))
        selection.restore(listOf(8L, 42L, 4L), preferredId = 4L)
        assertEquals(1, selection.pendingPosition(listOf(8L, 42L, 4L)))
        assertFalse(selection.complete(8L))
        assertFalse(selection.acceptsPagerCallback(position = 1, currentPosition = 1))
        assertTrue(selection.complete(42L))
        assertFalse(selection.acceptsPagerCallback(position = 0, currentPosition = 1))
        assertTrue(selection.acceptsPagerCallback(position = 1, currentPosition = 1))
    }

    @Test fun coldPagerRestoresSavedEmptyGroupAfterDefaultGroupDisappears() {
        val selection = ConfigurationGroupSelection()
        val emptyBasicId = 42L
        // The pager aligns from group rows, including rows with no profiles.
        val groups = listOf(8L, emptyBasicId, 12L)
        selection.restore(groups, preferredId = emptyBasicId)
        assertEquals(1, selection.pendingPosition(groups))
        assertTrue(selection.complete(emptyBasicId))
        val reopened = ConfigurationGroupSelection()
        val reordered = listOf(12L, 8L, emptyBasicId)
        reopened.restore(reordered, preferredId = emptyBasicId)
        assertEquals(2, reopened.pendingPosition(reordered))
    }

    @Test fun newerRequestSupersedesOldPositionAndMissingGroupFallsBackOnFreshReload() {
        val selection = ConfigurationGroupSelection()
        selection.request(42L)
        selection.request(97L)
        assertFalse(selection.complete(42L))
        selection.restore(listOf(8L, 42L, 97L), preferredId = 42L)
        assertEquals(2, selection.pendingPosition(listOf(8L, 42L, 97L)))
        selection.restore(listOf(8L, 42L), preferredId = 97L)
        assertTrue(selection.complete(8L))
    }

    @Test fun createdDestinationWaitsForPostResumeAndDoesNotDependOnAnimationCompletion() {
        val main = File(ui, "MainActivity.kt").readText()
        val resume = main.substringAfter("override fun onPostResume()").substringBefore("override fun onPause()")
        assertTrue(resume.indexOf("super.onPostResume()") in 0 until resume.indexOf("pageNavigationResumed = true"))
        assertTrue(resume.indexOf("pageNavigationResumed = true") in 0 until resume.indexOf("openPendingConfigurationGroup()"))
        val pause = main.substringAfter("override fun onPause()").substringBefore("private fun isSubscriptionUri")
        assertTrue(pause.indexOf("pageNavigationResumed = false") in 0 until pause.indexOf("super.onPause()"))
        val navigate = main.substringAfter("private fun openPendingConfigurationGroup()").substringBefore("internal fun openGroupAt")
        assertTrue(navigate.indexOf("!pageNavigationResumed") in 0 until navigate.indexOf("pendingConfigurationGroupId = 0L"))
        assertTrue(navigate.indexOf("selectGroupWhenReady(groupId)") in 0 until navigate.indexOf("displayFragment(configuration)"))
        assertFalse(navigate.contains("selectGroupAfterNavigation"))
    }

    @Test fun groupsToolbarOpensAnEditorWithoutRequestingConfigurationNavigation() {
        val menu = File(ui, "GroupFragment.kt").readText().substringAfter("R.id.action_new_group ->")
            .substringBefore("R.id.action_")
        assertTrue(menu.contains("startActivity(Intent(requireContext(), GroupSettingsActivity::class.java))"))
        assertFalse(menu.contains("launchNewGroup("))
    }

    @Test fun configurationCreationAndSubscriptionImportsStillOpenTheInsertedGroup() {
        fun source(name: String) = File(ui, "$name.kt").readText()
        val save = source("GroupSettingsActivity").substringAfter("suspend fun saveAndExit()")
            .substringBefore("else if (needSave())")
        assertTrue(save.contains("GroupManager.createGroup("))
        assertTrue(save.contains("putExtra(EXTRA_CREATED_GROUP_ID, group.id)"))
        assertTrue(save.contains("GroupUpdater.startUpdate(group, true)"))
        val configuration = source("ConfigurationFragment")
        val menu = configuration.substringAfter("R.id.action_new_group ->").substringBefore("R.id.action_")
        assertTrue(menu.contains("launchNewGroup()"))
        assertTrue(configuration.contains("host.launchNewGroup(entry.link)"))
        val main = source("MainActivity")
        assertTrue(main.contains("openConfigurationAt(result.data?.getLongExtra(GroupSettingsActivity.EXTRA_CREATED_GROUP_ID"))
        assertTrue(main.contains("openConfigurationAt(created.id)"))
        val navigation = main.substringAfter("private fun openPendingConfigurationGroup()").substringBefore("internal fun openGroupAt")
        assertTrue(navigation.contains("configuration.selectGroupWhenReady(groupId)"))
        assertTrue(navigation.contains("displayFragment(configuration)"))
    }
}
