package io.nekohasekai.sagernet.ui

import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.SystemClock
import android.view.View
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.widget.NestedScrollView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.group.ClashDnsCandidates
import io.nekohasekai.sagernet.ui.PrivateDnsDialogHelper.selectManagerTab
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GroupDnsManagerSheetInstrumentedTest {
    @Test fun editorInputKeepsIdenticalMonochromeStrokeWhenFocused() {
        ActivityScenario.launch(StunActivity::class.java).use { scenario ->
            scenario.onActivity { host ->
                for ((mode, stroke) in listOf(Configuration.UI_MODE_NIGHT_NO to Color.BLACK,
                    Configuration.UI_MODE_NIGHT_YES to Color.WHITE)) {
                    val config = Configuration(host.resources.configuration).apply {
                        uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or mode
                    }
                    val context = host.createConfigurationContext(config)
                    val outline = context.largeEditorInputOutline()
                    val width = host.editorDp(160)
                    val height = host.editorDp(120)
                    outline.setBounds(0, 0, width, height)
                    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                    val idle = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                    outline.draw(Canvas(idle))
                    for (state in listOf(intArrayOf(), intArrayOf(android.R.attr.state_focused))) {
                        outline.state = state
                        bitmap.eraseColor(Color.TRANSPARENT)
                        outline.draw(Canvas(bitmap))
                        assertEquals(stroke, bitmap.getPixel(width / 2, 0))
                        assertEquals(stroke, bitmap.getPixel(width / 2, height - 1))
                        assertEquals(Color.TRANSPARENT, bitmap.getPixel(width / 2, height / 2))
                        assertTrue("Focus must not thicken the border", idle.sameAs(bitmap))
                    }
                    bitmap.recycle()
                    idle.recycle()
                }
            }
        }
    }

    @Test fun allFourCandidateActionsUseEqualSlotsInA320dpWindow() {
        ActivityScenario.launch(StunActivity::class.java).use { scenario ->
            scenario.onActivity { host ->
                val choices = BottomChoiceSheet(host, R.string.group_dns_candidates_title, LinearLayout(host),
                    confirmLabel = R.string.save, onClear = {}, onSmart = {})
                val scroll = requireNotNull(choices.findViewById<View>(R.id.large_editor_candidate_list))
                val panel = scroll.parent as LinearLayout
                val actionBar = panel.getChildAt(panel.childCount - 1) as LinearLayout
                val buttons = listOf(android.R.id.button2, R.id.dns_candidate_clear,
                    R.id.dns_candidate_smart, android.R.id.button1).map { requireNotNull(choices.findViewById<TextView>(it)) }
                fun layoutAt(width: Int) {
                    actionBar.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                    actionBar.layout(0, 0, width, actionBar.measuredHeight)
                    buttons.forEach {
                        assertTrue(it.isClickable)
                        assertTrue(it.width >= host.editorDp(48))
                        assertTrue(it.height >= host.editorDp(48))
                        val textLayout = requireNotNull(it.layout)
                        assertEquals(it.length(), textLayout.getLineEnd(textLayout.lineCount - 1))
                        assertTrue((0 until textLayout.lineCount).all { line -> textLayout.getEllipsisCount(line) == 0 })
                    }
                    for ((row, views) in buttons.groupBy { it.parent as LinearLayout }) {
                        assertEquals(View.VISIBLE, row.visibility)
                        assertTrue(views.maxOf { it.width } - views.minOf { it.width } <= 1)
                        assertEquals(row.width, views.sumOf { it.width })
                        assertEquals(0, views.minOf { it.left })
                        assertEquals(row.width, views.maxOf { it.right })
                    }
                }
                val margin = host.resources.getDimensionPixelSize(R.dimen.settings_card_inset)
                layoutAt(host.editorDp(320) - 2 * margin)
                val originalSize = buttons.map { it.textSize }
                buttons.forEach { it.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, it.textSize * 2f) }
                layoutAt(host.editorDp(320) - 2 * margin)
                assertEquals(listOf(2, 2), buttons.groupBy { it.parent }.values.map { it.size })
                buttons.zip(originalSize).forEach { (view, size) -> view.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, size) }
                layoutAt(host.editorDp(600) - 2 * margin)
                assertEquals(1, buttons.map { it.parent }.distinct().size)
                choices.dismiss()
            }
        }
    }

    @Test fun managerTitleStaysCenteredAtBothWidths() {
        ActivityScenario.launch(StunActivity::class.java).use { scenario ->
            scenario.onActivity { host ->
                val editor = LargeEditorSheet(host, R.string.group_dns_manager_title, null, centerTitle = true)
                val header = (editor.close.parent as View).parent as android.widget.FrameLayout
                val title = header.getChildAt(0)
                for ((width, stacked) in listOf(360 to false, 250 to true)) {
                    header.measure(
                        View.MeasureSpec.makeMeasureSpec(host.editorDp(width), View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                    )
                    header.layout(0, 0, header.measuredWidth, header.measuredHeight)
                    assertEquals(header.width, title.left + title.right)
                    val closeCluster = editor.close.parent as View
                    val saveCluster = editor.save.parent as View
                    assertTrue(if (stacked) title.top >= maxOf(closeCluster.bottom, saveCluster.bottom)
                    else title.left >= closeCluster.right && title.right <= saveCluster.left)
                }
            }
        }
    }

    @Test fun onlyOnePressedNeutralCapsuleMovesBetweenUnequalTabs() {
        ActivityScenario.launch(StunActivity::class.java).use { scenario ->
            scenario.onActivity { host ->
                val tabs = PrivateDnsDialogHelper.managerTabs(host)
                val doh = requireNotNull(tabs.getTabAt(0)).view
                val hosts = requireNotNull(tabs.getTabAt(1)).view
                tabs.onGroupTap = { tabs.selectManagerTab(it, animated = true) }
                tabs.selectManagerTab(0, animated = false)
                tabs.measure(
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                    View.MeasureSpec.makeMeasureSpec(host.editorDp(48), View.MeasureSpec.EXACTLY),
                )
                tabs.layout(0, 0, tabs.measuredWidth, tabs.measuredHeight)
                assertEquals(0, requireNotNull(tabs.tabRippleColor).defaultColor)
                assertNotEquals(doh.width, hosts.width)

                fun render(): IntArray {
                    val bitmap = Bitmap.createBitmap(tabs.width, tabs.height, Bitmap.Config.ARGB_8888)
                    tabs.draw(Canvas(bitmap))
                    val pixels = IntArray(tabs.width)
                    // Read a scanline inside the capsule and above the changing label weights.
                    bitmap.getPixels(pixels, 0, tabs.width, 0, tabs.height / 2 - host.editorDp(12), tabs.width, 1)
                    bitmap.recycle()
                    return pixels
                }
                val initial = render()
                hosts.isPressed = true
                assertArrayEquals(initial, render())
                hosts.isPressed = false
                assertTrue(hosts.performClick())
                assertTrue(hosts.isSelected)
                // No clock frame has run yet. The animating indicator must start at the old tab.
                if (host.pageMotionEnabled()) {
                    assertArrayEquals(initial, render())
                }
                assertTrue(doh.performClick())
                assertTrue(hosts.performClick())
                assertTrue(doh.performClick())
                assertEquals(0, tabs.selectedTabPosition)
                assertTrue(doh.isSelected)
                assertFalse(hosts.isSelected)
                assertArrayEquals(initial, render())
            }
        }
    }

    @Test fun nestedPickersAnchorBelowTheWholeRowAndReleaseTheManagerScrim() {
        ActivityScenario.launch(StunActivity::class.java).use { scenario ->
            lateinit var editor: LargeEditorSheet
            lateinit var actions: LinearLayout
            lateinit var preview: TextView
            lateinit var picker: BottomChoiceSheet
            var confirmed = 0
            val endpoint = "https://doh.pub/dns-query"
            val profile = ClashDnsCandidates.parse("""
                proxies: [{name: fixture, type: socks5, server: entry.example, port: 1080}, {server: unmatched.example}]
                dns:
                  enable: true
                  proxy-server-nameserver: [local]
                  nameserver-policy: {entry.example: '$endpoint', local.example: system}
            """.trimIndent())
            assertTrue("Fixture must parse as a DNS profile", profile.hasDns)
            assertEquals(
                listOf(ClashDnsCandidates.Status.SELECTABLE, ClashDnsCandidates.Status.LOCAL),
                profile.rows.map { it.status },
            )
            assertEquals(listOf(endpoint), profile.rows.mapNotNull { it.selectable })
            assertEquals(emptyList<String>(), profile.auto)
            assertEquals(emptyList<String>(), profile.recommended)
            assertEquals(listOf(endpoint), profile.smart)

            scenario.onActivity { host ->
                editor = LargeEditorSheet(host, R.string.group_dns_manager_title, null, centerTitle = true,
                    alwaysExpanded = true)
                actions = LinearLayout(host).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(PrivateDnsDialogHelper.managerTabs(host), LinearLayout.LayoutParams(-2, host.editorDp(48)))
                    addView(TextView(host).apply { text = "Detect / Config" }, LinearLayout.LayoutParams(-1, host.editorDp(48)))
                }
                preview = TextView(host).apply {
                    setText(R.string.group_dns_manager_preview)
                    minimumHeight = host.editorDp(32)
                }
                editor.setDetails(LinearLayout(host).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(actions)
                    addView(preview)
                })
                editor.show()
            }
            val editorCard = { editor.input.parent as LinearLayout }
            fun bottom(view: View): Int = IntArray(2).also(view::getLocationOnScreen)[1] + view.height
            fun top(view: View) = bottom(view) - view.height
            fun color(view: View): Int {
                val bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bitmap)
                canvas.translate(-view.width / 2f, -2f)
                view.draw(canvas)
                return bitmap.getPixel(0, 0).also { bitmap.recycle() }
            }
            try {
                await(scenario) { editor.input.height > 0 && actions.height > 0 }
                for (forHosts in listOf(false, true)) {
                    var original = 0
                    var candidateColor = 0
                    scenario.onActivity { host ->
                        if (forHosts) preview.visibility = View.GONE
                        original = color(editorCard())
                        candidateColor = host.editorColor(R.color.pre26_card_surface)
                        picker = if (forHosts) {
                            PrivateDnsDialogHelper.showHostsCandidatePicker(
                                host, mapOf("fixture.example" to listOf("192.0.2.1")), null, editor, actions,
                            ) { confirmed++ }
                        } else {
                            PrivateDnsDialogHelper.showCandidatePickerDialog(
                                host, profile, "", manager = true, suggestDefaults = true,
                                managerSheet = editor, actionsRow = actions,
                            ) { confirmed++ }
                        }
                    }
                    val candidateCard = { picker.findViewById<View>(R.id.large_editor_candidate_list)?.parent as? LinearLayout }
                    await(scenario) { (candidateCard()?.height ?: 0) > 0 && color(editorCard()) != original }
                    scenario.onActivity { host ->
                        val card = requireNotNull(candidateCard())
                        val gap = host.resources.getDimensionPixelSize(R.dimen.settings_card_gap)
                        assertEquals(bottom(actions) + gap, top(card))
                        assertTrue(top(card) <= if (forHosts) top(editor.input) else top(preview) + gap)
                        assertTrue(bottom(card) >= bottom(editor.input))
                        assertNotEquals(original, color(editorCard()))
                        assertEquals(candidateColor, color(card))
                        val list = requireNotNull(picker.findViewById<NestedScrollView>(R.id.large_editor_candidate_list))
                        val rows = list.getChildAt(0) as LinearLayout
                        val rowViews = (0 until rows.childCount).map(rows::getChildAt)
                        val choices = rowViews.filterIsInstance<CheckBox>()
                        assertEquals("${if (forHosts) "Hosts" else "DoH"} selectable rows", 1, choices.size)
                        val choice = choices.single()
                        val unselectedLabel = if (forHosts) "fixture.example: 192.0.2.1" else endpoint
                        val selectedLabel = if (forHosts) unselectedLabel
                            else host.getString(R.string.group_dns_candidates_order, 1, endpoint)
                        if (!forHosts) {
                            val unavailable = host.getString(
                                R.string.group_dns_candidates_unavailable, "system",
                                host.getText(R.string.group_dns_candidates_local),
                            )
                            assertTrue("Local resolver must be informational, not selectable", rowViews.any {
                                it is TextView && it !is CheckBox && it.text.toString() == unavailable && !it.isClickable
                            })
                        }
                        assertNull(choice.background)
                        assertTrue("Candidate starts selected", choice.isChecked)
                        assertEquals(selectedLabel, choice.text.toString())
                        // Hosts uses a checked-change listener; a toggle need not consume a click listener.
                        choice.performClick()
                        assertFalse(choice.isChecked)
                        assertEquals(unselectedLabel, choice.text.toString())
                        assertTrue(picker.findViewById<View>(R.id.dns_candidate_smart)!!.performClick())
                        assertTrue("Smart must reselect the candidate", choice.isChecked)
                        assertEquals(selectedLabel, choice.text.toString())
                        assertTrue(picker.findViewById<View>(R.id.dns_candidate_clear)!!.performClick())
                        assertFalse(choice.isChecked)
                        assertEquals(unselectedLabel, choice.text.toString())
                        assertTrue(picker.findViewById<View>(android.R.id.button2)!!.performClick())
                    }
                    await(scenario) { !picker.isShowing && color(editorCard()) == original }
                    scenario.onActivity {
                        assertEquals(0, confirmed)
                        assertTrue(editor.isShowing)
                    }
                }
                scenario.onActivity { editor.dismiss() }
                await(scenario) { it.window.decorView.getTag(R.id.dialog_backdrop) == null }
            } finally {
                scenario.onActivity { editor.dismiss() }
            }
        }
    }

    private fun await(scenario: ActivityScenario<StunActivity>, condition: (StunActivity) -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 5_000
        do {
            var ready = false
            scenario.onActivity { ready = condition(it) }
            if (ready) return
            SystemClock.sleep(20)
        } while (SystemClock.uptimeMillis() < deadline)
        fail("Timed out waiting for dialog layout or scrim cleanup")
    }
}
