package io.nekohasekai.sagernet.ui

import android.Manifest.permission.POST_NOTIFICATIONS
import android.os.Build
import android.os.Bundle
import android.os.Parcel
import android.os.SystemClock
import androidx.appcompat.app.AlertDialog
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.viewpager2.widget.ViewPager2
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.backup.BackupRepository
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.database.SagerDatabase
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LargeUiStateInstrumentedTest {
    @Test fun groupWithLargeHostsRestoresFromSmallStateAfterRecreate() {
        grantNotifications()
        val previous = DataStore.selectedGroup
        val fixture = ProxyGroup(name = "Large UI state fixture", importedHostsYaml = buildString {
            repeat(30_000) { append("entry-").append(it).append(".example.test: 192.0.2.1\n") }
        })
        val dao = SagerDatabase.groupDao
        fixture.id = dao.createGroup(fixture)
        DataStore.selectedGroup = fixture.id
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                repeat(2) {
                    await(scenario, "large group page") { host ->
                        val current = host.supportFragmentManager.fragments.filterIsInstance<ConfigurationFragment>()
                            .firstNotNullOfOrNull { it.getCurrentGroupFragment()?.takeIf { page -> page.adapter != null } }
                            ?: return@await false
                        if (current.proxyGroup.id != fixture.id) return@await false
                        assertEquals(fixture.importedHostsYaml?.length, current.proxyGroup.importedHostsYaml?.length)
                        val state = Bundle().also(current::onSaveInstanceState)
                        val parcel = Parcel.obtain()
                        try {
                            parcel.writeBundle(state)
                            assertTrue("Group state must contain IDs, not serialized DNS or Hosts", parcel.dataSize() < 4096)
                        } finally { parcel.recycle() }
                        true
                    }
                    if (it == 0) scenario.recreate()
                }
            }
        } finally {
            DataStore.selectedGroup = previous
            dao.deleteGroup(fixture)
        }
    }

    @Test fun recoveryPreviewDismissesWithItsPageAndNeverCommitsWithoutConfirmation() {
        grantNotifications()
        val dao = SagerDatabase.groupDao
        val group = ProxyGroup(id = 4242, name = "Recovery preview fixture")
        val fixture = JSONObject().put("version", 1).put("profiles", JSONArray())
            .put("groups", JSONArray().put(BackupRepository.encodeParcel(group)))
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            await(scenario, "startup group data") { host ->
                host.supportFragmentManager.fragments.filterIsInstance<ConfigurationFragment>().any { config ->
                    config.getCurrentGroupFragment()?.adapter != null
                }
            }
            val before = dao.allGroups().map(ProxyGroup::id).toSet()
            scenario.onActivity { it.displayFragmentWithId(R.id.nav_tools) }
            await(scenario, "Tools pager") { host ->
                val tools = host.supportFragmentManager.fragments.filterIsInstance<ToolsFragment>()
                    .firstOrNull { it.view?.isShown == true } ?: return@await false
                tools.requireView().findViewById<ViewPager2>(R.id.tools_pager).setCurrentItem(1, false)
                true
            }
            lateinit var backup: BackupFragment
            await(scenario, "Backup tab") { host ->
                val found = host.supportFragmentManager.fragments.filterIsInstance<ToolsFragment>()
                    .flatMap { it.childFragmentManager.fragments }.filterIsInstance<BackupFragment>()
                    .firstOrNull { it.view?.isShown == true } ?: return@await false
                backup = found
                true
            }
            scenario.onActivity {
                val dialog = checkNotNull(backup.confirmImport(fixture))
                assertTrue(dialog.findViewById<android.view.View>(R.id.import_recovery)!!.performClick())
                assertTrue(dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick())
            }
            lateinit var preview: AlertDialog
            await(scenario, "recovery preview") {
                preview = backup.activeImportDialog?.takeIf { it.isShowing } ?: return@await false
                true
            }
            scenario.recreate()
            scenario.onActivity { assertFalse(preview.isShowing) }
            assertEquals(before, dao.allGroups().map(ProxyGroup::id).toSet())
        }
    }

    private fun grantNotifications() {
        val inst = InstrumentationRegistry.getInstrumentation()
        if (Build.VERSION.SDK_INT >= 33) {
            inst.uiAutomation.grantRuntimePermission(inst.targetContext.packageName, POST_NOTIFICATIONS)
        }
    }

    private fun await(scenario: ActivityScenario<MainActivity>, label: String, check: (MainActivity) -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 10_000L
        while (SystemClock.uptimeMillis() < deadline) {
            var ready = false
            scenario.onActivity { ready = check(it) }
            if (ready) return
            SystemClock.sleep(25)
        }
        fail("Timed out waiting for $label")
    }
}
