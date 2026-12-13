package io.nekohasekai.sagernet.ui

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import androidx.preference.SwitchPreference
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.DataStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RecentTaskVisibilityInstrumentedTest {
    @Test fun preferenceAndRecreationApplyBothValuesToTheLauncherTask() {
        val store = DataStore.configurationStore
        val original = store.getBoolean(Key.HIDE_FROM_RECENT_APPS)
        try {
            store.remove(Key.HIDE_FROM_RECENT_APPS)
            assertFalse(DataStore.hideFromRecentApps)
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    activity.displayFragmentWithId(R.id.nav_settings)
                    val manager = activity.supportFragmentManager
                    manager.executePendingTransactions()
                    val page = manager.fragments.filterIsInstance<SettingsFragment>().single()
                    val settings = page.childFragmentManager.findFragmentById(R.id.settings) as SettingsPreferenceFragment
                    val toggle = requireNotNull(settings.findPreference<SwitchPreference>(Key.HIDE_FROM_RECENT_APPS))
                    val section = requireNotNull(toggle.parent)
                    val index = (0 until section.preferenceCount).single { section.getPreference(it) === toggle }
                    assertTrue(index > 0)
                    assertEquals(Key.ACQUIRE_WAKE_LOCK, section.getPreference(index - 1).key)
                    assertEquals(R.layout.preference_widget_switch, toggle.widgetLayoutResource)
                    assertFalse(toggle.isChecked)
                    assertFalse(activity.isExcluded())
                    toggle.performClick()
                    assertTrue(DataStore.hideFromRecentApps)
                    assertTrue(activity.isExcluded())
                    toggle.performClick()
                    assertFalse(DataStore.hideFromRecentApps)
                    assertFalse(activity.isExcluded())
                    // Deliberately leave the OS flag stale. Recreation must reapply false too.
                    activity.launcherTask().setExcludeFromRecents(true)
                }
                scenario.recreate()
                scenario.onActivity { activity ->
                    assertFalse(activity.isExcluded())
                    DataStore.hideFromRecentApps = true
                    activity.launcherTask().setExcludeFromRecents(false)
                }
                scenario.recreate()
                scenario.onActivity { assertTrue(it.isExcluded()) }
            }
        } finally {
            store.putBoolean(Key.HIDE_FROM_RECENT_APPS, original)
        }
    }

    @Suppress("DEPRECATION")
    private fun MainActivity.launcherTask(): ActivityManager.AppTask =
        (getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).appTasks.single {
            it.taskInfo?.persistentId == taskId
        }

    private fun MainActivity.isExcluded(): Boolean =
        (requireNotNull(launcherTask().taskInfo).baseIntent.flags and Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS) != 0
}
