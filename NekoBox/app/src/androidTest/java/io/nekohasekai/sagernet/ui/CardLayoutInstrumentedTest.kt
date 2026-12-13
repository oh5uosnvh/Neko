package io.nekohasekai.sagernet.ui

import android.content.res.Configuration
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.View.MeasureSpec
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.widget.NestedScrollView
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.bg.proto.LatencySettings
import io.nekohasekai.sagernet.widget.ReferenceSwitch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale
import kotlin.math.roundToInt

@RunWith(AndroidJUnit4::class)
class CardLayoutInstrumentedTest {
    @Test fun resetStatusFitsInDualColumnAndEllipsizesOnlyOnOverflow() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val row = activity.layoutInflater.inflate(R.layout.layout_profile, null)
                    .findViewById<View>(R.id.status_row)
                val status = row.findViewById<TextView>(R.id.profile_status)
                val protocol = row.findViewById<TextView>(R.id.profile_type)
                val locale = Configuration(activity.resources.configuration).apply { setLocale(Locale.SIMPLIFIED_CHINESE) }
                val reset = activity.createConfigurationContext(locale).getString(R.string.connection_test_reset)
                for (fontScale in listOf(1f, 1.3f)) {
                    status.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 14 * fontScale * row.resources.displayMetrics.density)
                    protocol.text = "XHTTP"
                    status.text = reset
                    row.layoutAtWidth(160)
                    assertEquals(0, status.layout.getEllipsisCount(0))
                    assertTrue(status.width >= status.paint.measureText(reset))
                    assertTrue(protocol.width > 0)

