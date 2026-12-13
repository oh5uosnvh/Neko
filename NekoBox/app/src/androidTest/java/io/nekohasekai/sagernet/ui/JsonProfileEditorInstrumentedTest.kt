package io.nekohasekai.sagernet.ui

import android.app.Instrumentation
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.inspector.WindowInspector
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.Toolbar
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.rosemoe.sora.widget.CodeEditor
import io.nekohasekai.sagernet.GroupType
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.ui.profile.ProfileSettingsActivity
import moe.matsuri.nb4a.proxy.config.ConfigBean
import moe.matsuri.nb4a.proxy.config.ConfigSettingActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class JsonProfileEditorInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test fun jsonProfileAppliesDraftThroughTheFormAndDiscardsCancelledEdits() {
        val original = "{\"marker\":\"original\"}"
        val edited = "{\"marker\":\"edited\"}"
        val groupId = SagerDatabase.groupDao.createGroup(ProxyGroup(name = "JSON editor fixture", type = GroupType.BASIC))
        val entity = ProxyEntity(groupId = groupId).putBean(ConfigBean().apply {
            initializeDefaultValues()
            name = "JSON editor fixture"
            config = original
        })
        val profileId = SagerDatabase.proxyDao.addProxy(entity)
        val intent = Intent(instrumentation.targetContext, ConfigSettingActivity::class.java)
            .putExtra(ProfileSettingsActivity.EXTRA_PROFILE_ID, profileId)
        try {
            ActivityScenario.launch<ConfigSettingActivity>(intent).use { form ->
                // A bound preference/menu is not enough: ActivityScenario can return before
                // the host receives window focus and its overflow anchor gets a real layout.
                await("focused and laid-out profile form") { formReady(form) }
                form.onActivity { host ->
                    val toolbar = host.findViewById<Toolbar>(R.id.toolbar)
                    assertTrue(toolbar.findViewById<View>(R.id.action_profile_overflow).performClick())
                    assertFalse(toolbar.isOverflowMenuShowing)
                    assertNull(host.window.decorView.getTag(R.id.dialog_backdrop))
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    await("visible, focused overflow choice") {
                        onMain { findOverflowChoice()?.let { it.isShown && it.hasWindowFocus() && it.width > 0 && it.height > 0 } == true }
                    }
                }
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    await { onMain { findOverflowChoice() == null } }
                }
                await { formReady(form) }

                val editor = openEditor(form)
                await { onMain { editor.document().isEditable && editor.document().text.toString() == original } }
                onMain {
                    val header = editor.findViewById<View>(R.id.subscription_config_header)
                    assertEquals(View.GONE, header.visibility)
                    assertEquals(0, header.height)
                    assertFalse(editor.findViewById<View>(R.id.btn_extract_dns).isShown)
                    editMarker(editor, "original", "edited")
                }
                await { onMain { editor.findViewById<View>(R.id.action_apply)?.isEnabled == true } }
                onMain { assertTrue(editor.findViewById<View>(R.id.action_apply).performClick()) }
                await { onMain { editor.isFinishing } }
                assertEquals(edited, DataStore.serverConfig)
                assertEquals(original, storedConfig(profileId))
                await { formReady(form) }
                form.onActivity { host -> assertTrue(host.findViewById<View>(R.id.action_apply).performClick()) }
                await { storedConfig(profileId) == edited }
            }

            ActivityScenario.launch<ConfigSettingActivity>(intent).use { form ->
                await { formReady(form) }
                val editor = openEditor(form)
                await { onMain { editor.document().isEditable && editor.document().text.toString() == edited } }
                onMain {
                    editMarker(editor, "edited", "discarded")
                    @Suppress("DEPRECATION")
                    editor.onBackPressed()
                    editor.supportFragmentManager.executePendingTransactions()
                    val decision = editor.supportFragmentManager.fragments
                        .filterIsInstance<SubscriptionConfigActivity.UnsavedChangesDialogFragment>().single()
                    val dialog = decision.requireDialog() as AlertDialog
                    assertTrue(dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick())
                }
                await { onMain { editor.isFinishing } }
                assertEquals(edited, DataStore.serverConfig)
                assertEquals(edited, storedConfig(profileId))
            }
        } finally {
            SagerDatabase.proxyDao.getById(profileId)?.let(SagerDatabase.proxyDao::deleteProxy)
            SagerDatabase.groupDao.deleteById(groupId)
        }
    }

    private fun formReady(form: ActivityScenario<ConfigSettingActivity>): Boolean {
        var ready = false
        form.onActivity { host ->
            val anchor = host.findViewById<View>(R.id.action_profile_overflow)
            ready = preference(host) != null && host.hasWindowFocus() &&
                anchor != null && anchor.isAttachedToWindow && anchor.isShown && anchor.isEnabled &&
                anchor.width > 0 && anchor.height > 0
        }
        return ready
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.Q)
    private fun findOverflowChoice(): View? = WindowInspector.getGlobalWindowViews()
        .firstNotNullOfOrNull { it.findViewById<View>(R.id.action_custom_config_json) }

    private fun preference(host: ConfigSettingActivity) =
        (host.supportFragmentManager.findFragmentById(R.id.settings) as? ProfileSettingsActivity.MyPreferenceFragmentCompat)
            ?.findPreference<androidx.preference.Preference>(io.nekohasekai.sagernet.Key.SERVER_CONFIG)

    private fun openEditor(form: ActivityScenario<ConfigSettingActivity>): SubscriptionConfigActivity {
        val monitor: Instrumentation.ActivityMonitor = instrumentation.addMonitor(
            SubscriptionConfigActivity::class.java.name, null, false,
        )
        try {
            form.onActivity { checkNotNull(preference(it)).performClick() }
            return checkNotNull(monitor.waitForActivityWithTimeout(5_000)) as SubscriptionConfigActivity
        } finally {
            instrumentation.removeMonitor(monitor)
        }
    }

    private fun SubscriptionConfigActivity.document() = findViewById<CodeEditor>(R.id.editor)

    private fun editMarker(editor: SubscriptionConfigActivity, from: String, to: String) {
        val document = editor.document().text
        val start = document.toString().indexOf(from)
        check(start >= 0)
        document.replace(0, start, 0, start + from.length, to)
    }

    private fun storedConfig(profileId: Long) =
        (SagerDatabase.proxyDao.getById(profileId)?.requireBean() as? ConfigBean)?.config

    private fun await(name: String = "the profile or editor", ready: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 5_000
        while (!ready()) {
            assertTrue("Timed out waiting for $name", SystemClock.uptimeMillis() < deadline)
            SystemClock.sleep(25)
        }
    }

    private fun <T> onMain(block: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(block) }
        return checkNotNull(result).getOrThrow()
    }
}
