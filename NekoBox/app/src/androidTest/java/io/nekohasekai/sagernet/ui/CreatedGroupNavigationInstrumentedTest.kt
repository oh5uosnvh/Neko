package io.nekohasekai.sagernet.ui

import android.Manifest.permission.POST_NOTIFICATIONS
import android.os.Build
import android.os.SystemClock
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.Toolbar
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.nekohasekai.sagernet.GroupType
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.GroupManager
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.database.SagerDatabase
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CreatedGroupNavigationInstrumentedTest {
    @Test fun groupsToolbarBasicSaveReturnsToTheOriginalGroupsPage() = verifyReturn(GroupType.BASIC)

    @Test fun groupsToolbarSubscriptionSaveReturnsToTheOriginalGroupsPage() = verifyReturn(GroupType.SUBSCRIPTION)

    @Test fun groupsToolbarCancelWithoutChangesReturnsToTheOriginalGroupsPage() = verifyReturn(null, save = false)

    @Test fun groupsToolbarBasicDiscardReturnsToTheOriginalGroupsPage() = verifyReturn(GroupType.BASIC, save = false)

    @Test fun groupsToolbarSubscriptionDiscardReturnsToTheOriginalGroupsPage() =
        verifyReturn(GroupType.SUBSCRIPTION, save = false)

    @Test fun configurationToolbarBasicSaveStillSelectsTheNewGroup() = verifyReturn(GroupType.BASIC, fromGroups = false)

    @Test fun configurationToolbarSubscriptionSaveStillSelectsTheNewGroup() =
        verifyReturn(GroupType.SUBSCRIPTION, fromGroups = false)

    private fun verifyReturn(type: Int?, save: Boolean = true, fromGroups: Boolean = true) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        if (Build.VERSION.SDK_INT >= 33) {
            instrumentation.uiAutomation.grantRuntimePermission(
                instrumentation.targetContext.packageName, POST_NOTIFICATIONS,
            )
        }
        val savedGroup = DataStore.selectedGroup
        val name = "Created-group navigation ${SystemClock.elapsedRealtimeNanos()}"
        val groups = SagerDatabase.groupDao
        val previouslySelected = runBlocking { GroupManager.createGroup(ProxyGroup(name = "$name source")) }
        DataStore.selectedGroup = previouslySelected.id
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                await(scenario, "initial Configuration selection") { host ->
                    val page = host.supportFragmentManager.fragments.filterIsInstance<ConfigurationFragment>()
                        .singleOrNull() ?: return@await false
                    page.view?.isShown == true &&
                        page.adapter.groupList.getOrNull(page.groupPager.currentItem)?.id == previouslySelected.id
                }
                if (fromGroups) scenario.onActivity { it.displayFragmentWithId(R.id.nav_group) }
                lateinit var originalPage: ToolbarFragment
                await(scenario, "toolbar of the starting page") { host ->
                    val pages = host.supportFragmentManager.fragments
                    val page = if (fromGroups) pages.filterIsInstance<GroupFragment>().singleOrNull()
                    else pages.filterIsInstance<ConfigurationFragment>().singleOrNull()
                    if (page == null || page.view?.isShown != true || host.pageSlideTransition.isRunning ||
                        page.toolbar.menu.findItem(R.id.action_new_group) == null
                    ) return@await false
                    originalPage = page
                    true
                }
                val monitor = instrumentation.addMonitor(GroupSettingsActivity::class.java.name, null, false)
                val editor = try {
                    scenario.onActivity {
                        assertTrue(originalPage.toolbar.menu.performIdentifierAction(R.id.action_new_group, 0))
                    }
                    checkNotNull(monitor.waitForActivityWithTimeout(5_000)) as GroupSettingsActivity
                } finally {
                    instrumentation.removeMonitor(monitor)
                }
                try {
                    await("new-group editor") {
                        var ready = false
                        instrumentation.runOnMainSync {
                            ready = editor.supportFragmentManager.findFragmentById(R.id.settings)?.view != null &&
                                editor.findViewById<Toolbar>(R.id.toolbar).menu.findItem(R.id.action_apply) != null
                        }
                        ready
                    }
                    instrumentation.runOnMainSync {
                        if (type != null) {
                            DataStore.groupName = name
                            DataStore.groupType = type
                            // Navigation must not depend on the subscription fetching any nodes.
                            DataStore.subscriptionLink = ""
                        }
                        if (save) {
                            val menu = editor.findViewById<Toolbar>(R.id.toolbar).menu
                            assertTrue(menu.performIdentifierAction(R.id.action_apply, 0))
                        } else {
                            assertTrue(editor.onSupportNavigateUp())
                            if (type != null) {
                                editor.supportFragmentManager.executePendingTransactions()
                                val dialog = editor.supportFragmentManager.fragments
                                    .filterIsInstance<GroupSettingsActivity.UnsavedChangesDialogFragment>().single()
                                assertTrue((dialog.requireDialog() as AlertDialog)
                                    .getButton(AlertDialog.BUTTON_NEGATIVE).performClick())
                            }
                        }
                    }
                    await("editor to finish") {
                        var destroyed = false
                        instrumentation.runOnMainSync { destroyed = editor.isDestroyed }
                        destroyed
                    }
                } finally {
                    instrumentation.runOnMainSync { if (!editor.isFinishing && !editor.isDestroyed) editor.finish() }
                }
                val created = if (save) {
                    groups.allGroups().single { it.name == name }.also { assertEquals(type, it.type) }
                } else {
                    assertTrue(groups.allGroups().none { it.name == name })
                    null
                }
                if (fromGroups) {
                    val page = originalPage as GroupFragment
                    await(scenario, "original Groups page and refreshed list") { host ->
                        val list = page.groupAdapter
                        page.view?.isShown == true && !host.pageSlideTransition.isRunning &&
                            !host.binding.vpnControlBar.isShown &&
                            host.supportFragmentManager.fragments.filterIsInstance<ConfigurationFragment>()
                                .none { it.view?.isShown == true } &&
                            (created == null || (0 until list.itemCount).any { list.getItemId(it) == created.id })
                    }
                    assertEquals(previouslySelected.id, DataStore.selectedGroup)
                } else {
                    val config = originalPage as ConfigurationFragment
                    val createdId = checkNotNull(created).id
                    await(scenario, "Configuration pager and tab to select group $createdId") { host ->
                        config.view?.isShown == true && !host.pageSlideTransition.isRunning &&
                            host.binding.vpnControlBar.isShown &&
                            config.adapter.groupList.getOrNull(config.groupPager.currentItem)?.id == createdId &&
                            config.adapter.groupList.getOrNull(config.tabLayout.selectedTabPosition)?.id == createdId &&
                            DataStore.selectedGroup == createdId
                    }
                }
            }
        } finally {
            DataStore.selectedGroup = savedGroup
            groups.allGroups().filter { it.name == name }.forEach { groups.deleteById(it.id) }
            groups.deleteById(previouslySelected.id)
        }
    }

    private fun await(scenario: ActivityScenario<MainActivity>, step: String, done: (MainActivity) -> Boolean) {
        await(step) {
            var ready = false
            scenario.onActivity { ready = it.lifecycle.currentState == Lifecycle.State.RESUMED && done(it) }
            ready
        }
    }

    private fun await(step: String, done: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 5_000L
        while (!done()) {
            assertTrue("Timed out waiting for $step", SystemClock.uptimeMillis() < deadline)
            SystemClock.sleep(20)
        }
    }
}