                    status.text = reset.repeat(12)
                    row.layoutAtWidth(160)
                    assertTrue(status.layout.getEllipsisCount(0) > 0)
                    assertTrue(protocol.width > 0)
                }
            }
        }
    }

    @Test fun groupCardRowsStayAlignedWithMissingDetailsAndDuringUpdate() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val row = activity.layoutInflater.inflate(R.layout.layout_group_item, null)
                val name = row.findViewById<TextView>(R.id.group_name)
                val traffic = row.findViewById<TextView>(R.id.group_traffic)
                val status = row.findViewById<TextView>(R.id.group_status)
                val action = row.findViewById<View>(R.id.group_subscription_action)
                val footer = status.parent as View
                val progress = row.findViewById<View>(R.id.subscription_update_progress)
                row.findViewById<View>(R.id.group_update).visibility = View.GONE
                name.text = "Local"
                status.text = "30 profiles"
                row.findViewById<View>(R.id.edit).visibility = View.GONE
                row.layoutAtWidth(320)
                val localHeight = row.height
                val localFooterTop = footer.top

                name.text = "Subscription"
                status.text = "30 profiles | Updated 12-03"
                row.findViewById<View>(R.id.edit).visibility = View.VISIBLE
                traffic.text = "12.33 GB / 300 GB \u00b7 2026-12-31"
                traffic.visibility = View.VISIBLE
                action.visibility = View.VISIBLE
                row.layoutAtWidth(320)
                assertEquals(localHeight, row.height)
                assertEquals(1, traffic.lineCount)
                assertEquals(localFooterTop, footer.top)
                assertEquals(traffic.bottom, localFooterTop)

                traffic.text = ""
                traffic.visibility = View.INVISIBLE
                row.layoutAtWidth(320)
                assertEquals(localHeight, row.height)
                progress.visibility = View.VISIBLE
                row.layoutAtWidth(320)
                assertEquals(localHeight, row.height)
                assertEquals(localFooterTop, footer.top)
            }
        }
    }

    @Test fun aboutCardsShareOneScrollOffsetWhileToolbarStaysFixed() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.displayFragmentWithId(R.id.nav_about)
                activity.supportFragmentManager.executePendingTransactions()
            }
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            var verified = false
            repeat(100) {
                instrumentation.waitForIdleSync()
                scenario.onActivity { activity ->
                    if (verified) return@onActivity
                    val scroll = activity.findViewById<NestedScrollView>(R.id.about_scroll) ?: return@onActivity
                    val list = scroll.findViewById<RecyclerView>(R.id.mal_recyclerview) ?: return@onActivity
                    if (activity.pageSlideTransition.isRunning || scroll.isLayoutRequested ||
                        list.hasPendingAdapterUpdates() || list.isAnimating) return@onActivity
                    if (list.childCount != 2 || scroll.height == 0) return@onActivity
                    val intro = scroll.findViewById<View>(R.id.title_card)
                    val toolbar = (scroll.parent as View).findViewById<View>(R.id.toolbar)
                    // Give the test the same scroll range even on a tall emulator viewport.
                    val content = scroll.getChildAt(0)
                    val viewport = minOf(scroll.height, content.height - 32)
                    scroll.layoutParams = (scroll.layoutParams as LinearLayout.LayoutParams).apply {
                        height = viewport
                        weight = 0f
                    }
                    scroll.measure(MeasureSpec.makeMeasureSpec(scroll.width, MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(viewport, MeasureSpec.EXACTLY))
                    scroll.layout(scroll.left, scroll.top, scroll.right, scroll.top + viewport)
                    val cards = listOf(intro, list.getChildAt(0), list.getChildAt(1))
                    fun screenTop(view: View): Int = IntArray(2).also(view::getLocationInWindow)[1]
                    val toolbarTop = screenTop(toolbar)
                    val baseline = cards.map(::screenTop)
                    assertTrue(baseline[1] > baseline[0] + cards[0].height)
                    assertTrue(baseline[2] > baseline[1] + cards[1].height)
                    for (offset in listOf(4, 12, 32, 0)) {
                        scroll.scrollTo(0, offset)
                        assertEquals(offset, scroll.scrollY)
                        assertEquals(baseline.map { it - offset }, cards.map(::screenTop))
                        assertEquals(toolbarTop, screenTop(toolbar))
                    }
                    verified = true
                }
                if (verified) return
                android.os.SystemClock.sleep(25)
            }
            assertTrue("About cards never laid out", verified)
        }
    }

    @Test fun subscriptionLabelSwapKeepsBoundsAndExposesOnlyTheCurrentAction() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val card = activity.layoutInflater.inflate(R.layout.layout_group_item, null)
                val status = card.findViewById<TextView>(R.id.group_status)
                val target = card.findViewById<android.view.ViewGroup>(R.id.group_subscription_action)
                val update = card.findViewById<TextView>(R.id.group_subscription_update)
                val cancel = card.findViewById<TextView>(R.id.group_subscription_cancel)
                val action = GroupSubscriptionAction(target, update, cancel)
                val move = card.findViewById<View>(R.id.group_update)
                move.visibility = View.GONE
                val summary = activity.getString(R.string.group_status_proxies_subscription, 33, "12-05")
                status.text = summary
                val row = target.parent as LinearLayout
                fun bounds() = listOf(status.left, status.width, target.left, target.width)
                fun assertEndAligned(button: View) {
                    val params = button.layoutParams as LinearLayout.LayoutParams
                    if (row.layoutDirection == View.LAYOUT_DIRECTION_RTL) {
                        assertTrue(status.left >= button.right)
                        assertEquals(row.paddingLeft + params.marginEnd, button.left)
                    } else {
                        assertTrue(status.right <= button.left)
                        assertEquals(row.width - row.paddingRight - params.marginEnd, button.right)
                    }
                }

                action.bind(GroupSubscriptionAction.Mode.UPDATE, animate = false)
                for (width in listOf(240, 320, 480)) {
                    card.layoutAtWidth(width)
                    assertEquals(row, status.parent)
                    assertEndAligned(target)
                    assertTrue(status.width > 0)
                }
                card.layoutAtWidth(320)
                val baseline = bounds()
                assertEquals(View.VISIBLE, update.visibility)
                assertEquals(GroupSubscriptionAction.Mode.UPDATE, action.takeClick(now = 1000))

                action.bind(GroupSubscriptionAction.Mode.CANCEL, animate = false)
                card.layoutAtWidth(320)
                assertEquals(View.INVISIBLE, update.visibility)
                assertEquals(View.VISIBLE, cancel.visibility)
                assertEquals(cancel.text, target.contentDescription)
                assertEquals(android.widget.Button::class.java.name, target.createAccessibilityNodeInfo().className)
                assertEquals(baseline, bounds())
                assertEquals(summary, status.text.toString())
                assertEquals(null, action.takeClick(now = 1100))
                assertEquals(GroupSubscriptionAction.Mode.CANCEL, action.takeClick(now = 1350))

                action.bind(GroupSubscriptionAction.Mode.CANCEL_DISABLED, animate = false)
                assertEquals(false, target.isEnabled)
                action.bind(GroupSubscriptionAction.Mode.UPDATE, animate = false)
                assertEquals(update.text, target.contentDescription)

                action.bind(null, animate = false)
                card.layoutAtWidth(320)
                assertEquals(View.GONE, target.visibility)
                assertTrue(status.width > baseline[1])
                move.visibility = View.VISIBLE
                card.layoutAtWidth(320)
                assertEndAligned(move)
            }
        }
    }

    @Test fun subscriptionActionHasNoPressOverlayButRemainsAccessibleInDayAndNight() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario -> scenario.onActivity { base ->
            // View initializes accessibility node properties only after attaching to a window.
            val window = base.window.decorView as FrameLayout
            for (nightMode in listOf(Configuration.UI_MODE_NIGHT_NO, Configuration.UI_MODE_NIGHT_YES)) {
                val config = Configuration(base.resources.configuration).apply {
                    uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or nightMode
                }
                val context = ContextThemeWrapper(base.createConfigurationContext(config), R.style.Theme_SagerNet)
                val card = LayoutInflater.from(context).inflate(R.layout.layout_group_item, null)
                window.addView(card)
                assertTrue(card.isAttachedToWindow)
                val target = requireNotNull(card.findViewById<FrameLayout>(R.id.group_subscription_action))
                val update = requireNotNull(card.findViewById<TextView>(R.id.group_subscription_update))
                val cancel = requireNotNull(card.findViewById<TextView>(R.id.group_subscription_cancel))
                val action = GroupSubscriptionAction(target, update, cancel)
                requireNotNull(card.findViewById<View>(R.id.group_update)).visibility = View.GONE
                val minTargetSize = (48 * context.resources.displayMetrics.density).roundToInt()
                val clicks = mutableListOf<GroupSubscriptionAction.Mode?>()
                var clickTime = 1000L
                target.setOnClickListener {
                    clicks += action.takeClick(clickTime)
                    clickTime += GroupSubscriptionTapGate.TAP_GUARD_MS
                }

                for ((mode, shown, hidden) in listOf(
                    Triple(GroupSubscriptionAction.Mode.UPDATE, update, cancel),
                    Triple(GroupSubscriptionAction.Mode.CANCEL, cancel, update),
                )) {
                    action.bind(mode, animate = false)
                    card.layoutAtWidth(320)
                    assertEquals(minTargetSize, target.height)
                    assertTrue(target.width >= minTargetSize)
                    assertEquals(View.VISIBLE, shown.visibility)
                    assertEquals(View.INVISIBLE, hidden.visibility)
                    assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, shown.importantForAccessibility)
                    assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, hidden.importantForAccessibility)
                    for (pressed in listOf(false, true)) {
                        target.isPressed = pressed
                        assertNull("$nightMode/$mode pressed=$pressed background", target.background)
                        assertNull("$nightMode/$mode pressed=$pressed foreground", target.foreground)
                    }
                    target.isPressed = false

                    val node = target.createAccessibilityNodeInfo()
                    assertEquals(Button::class.java.name, node.className)
                    assertEquals(shown.text, node.contentDescription)
                    assertTrue(node.isEnabled && node.isClickable && node.isFocusable)
                    assertTrue(target.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
                }
                assertEquals(listOf(GroupSubscriptionAction.Mode.UPDATE, GroupSubscriptionAction.Mode.CANCEL), clicks)

                action.bind(GroupSubscriptionAction.Mode.CANCEL_DISABLED, animate = false)
                val disabled = target.createAccessibilityNodeInfo()
                assertFalse(disabled.isEnabled)
                assertEquals(cancel.text, disabled.contentDescription)
                assertNull(action.takeClick(clickTime))
                window.removeView(card)
            }
        } }
    }

    @Test fun groupLatencyDialogShowsBothPresetsAndCanReturnToInheritance() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val preset = LatencySettings.Preset.GSTATIC
                fun checkDialog(initial: LatencySettings.Address?, selectPreset: Boolean) {
                    var saved = false
                    var actual: LatencySettings.Address? = null
                    val dialog = SettingsPreferenceFragment.showLatencyAddressDialog(activity, initial, groupOnly = true) {
                        saved = true
                        actual = it
                    }
                    try {
                        fun toggle(rowId: Int): ReferenceSwitch =
                            requireNotNull(dialog.findViewById<View>(rowId)).also { assertEquals(View.VISIBLE, it.visibility) }
                                .findViewById(R.id.latency_preset_switch)
                        val cloudflare = toggle(R.id.latency_cloudflare)
                        val gstatic = toggle(R.id.latency_gstatic)
                        val custom = requireNotNull(dialog.findViewById<android.widget.EditText>(R.id.latency_custom_url))
                        assertEquals(initial?.preset == preset, gstatic.isChecked)
                        assertEquals(View.GONE, requireNotNull(dialog.findViewById<View>(R.id.latency_global_separator)).visibility)
                        cloudflare.isChecked = true
                        assertTrue(!gstatic.isChecked && !custom.isEnabled)
                        gstatic.isChecked = true
                        assertTrue(!cloudflare.isChecked && !custom.isEnabled)
                        if (!selectPreset) {
                            gstatic.isChecked = false
                            assertTrue(custom.isEnabled)
                            assertTrue(custom.text.isEmpty())
                        }
                        dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).performClick()
                        assertTrue(saved)
                        assertEquals(if (selectPreset) LatencySettings.Address(preset, "") else null, actual)
                    } finally {
                        dialog.dismiss()
                    }
                }
                checkDialog(null, selectPreset = true)
                checkDialog(LatencySettings.readGroupAddress("preset:GSTATIC"), selectPreset = false)
            }
        }
    }

    private fun View.layoutAtWidth(dp: Int) {
        val px = (dp * resources.displayMetrics.density).roundToInt()
        measure(MeasureSpec.makeMeasureSpec(px, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
        layout(0, 0, measuredWidth, measuredHeight)
    }
}
