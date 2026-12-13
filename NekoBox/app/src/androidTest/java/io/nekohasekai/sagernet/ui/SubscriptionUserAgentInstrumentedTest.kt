package io.nekohasekai.sagernet.ui

import android.content.Intent
import android.os.SystemClock
import android.view.View
import android.widget.EditText
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.Toolbar
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceFragmentCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.nekohasekai.sagernet.GroupType
import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.database.SubscriptionBean
import io.nekohasekai.sagernet.ktx.applyDefaultValues
import io.nekohasekai.sagernet.widget.ReferenceSwitch
import moe.matsuri.nb4a.ui.SimpleMenuPreference
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SubscriptionUserAgentInstrumentedTest {
    private val presetIds = mapOf(R.id.ua_clash_verge to 2, R.id.ua_neko_box to 8)

    @Test fun globalPresetsAndCustomPersistOnlyOnSave() = withGlobalSettings(15) {
        ActivityScenario.launch(StunActivity::class.java).use { scenario ->
            val settings = SettingsPreferenceFragment()
            scenario.onActivity { host ->
                host.supportFragmentManager.beginTransaction().replace(android.R.id.content, settings).commitNow()
                assertFirstInMisc(settings)
                val dialog = open(settings)
                assertNull(dialog.findViewById<View>(R.id.ua_inherit))
                assertPresets(dialog, 15)
                assertEquals("NekoBox/Android/1.4.2 (Prefer ClashMeta Format)",
                    toggle(dialog, R.id.ua_neko_box).contentDescription)
                assertEquals(View.GONE, custom(dialog).visibility)
                toggle(dialog, R.id.ua_clash_verge).performClick()
                assertPresets(dialog, 8)
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
                assertEquals(8, DataStore.subscriptionUaMask)
            }
            scenario.onActivity {
                val dialog = open(settings)
                assertPresets(dialog, 8)
                presetIds.keys.filter { toggle(dialog, it).isChecked }.forEach { toggle(dialog, it).performClick() }
                assertEquals(View.VISIBLE, custom(dialog).visibility)
                custom(dialog).setText("CancelledFixture/1")
                dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
            }
            scenario.onActivity {
                assertEquals(8, DataStore.subscriptionUaMask)
                assertEquals("", DataStore.subscriptionUaCustom)
                val dialog = open(settings)
                presetIds.keys.filter { toggle(dialog, it).isChecked }.forEach { toggle(dialog, it).performClick() }
                custom(dialog).setText("GlobalFixture/1")
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
                assertEquals(0, DataStore.subscriptionUaMask)
                assertEquals("GlobalFixture/1", DataStore.subscriptionUaCustom)
                val reopened = open(settings)
                assertEquals("GlobalFixture/1", custom(reopened).text.toString())
                custom(reopened).setText("Fixture\nInvalid")
                reopened.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
                assertTrue(reopened.isShowing)
                assertNotNull(custom(reopened).error)
                assertEquals("GlobalFixture/1", DataStore.subscriptionUaCustom)
                custom(reopened).setText("")
                reopened.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
                assertEquals("", DataStore.subscriptionUaCustom)
                assertEquals(0, DataStore.subscriptionUaMask)
            }
        }
    }

    @Test fun legacyDraftSurvivesRecreationAndInheritClearsCustomOnGroupSave() = withGlobalSettings(6) {
        val groups = SagerDatabase.groupDao
        val legacy = "LegacyFixture/1"
        val id = groups.createGroup(ProxyGroup(name = "UA subscription fixture", type = GroupType.SUBSCRIPTION,
            subscription = SubscriptionBean().applyDefaultValues().apply {
                // A pre-mask subscription. There is no URL or auto-update to contact any network.
                customUserAgent = legacy
            }))
        try {
            ActivityScenario.launch<GroupSettingsActivity>(editorIntent(id)).use { scenario ->
                withGroupSettings(scenario) { _, settings ->
                    assertFirstInMisc(settings)
                    assertNull(settings.findPreference<Preference>(Key.SUBSCRIPTION_USER_AGENT))
                    val dialog = open(settings)
                    assertFalse(toggle(dialog, R.id.ua_inherit).isChecked)
                    assertPresets(dialog, 0)
                    assertEquals(legacy, custom(dialog).text.toString())
                    custom(dialog).setText("EditedFixture/2")
                }
                scenario.recreate()
                withGroupSettings(scenario) { _, settings ->
                    val dialog = currentDialog(settings)
                    assertEquals("EditedFixture/2", custom(dialog).text.toString())
                    assertEquals(legacy, DataStore.subscriptionUserAgent)
                    toggle(dialog, R.id.ua_inherit).performClick()
                    assertPresets(dialog, 6, enabled = false)
                    assertEquals(View.GONE, custom(dialog).visibility)
                    toggle(dialog, R.id.ua_inherit).performClick()
                    assertPresets(dialog, 0)
                    assertEquals("EditedFixture/2", custom(dialog).text.toString())
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
                    assertEquals(0, DataStore.subscriptionGroupUaMask)
                    assertEquals("EditedFixture/2", DataStore.subscriptionUserAgent)
                }
                assertEquals(-1, groups.getById(id)?.subscription?.userAgentPresetMask)
                assertEquals(legacy, groups.getById(id)?.subscription?.customUserAgent)
                withGroupSettings(scenario) { host, _ -> saveGroup(host) }
                await("independent UA saved") { groups.getById(id)?.subscription?.userAgentPresetMask == 0 }
                assertEquals("EditedFixture/2", groups.getById(id)?.subscription?.customUserAgent)
            }
            ActivityScenario.launch<GroupSettingsActivity>(editorIntent(id)).use { scenario ->
                withGroupSettings(scenario) { _, settings ->
                    val dialog = open(settings)
                    assertEquals("EditedFixture/2", custom(dialog).text.toString())
                    toggle(dialog, R.id.ua_inherit).performClick()
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
                    assertEquals(-1, DataStore.subscriptionGroupUaMask)
                }
                assertEquals(0, groups.getById(id)?.subscription?.userAgentPresetMask)
                withGroupSettings(scenario) { host, _ -> saveGroup(host) }
                await("inherited UA saved") { groups.getById(id)?.subscription?.userAgentPresetMask == -1 }
                assertEquals("", groups.getById(id)?.subscription?.customUserAgent)
            }
        } finally {
            groups.deleteById(id)
        }
    }

    @Test fun groupRowFollowsGroupTypeWithoutSaving() {
        ActivityScenario.launch<GroupSettingsActivity>(editorIntent()).use { scenario ->
            withGroupSettings(scenario) { _, settings ->
                val row = requireNotNull(settings.findPreference<Preference>(SubscriptionUserAgentDialog.PREFERENCE_KEY))
                val groupType = requireNotNull(settings.findPreference<SimpleMenuPreference>(Key.GROUP_TYPE))
                assertFalse(row.isVisible)
                fun setGroupType(type: Int) {
                    assertTrue(groupType.callChangeListener(type.toString()))
                    groupType.value = type.toString()
                }
                setGroupType(GroupType.SUBSCRIPTION)
                assertTrue(row.isVisible)
                val dialog = open(settings)
                assertTrue(toggle(dialog, R.id.ua_inherit).isChecked)
                dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
                setGroupType(GroupType.BASIC)
                assertFalse(row.isVisible)
            }
        }
    }

    private fun assertFirstInMisc(settings: PreferenceFragmentCompat) {
        val row = requireNotNull(settings.findPreference<Preference>(SubscriptionUserAgentDialog.PREFERENCE_KEY))
        val misc = row.parent as PreferenceCategory
        assertEquals(settings.getString(R.string.cag_misc), misc.title)
        assertSame(row, misc.getPreference(0))
    }

    private fun open(settings: PreferenceFragmentCompat): AlertDialog {
        settings.childFragmentManager.executePendingTransactions()
        requireNotNull(settings.findPreference<Preference>(SubscriptionUserAgentDialog.PREFERENCE_KEY)).performClick()
        return currentDialog(settings)
    }

    private fun currentDialog(settings: PreferenceFragmentCompat): AlertDialog =
        (settings.childFragmentManager.findFragmentByTag(SubscriptionUserAgentDialog.TAG)
            as SubscriptionUserAgentDialog).requireDialog() as AlertDialog

    private fun assertPresets(dialog: AlertDialog, mask: Int, enabled: Boolean = true) {
        presetIds.forEach { (id, bit) ->
            assertEquals(enabled, toggle(dialog, id).isEnabled)
            assertEquals(mask and bit != 0, toggle(dialog, id).isChecked)
        }
    }

    private fun toggle(dialog: AlertDialog, id: Int) = requireNotNull(dialog.findViewById<ReferenceSwitch>(id))
    private fun custom(dialog: AlertDialog) = requireNotNull(dialog.findViewById<EditText>(R.id.ua_custom))

    private fun editorIntent(id: Long = 0L) = Intent(
        InstrumentationRegistry.getInstrumentation().targetContext, GroupSettingsActivity::class.java,
    ).putExtra(GroupSettingsActivity.EXTRA_GROUP_ID, id)

    private fun withGroupSettings(
        scenario: ActivityScenario<GroupSettingsActivity>,
        block: (GroupSettingsActivity, PreferenceFragmentCompat) -> Unit,
    ) = await("group settings ready") {
        var ready = false
        scenario.onActivity { activity ->
            val fragment = activity.supportFragmentManager.findFragmentById(R.id.settings) as? PreferenceFragmentCompat
            val applyItem = activity.findViewById<Toolbar>(R.id.toolbar)?.menu?.findItem(R.id.action_apply)
            if (fragment?.view != null && applyItem != null) {
                block(activity, fragment)
                ready = true
            }
        }
        ready
    }

    private fun saveGroup(activity: GroupSettingsActivity) {
        val toolbar = requireNotNull(activity.findViewById<Toolbar>(R.id.toolbar))
        assertTrue(toolbar.menu.performIdentifierAction(R.id.action_apply, 0))
    }

    private fun await(message: String, ready: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 10_000L
        while (!ready()) {
            assertTrue("Timed out waiting for $message", SystemClock.uptimeMillis() < deadline)
            SystemClock.sleep(25)
        }
    }

    private fun withGlobalSettings(mask: Int, block: () -> Unit) {
        val oldMask = DataStore.subscriptionUaMask
        val oldCustom = DataStore.subscriptionUaCustom
        try {
            DataStore.subscriptionUaMask = mask
            DataStore.subscriptionUaCustom = ""
            block()
        } finally {
            DataStore.subscriptionUaMask = oldMask
            DataStore.subscriptionUaCustom = oldCustom
        }
    }
}
