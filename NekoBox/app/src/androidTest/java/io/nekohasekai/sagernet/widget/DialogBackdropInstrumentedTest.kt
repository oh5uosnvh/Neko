package io.nekohasekai.sagernet.widget

import android.graphics.Rect
import android.os.SystemClock
import android.view.View
import android.view.WindowManager
import android.widget.CheckBox
import android.widget.LinearLayout
import androidx.appcompat.app.AlertDialog
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.ui.BottomChoiceSheet
import io.nekohasekai.sagernet.ui.LargeEditorSheet
import io.nekohasekai.sagernet.ui.StunActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DialogBackdropInstrumentedTest {
    @Test fun nestedDialogsShareBackdropAndPreserveDismissListeners() {
        ActivityScenario.launch(StunActivity::class.java).use { scenario ->
            lateinit var parent: AlertDialog
            lateinit var child: AlertDialog
            var dismissals = 0
            fun showDialog(host: StunActivity) = AlertDialog.Builder(host).setTitle("Choice")
                .setSingleChoiceItems(arrayOf("Option"), 0) { _, _ -> }
                .setNegativeButton(android.R.string.cancel, null)
                .showWithDialogBackdrop().apply { setOnDismissListener { dismissals++ } }
            scenario.onActivity { parent = showDialog(it) }
            await(scenario) { parent.window!!.decorView.isAttachedToWindow }
            var shared: Any? = null
            scenario.onActivity { host ->
                assertEquals(0, parent.window!!.attributes.flags and WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                shared = host.window.decorView.getTag(R.id.dialog_backdrop)
                assertNotNull(shared)
                child = showDialog(host)
            }
            await(scenario) { child.window!!.decorView.isAttachedToWindow }
            scenario.onActivity { host ->
                assertSame(shared, host.window.decorView.getTag(R.id.dialog_backdrop))
                child.cancel()
            }
            await(scenario) { dismissals == 1 }
            scenario.onActivity { host ->
                assertSame(shared, host.window.decorView.getTag(R.id.dialog_backdrop))
                assertTrue(parent.isShowing)
                parent.dismiss()
            }
            await(scenario) { dismissals == 2 && it.window.decorView.getTag(R.id.dialog_backdrop) == null }
            scenario.onActivity { assertNull(it.window.decorView.getTag(R.id.dialog_backdrop)) }
        }
    }

    @Test fun standaloneWindowDetachmentClearsTheBackdrop() {
        lateinit var root: android.view.View
        ActivityScenario.launch(StunActivity::class.java).use { scenario ->
            lateinit var dialog: AlertDialog
            scenario.onActivity { host ->
                root = host.window.decorView
                dialog = AlertDialog.Builder(host).setTitle("Input")
                    .setView(android.widget.EditText(host)).showWithDialogBackdrop()
            }
            await(scenario) { root.getTag(R.id.dialog_backdrop) != null }
            scenario.onActivity { dialog.dismiss() }
            await(scenario) { root.getTag(R.id.dialog_backdrop) == null }
        }
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().runOnMainSync {
            assertNull(root.getTag(R.id.dialog_backdrop))
        }
    }

    @Test fun nestedBottomChoiceShowsItsTitleAndFirstCheckedRow() {
        ActivityScenario.launch(StunActivity::class.java).use { scenario ->
            lateinit var editor: LargeEditorSheet
            var picker: BottomChoiceSheet? = null
            lateinit var candidate: CheckBox
            scenario.onActivity { host ->
                editor = LargeEditorSheet(host, R.string.group_dns_manager_title, null).apply { show() }
            }
            try {
                await(scenario) { editor.input.isLaidOut }
                scenario.onActivity { host ->
                    candidate = CheckBox(host).apply { text = "fixture.example"; isChecked = true }
                    val rows = LinearLayout(host).apply { addView(candidate) }
                    picker = BottomChoiceSheet(
                        host, R.string.group_dns_manager_hosts_candidates, rows,
                        confirmLabel = R.string.group_dns_candidates_use,
                    ).apply { show() }
                }
                fun fullyVisible(view: View): Boolean {
                    val rect = Rect()
                    return view.height > 0 && view.getGlobalVisibleRect(rect) && rect.height() == view.height &&
                        view.createAccessibilityNodeInfo().isVisibleToUser
                }
                await(scenario) {
                    val list = picker?.findViewById<View>(R.id.large_editor_candidate_list)
                    val title = (list?.parent as? LinearLayout)?.getChildAt(0)
                    title != null && fullyVisible(title) && fullyVisible(candidate)
                }
                scenario.onActivity {
                    assertTrue(candidate.isChecked)
                    val activePicker = requireNotNull(picker)
                    assertTrue(activePicker.confirmButton!!.isEnabled)
                    assertTrue(activePicker.findViewById<View>(android.R.id.button2)!!.performClick())
                    assertTrue(editor.isShowing)
                }
            } finally {
                scenario.onActivity {
                    picker?.dismiss()
                    editor.dismiss()
                }
            }
        }
    }

    private fun await(scenario: ActivityScenario<StunActivity>, condition: (StunActivity) -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 5_000
        var ready = false
        while (!ready && SystemClock.uptimeMillis() < deadline) {
            scenario.onActivity { ready = condition(it) }
            if (!ready) SystemClock.sleep(30)
        }
        assertTrue("Timed out waiting for dialog/window state", ready)
    }
}
