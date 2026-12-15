package io.nekohasekai.sagernet.widget

import android.graphics.Outline
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.view.Gravity
import android.view.KeyEvent
import android.view.MenuItem
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.PopupMenu
import android.widget.ScrollView
import androidx.appcompat.widget.ActionMenuView
import androidx.core.view.children
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.ui.StunActivity
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.roundToInt

@RunWith(AndroidJUnit4::class)
class FlMenuPagingInstrumentedTest {
    @Test fun toolbarOverflowUsesTheAllocatedRowsAndDispatchesOnlyAfterExit() {
        ActivityScenario.launch(StunActivity::class.java).use { scenario ->
            for ((resource, selectedId, movableId) in listOf(
                Triple(R.menu.logcat_menu, R.id.action_export_crash, R.id.action_refresh),
                Triple(R.menu.add_route_menu, R.id.action_manage_assets, R.id.action_new_route),
            )) {
                lateinit var toolbar: NoTooltipToolbar
                lateinit var anchor: View
                lateinit var popup: FlMenuPopup
                val delivered = mutableListOf<MenuItem>()
                scenario.onActivity { host ->
                    toolbar = NoTooltipToolbar(host).apply {
                        useAnimatedOverflow()
                        inflateMenu(resource)
                        setOnMenuItemClickListener { item ->
                            assertFalse(popup.isShowing)
                            delivered.add(item)
                            true
                        }
                    }
                    host.setContentView(FrameLayout(host).apply {
                        addView(toolbar, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
                    })
                }
                await(scenario) { toolbar.isLaidOut && toolbar.hasWindowFocus() }
                scenario.onActivity {
                    anchor = toolbar.children.filterIsInstance<ActionMenuView>().single().children.single {
                        (it.layoutParams as ActionMenuView.LayoutParams).isOverflowButton
                    }
                    assertTrue(anchor.performClick())
                    popup = requireNotNull(toolbar.overflowPopup)
                    assertFalse(toolbar.isOverflowMenuShowing)
                    assertTrue(anchor.performClick())
                    assertSame(popup, toolbar.overflowPopup)
                    assertEquals(0f, popup.visibleMenu.alpha, 0f)
                    for (index in 0 until toolbar.menu.size()) {
                        val id = toolbar.menu.getItem(index).itemId
                        assertEquals(toolbar.findViewById<View>(id) == null,
                            popup.visibleMenu.findViewById<View>(id) != null)
                    }
                }
                await(scenario) { popup.visibleMenu.isLaidOut && popup.visibleMenu.scaleX == 1f }
                scenario.onActivity {
                    val row = popup.visibleMenu.findViewById<View>(selectedId)
                    row.performClick()
                    row.performClick()
                    if (toolbar.context.motionEnabled()) {
                        assertTrue(popup.isShowing)
                        assertTrue(delivered.isEmpty())
                    }
                }
                await(scenario) { toolbar.overflowPopup == null }
                scenario.onActivity {
                    assertSame(toolbar.menu.findItem(selectedId), delivered.single())
                    toolbar.menu.findItem(movableId).apply {
                        setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
                        isEnabled = false
                    }
                    toolbar.menu.findItem(selectedId).isVisible = false
                }
                await(scenario) { !toolbar.isLayoutRequested && toolbar.findViewById<View>(movableId) == null }
                scenario.onActivity {
                    assertTrue(anchor.performClick())
                    popup = requireNotNull(toolbar.overflowPopup)
                    assertNull(popup.visibleMenu.findViewById<View>(selectedId))
                    val disabled = popup.visibleMenu.findViewById<View>(movableId)
                    assertFalse(disabled.isEnabled)
                    disabled.performClick()
                }
                await(scenario) { popup.visibleMenu.isLaidOut && popup.visibleMenu.scaleX == 1f }
                scenario.onActivity {
                    popup.visibleMenu.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK))
                    if (toolbar.context.motionEnabled()) assertTrue(popup.isShowing)
                }
                await(scenario) { toolbar.overflowPopup == null }
                scenario.onActivity { assertEquals(1, delivered.size) }
            }
        }
    }

    @Test fun quickGroupExportPageDispatchesTheChosenFormat() {
        ActivityScenario.launch(StunActivity::class.java).use { scenario ->
            lateinit var anchor: View
            scenario.onActivity { host ->
                anchor = View(host)
                host.setContentView(FrameLayout(host).apply {
                    addView(anchor, FrameLayout.LayoutParams(64, 64, Gravity.TOP or Gravity.END))
                })
            }
            await(scenario) { anchor.isLaidOut }
            for (format in listOf(R.id.action_quick_export_clipboard, R.id.action_quick_export_file, R.id.action_quick_export_yaml)) {
                var popup: FlMenuPopup? = null
                var selected = View.NO_ID
                try {
                    scenario.onActivity { host ->
                        val menu = PopupMenu(host, anchor).apply { inflate(R.menu.configuration_group_quick_menu) }.menu
                        assertFalse(menu.findItem(R.id.action_quick_export_yaml).isVisible)
                        popup = FlMenu.showReserved(anchor, menu, { item -> selected = item.itemId; true }, null, null) as FlMenuPopup
                    }
                    val window = checkNotNull(popup)
                    await(scenario) { window.visibleMenu.findViewById<View>(R.id.action_quick_export_config)?.isLaidOut == true }
                    scenario.onActivity {
                        val id = R.id.action_quick_replace_credentials
                        val disabled = window.visibleMenu.findViewById<View>(id)
                        assertFalse(disabled.isEnabled)
                        assertTrue(disabled.alpha < 1f)
                        disabled.performClick()
                        assertEquals(View.NO_ID, selected)
                        window.setItemEnabled(id, true)
                        assertTrue(window.visibleMenu.findViewById<View>(id).isEnabled)
                        assertNull(window.visibleMenu.findViewById<View>(format))
                        window.visibleMenu.findViewById<View>(R.id.action_quick_export_config).performClick()
                    }
                    if (format == R.id.action_quick_export_yaml) {
                        await(scenario) { !window.isTransitioning && window.visibleMenu.findViewById<View>(R.id.action_quick_export_file)?.isLaidOut == true }
                        scenario.onActivity {
                            assertNull(window.visibleMenu.findViewById<View>(format))
                            window.setItemVisible(format, true)
                        }
                    }
                    await(scenario) { !window.isTransitioning && window.visibleMenu.findViewById<View>(format)?.isLaidOut == true }
                    scenario.onActivity { window.visibleMenu.findViewById<View>(format).performClick() }
                    await(scenario) { !window.isShowing && selected == format }
                } finally { scenario.onActivity { popup?.cancelImmediately() } }
            }
        }
    }

    @Test fun keptOpenLeafUpdatesSelectionWithoutReplacingTheMenuPage() {
        ActivityScenario.launch(StunActivity::class.java).use { scenario ->
            val parent = 2011
            val leaf = 2012
            var created: FlMenuPopup? = null
            var clicks = 0
            scenario.onActivity { host ->
                val anchor = View(host)
                host.setContentView(FrameLayout(host).apply {
                    addView(anchor, FrameLayout.LayoutParams(96, 96, Gravity.TOP or Gravity.END))
                })
                anchor.post {
                    val menu = PopupMenu(host, anchor).menu
                    menu.addSubMenu(0, parent, 0, "Options").add(0, leaf, 0, "Switch").isCheckable = true
                    created = FlMenu.showReserved(anchor, menu, { item ->
                        clicks++
                        item.isChecked = !item.isChecked
                        true
                    }, null, null, keepOpen = setOf(leaf)) as FlMenuPopup
                }
            }
            try {
                await(scenario) { created?.visibleMenu?.findViewById<View>(parent)?.isLaidOut == true }
                val popup = requireNotNull(created)
                scenario.onActivity { popup.visibleMenu.findViewById<View>(parent).performClick() }
                await(scenario) { !popup.isTransitioning && popup.visibleMenu.findViewById<View>(leaf) != null }
                scenario.onActivity {
                    val row = popup.visibleMenu.findViewById<View>(leaf)
                    assertFalse(row.isSelected)
                    row.performClick()
                    assertTrue(row.isSelected)
                    row.performClick()
                    assertFalse(row.isSelected)
                    assertEquals(2, clicks)
                    assertSame(row, popup.visibleMenu.findViewById<View>(leaf))
                    assertTrue(popup.isShowing)
                }
            } finally {
                scenario.onActivity { created?.cancelImmediately() }
            }
        }
    }

    @Test fun repeatedPushAndPopHaveBoundedLayoutAndPreserveAnchor() {
        ActivityScenario.launch(StunActivity::class.java).use { scenario ->
            for ((gravity, direction) in listOf(Gravity.TOP to View.LAYOUT_DIRECTION_LTR,
                Gravity.BOTTOM to View.LAYOUT_DIRECTION_RTL)) {
                lateinit var anchor: View
                scenario.onActivity { host ->
                    fun dp(value: Int) = (value * host.resources.displayMetrics.density).roundToInt()
                    anchor = View(host).apply { layoutDirection = direction }
                    host.setContentView(FrameLayout(host).apply {
                        // Leave less room on the outside than a root menu needs.
                        // BOTTOM only places the trigger; FlMenu chooses its own side.
                        setPadding(dp(32), dp(48), dp(32), dp(48))
                        addView(anchor, FrameLayout.LayoutParams(dp(56), dp(56), gravity or Gravity.CENTER_HORIZONTAL))
                    })
                }
                InstrumentationRegistry.getInstrumentation().waitForIdleSync()
                lateinit var popup: FlMenuPopup
                lateinit var rootBounds: Rect
                lateinit var rootGeometry: String
                var frameError: String? = null
                lateinit var windowBounds: Rect
                var layouts = 0
                var selected = 0
                // Exercise the real IDs that previously selected editor motion in both directions.
                val submenuItem = R.id.action_manual_input
                val leaf = R.id.action_new_socks
                var sawSlide = false
                scenario.onActivity {
                    val menu = PopupMenu(it, anchor).menu
                    val sub = menu.addSubMenu(0, submenuItem, 0, "More")
                    sub.add(0, leaf, 0, "A substantially wider menu item with a title").isCheckable = true
                    // Force the destination to hit the viewport cap in both directions.
                    repeat(32) { n -> sub.add("Synthetic option ${n + 1}") }
                    popup = FlMenu.showNavigation(anchor, menu) { selected = it.itemId; true }
                    popup.visibleMenu.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> layouts++ }
                }
                try {
                    val expectAbove = gravity == Gravity.BOTTOM
                    val fixture = "gravity=$gravity direction=$direction"
                    await(scenario) {
                        val surface = popup.visibleMenu
                        surface.isLaidOut && surface.alpha == 1f && surface.scaleX == 1f &&
                            surface.scaleY == 1f && surface.translationX == 0f && surface.translationY == 0f
                    }
                    scenario.onActivity {
                        val anchorBounds = bounds(anchor)
                        rootBounds = bounds(popup.visibleMenu)
                        rootGeometry = geometry(popup)
                        windowBounds = bounds(popup.contentView.rootView)
                        popup.visibleMenu.viewTreeObserver.addOnPreDrawListener {
                            if (popup.isTransitioning) {
                                val surface = popup.visibleMenu
                                val parentPage = surface.findViewById<View>(submenuItem)?.parent?.parent as? ScrollView
                                val protocolPage = surface.findViewById<View>(leaf)?.parent?.parent as? ScrollView
                                if (parentPage != null && protocolPage != null) {
                                    if (parentPage.alpha != 1f || protocolPage.alpha != 1f ||
                                        parentPage.scaleX != 1f || parentPage.scaleY != 1f ||
                                        protocolPage.scaleX != 1f || protocolPage.scaleY != 1f) {
                                        frameError = "$fixture submenu pages scaled or faded"
                                    }
                                    sawSlide = sawSlide || protocolPage.translationX != 0f
                                }
                            }
                            if (popup.isTransitioning && Build.VERSION.SDK_INT >= 24) {
                                val view = popup.visibleMenu
                                val outline = Outline().also { view.outlineProvider.getOutline(view, it) }
                                val frame = Rect()
                                val edge = if (expectAbove) rootBounds.bottom else rootBounds.top
                                val top = bounds(view).top
                                if (!outline.getRect(frame) || edge != top + (if (expectAbove) frame.bottom else frame.top) ||
                                    bounds(view.rootView) != windowBounds) {
                                    frameError = "$fixture edge=$edge top=$top outline=$frame ${geometry(popup)}"
                                }
                            }
                            true
                        }
                        val side = if (expectAbove) "above" else "below"
                        assertTrue("$fixture root must open $side anchor=$anchorBounds $rootGeometry",
                            if (expectAbove) rootBounds.bottom <= anchorBounds.top
                            else rootBounds.top >= anchorBounds.bottom)
                    }
                    repeat(4) { cycle ->
                        val step = "$fixture cycle=${cycle + 1}"
                        scenario.onActivity {
                            layouts = 0
                            sawSlide = false
                            assertTrue(popup.visibleMenu.findViewById<View>(submenuItem).performClick())
                        }
                        await(scenario) { !popup.isTransitioning }
                        scenario.onActivity {
                            val surface = popup.visibleMenu
                            val expanded = bounds(surface)
                            assertEquals("$step window must not move or resize", windowBounds, bounds(surface.rootView))
                            assertNull("$step outgoing root", surface.findViewById<View>(submenuItem))
                            val leafRow = requireNotNull(surface.findViewById<View>(leaf)) { "$step missing submenu leaf" }
                            assertTrue("$step submenu must scroll", (leafRow.parent.parent as ScrollView).canScrollVertically(1))
                            assertTrue("$step submenu height", expanded.height() > rootBounds.height())
                            assertTrue("$step push layouts=$layouts", layouts <= 2)
                            val placement = "$step root[$rootGeometry] push[${geometry(popup)}]"
                            if (expectAbove) assertEquals(placement, rootBounds.bottom, expanded.bottom)
                            else assertEquals(placement, rootBounds.top, expanded.top)
                            if (anchor.context.motionEnabled()) assertTrue("$step no push slide", sawSlide)
                            sawSlide = false
                            layouts = 0
                            assertTrue(surface.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ESCAPE)))
                        }
                        await(scenario) { !popup.isTransitioning }
                        scenario.onActivity {
                            assertNull("$step outgoing leaf", popup.visibleMenu.findViewById<View>(leaf))
                            assertNotNull("$step restored root", popup.visibleMenu.findViewById<View>(submenuItem))
                            assertEquals("$step root[$rootGeometry] pop[${geometry(popup)}]",
                                rootBounds, bounds(popup.visibleMenu))
                            assertTrue("$step pop layouts=$layouts", layouts <= 2)
                            if (anchor.context.motionEnabled()) assertTrue("$step no pop slide", sawSlide)
                            assertNull("$step unexpected paging frame", frameError)
                            assertTrue(popup.isShowing)
                            assertEquals(0, selected)
                        }
                    }
                } finally {
                    scenario.onActivity { popup.cancelImmediately() }
                }
            }
        }
    }

    @Test fun nestedBackRebuildsTheImmediateParentFromLiveMenuState() {
        ActivityScenario.launch(StunActivity::class.java).use { scenario ->
            lateinit var popup: FlMenuPopup
            var deliveries = 0
            var deliveredWhileShowing = false
            lateinit var checkable: android.view.MenuItem
            val parent = 1200
            val child = 1201
            val toggle = 1202
            val leaf = 1203
            scenario.onActivity { host ->
                val anchor = host.findViewById<View>(io.nekohasekai.sagernet.R.id.toolbar)
                val menu = PopupMenu(host, anchor).menu
                val sub = menu.addSubMenu(0, parent, 0, "Parent")
                checkable = sub.add(0, toggle, 0, "Current setting").apply { isCheckable = true }
                sub.addSubMenu(0, child, 0, "Nested").add(0, leaf, 0, "Current action")
                popup = FlMenu.showNavigation(anchor, menu) { item ->
                    if (item.itemId == toggle) deliveries++
                    deliveredWhileShowing = popup.isShowing
                    true
                }
            }
            try {
                await(scenario) { popup.visibleMenu.isLaidOut }
                scenario.onActivity { popup.visibleMenu.findViewById<View>(parent).performClick() }
                await(scenario) { !popup.isTransitioning && popup.visibleMenu.findViewById<View>(child) != null }
                scenario.onActivity { popup.visibleMenu.findViewById<View>(child).performClick() }
                await(scenario) { !popup.isTransitioning && popup.visibleMenu.findViewById<View>(leaf) != null }
                scenario.onActivity {
                    checkable.isChecked = true
                    popup.visibleMenu.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ESCAPE))
                }
                await(scenario) { !popup.isTransitioning && popup.visibleMenu.findViewById<View>(toggle) != null }
                scenario.onActivity {
                    assertTrue(popup.visibleMenu.findViewById<View>(toggle).isSelected)
                    assertNull(popup.visibleMenu.findViewById<View>(parent))
                    val row = popup.visibleMenu.findViewById<View>(toggle)
                    row.performClick()
                    row.performClick()
                }
                await(scenario) { !popup.isShowing }
                scenario.onActivity {
                    assertEquals(1, deliveries)
                    assertFalse(deliveredWhileShowing)
                }
            } finally {
                scenario.onActivity { popup.cancelImmediately() }
            }
        }
    }

    private fun bounds(view: View): Rect {
        val location = IntArray(2)
        view.getLocationOnScreen(location)
        return Rect(location[0], location[1], location[0] + view.width, location[1] + view.height)
    }

    private fun geometry(popup: FlMenuPopup): String {
        val surface = popup.visibleMenu
        val decor = surface.rootView
        val request = decor.layoutParams as WindowManager.LayoutParams
        return "surface=${bounds(surface)} decor=${bounds(decor)} " +
            "request=(${request.x},${request.y}) ${request.width}x${request.height} gravity=${request.gravity}"
    }

    private fun await(scenario: ActivityScenario<StunActivity>, predicate: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 5000
        do {
            var ready = false
            scenario.onActivity { ready = predicate() }
            if (ready) return
            SystemClock.sleep(16)
        } while (SystemClock.uptimeMillis() < deadline)
        error("Popup did not reach its expected page")
    }
}
