package io.nekohasekai.sagernet.ui

import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.view.doOnPreDraw
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.widget.ReferenceSwitch
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GroupCredentialSheetInstrumentedTest {
    @Test fun saveLocksTheCycleSwitchAndItsLabel() {
        ActivityScenario.launch(StunActivity::class.java).use { scenario ->
            scenario.onActivity { host ->
                val sheet = showGroupCredentialSheet(host, host, -1) { true }
                val root = sheet.input.parent as ViewGroup
                val cycle = root.findViewById<ReferenceSwitch>(R.id.latency_preset_switch)
                val label = root.findViewById<TextView>(R.id.latency_preset_label)
                sheet.input.setText("first\nsecond")
                label.performClick()
                sheet.save.performClick()
                assertFalse(label.isEnabled)
                assertFalse(cycle.isEnabled)
                assertFalse(cycle.performClick())
                assertTrue(cycle.isChecked)
            }
        }
    }

    @Test fun switchRevalidatesImmediatelyAndCloseDiscardsDraft() {
        ActivityScenario.launch(StunActivity::class.java).use { scenario ->
            lateinit var sheet: LargeEditorSheet
            val firstFrame = CountDownLatch(1)
            scenario.onActivity { host ->
                sheet = showGroupCredentialSheet(host, host, -1) { true }
                sheet.input.doOnPreDraw { firstFrame.countDown() }
            }
            assertTrue("Credential sheet did not reach first pre-draw", firstFrame.await(5, TimeUnit.SECONDS))
            scenario.onActivity { host ->
                val root = sheet.input.parent as ViewGroup
                val cycle = root.findViewById<ReferenceSwitch>(R.id.latency_preset_switch)
                val label = root.findViewById<TextView>(R.id.latency_preset_label)
                assertEquals(host.getString(R.string.group_credentials_cycle), label.text.toString())
                assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, label.importantForAccessibility)
                assertFalse(label.isFocusable)
                assertTrue("Switch must be attached and visible", cycle.isAttachedToWindow && cycle.isShown)
                val node = cycle.createAccessibilityNodeInfo()
                assertEquals("Accessible switch name", label.text.toString(), node.contentDescription?.toString())
                assertTrue(node.isCheckable)
                assertFalse(node.isChecked)
                assertEquals(View.GONE, sheet.trash.visibility)
                assertFalse(cycle.isChecked)
                assertFalse(sheet.save.isEnabled)
                sheet.input.setText("first")
                assertTrue(sheet.save.isEnabled)
                sheet.input.setText("first\nsecond")
                assertFalse(sheet.save.isEnabled)
                assertNull(sheet.input.error)
                label.performClick()
                assertTrue(cycle.createAccessibilityNodeInfo().isChecked)
                assertTrue(sheet.save.isEnabled)
                cycle.performClick()
                assertFalse(sheet.save.isEnabled)
                cycle.performClick()
                assertTrue(cycle.isChecked)
                sheet.close.performClick()
                assertFalse(sheet.isShowing)
                val fresh = showGroupCredentialSheet(host, host, -1) { true }
                val freshCycle = (fresh.input.parent as ViewGroup).findViewById<ReferenceSwitch>(R.id.latency_preset_switch)
                assertFalse(freshCycle.isChecked)
                assertTrue(fresh.input.text.isNullOrEmpty())
                assertFalse(fresh.save.isEnabled)
                fresh.dismiss()
            }
        }
    }
}
