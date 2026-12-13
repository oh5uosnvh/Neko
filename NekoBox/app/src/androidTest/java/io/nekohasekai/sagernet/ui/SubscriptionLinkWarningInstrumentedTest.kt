package io.nekohasekai.sagernet.ui

import android.content.Intent
import android.os.SystemClock
import android.widget.EditText
import androidx.preference.PreferenceFragmentCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.material.textfield.TextInputLayout
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.widget.CopyableEditTextPreferenceDialog
import io.nekohasekai.sagernet.widget.LinkOrContentPreference
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SubscriptionLinkWarningInstrumentedTest {
    @Test fun cleartextUsesHelperTextWithoutAnErrorBackground() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val https = "https://subscription.example.test/list"
        val http = "http://subscription.example.test/list"
        val intent = Intent(context, GroupSettingsActivity::class.java)
            .putExtra(GroupSettingsActivity.EXTRA_SUBSCRIPTION_LINK, http)
        ActivityScenario.launch<GroupSettingsActivity>(intent).use { scenario ->
            val deadline = SystemClock.uptimeMillis() + 10_000L
            while (SystemClock.uptimeMillis() < deadline) {
                var tested = false
                scenario.onActivity { activity ->
                    val manager = activity.supportFragmentManager
                    val settings = manager.findFragmentById(R.id.settings) as? PreferenceFragmentCompat ?: return@onActivity
                    val pref = settings.findPreference<LinkOrContentPreference>("subscriptionLink") ?: return@onActivity
                    if (settings.view == null) return@onActivity
                    settings.onDisplayPreferenceDialog(pref)
                    manager.executePendingTransactions()
                    val fragment = manager.findFragmentByTag(CopyableEditTextPreferenceDialog.DIALOG_TAG)
                        as CopyableEditTextPreferenceDialog
                    val dialog = fragment.requireDialog()
                    val input = checkNotNull(dialog.findViewById<TextInputLayout>(R.id.input_layout))
                    val edit = checkNotNull(dialog.findViewById<EditText>(android.R.id.edit))
                    fun verifyWarning() {
                        assertEquals(context.getString(R.string.cleartext_http_warning), input.helperText?.toString())
                        assertFalse(input.isErrorEnabled)
                        assertNull(input.error)
                    }
                    verifyWarning()
                    edit.setText(https)
                    assertTrue(input.helperText.isNullOrEmpty())
                    assertFalse(input.isErrorEnabled)
                    edit.setText("invalid-link-fixture")
                    assertTrue(input.isErrorEnabled)
                    edit.setText(http)
                    verifyWarning()
                    fragment.dismissNow()
                    tested = true
                }
                if (tested) return
                SystemClock.sleep(25)
            }
            fail("Subscription preferences did not become ready")
        }
    }
}
