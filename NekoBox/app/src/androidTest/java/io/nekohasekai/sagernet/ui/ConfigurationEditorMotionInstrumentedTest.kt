package io.nekohasekai.sagernet.ui

import android.Manifest.permission.POST_NOTIFICATIONS
import android.os.Build
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewTreeObserver
import android.widget.ImageButton
import androidx.appcompat.widget.Toolbar
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.platform.view.inspector.WindowInspectorCompat
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.fmt.socks.SOCKSBean
import io.nekohasekai.sagernet.ui.profile.SocksSettingsActivity
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ConfigurationEditorMotionInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val monitor = ActivityLifecycleMonitorRegistry.getInstance()

    @Test fun physicalCardTapBackAndToolbarCloseEachDrawBothPhases() {
        assumeTrue(instrumentation.targetContext.pageMotionEnabled())
        if (Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.grantRuntimePermission(
            instrumentation.targetContext.packageName, POST_NOTIFICATIONS,
        )
        val groups = SagerDatabase.groupDao
        val profiles = SagerDatabase.proxyDao
        val selected = DataStore.selectedGroup
        val duration = DataStore.pageTransitionDurationMs
        val layout = DataStore.profileLayoutMode
        val group = groups.createGroup(ProxyGroup(name = "Editor motion fixture", userOrder = groups.nextOrder() ?: 1L))
        try {
            val node = profiles.addProxy(ProxyEntity(groupId = group).putBean(SOCKSBean().apply {
                initializeDefaultValues()
                name = "Editor motion node"
                serverAddress = "192.0.2.11"
                serverPort = 1080
            }))
            DataStore.selectedGroup = group
            DataStore.pageTransitionDurationMs = 1000
            DataStore.profileLayoutMode = 0
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var main: MainActivity
                scenario.onActivity { main = it }
                repeat(2) { pass ->
                    val openFrames = DrawnPhases()
                    val returnFrames = DrawnPhases()
                    var editor: SocksSettingsActivity? = null
                    val callback = ActivityLifecycleCallback { activity, stage ->
                        if (stage == Stage.RESUMED && activity is SocksSettingsActivity) {
                            editor = activity
                            openFrames.watch(activity)
                        }
                    }
                    instrumentation.runOnMainSync {
                        monitor.addLifecycleCallback(callback)
                        returnFrames.watch(main)
                    }
                    try {
                        tap(await("editable node button") {
                            val page = main.supportFragmentManager.fragments.filterIsInstance<ConfigurationFragment>()
                                .firstOrNull { !it.isHidden && it.view != null }
                            val list = page?.getCurrentGroupFragment()?.view?.findViewById<RecyclerView>(R.id.configuration_list)
                            list?.findViewHolderForItemId(node)?.itemView?.findViewById<View>(R.id.edit)
                                ?.takeIf { it.isShown && it.isLaidOut && main.hasWindowFocus() }
                                ?.centerOnScreen()
                        })
                        await("editor fully revealed") {
                            editor?.takeIf {
                                it.hasWindowFocus() && openFrames.sawIncoming && !ConfigurationEditorMotion.blocksTouch(it)
                            }
                        }
                        instrumentation.runOnMainSync { openFrames.assertComplete() }
                        if (pass == 0) {
                            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                        } else {
                            tap(await("editor toolbar X") {
                                val toolbar = editor?.findViewById<Toolbar>(R.id.toolbar) ?: return@await null
                                (0 until toolbar.childCount).map(toolbar::getChildAt).filterIsInstance<ImageButton>()
                                    .firstOrNull { it.isShown && it.drawable === toolbar.navigationIcon }
                                    ?.centerOnScreen()
                            })
                        }
                        await("configuration fully restored") {
                            main.takeIf { it.hasWindowFocus() && returnFrames.sawIncoming && !ConfigurationEditorMotion.blocksTouch(it) }
                        }
                        instrumentation.runOnMainSync {
                            returnFrames.assertComplete()
                            assertEquals(1f, main.findViewById<View>(android.R.id.content).scaleX, 0f)
                        }
                    } finally {
                        instrumentation.runOnMainSync {
                            monitor.removeLifecycleCallback(callback)
                            openFrames.stop()
                            returnFrames.stop()
                            editor?.takeUnless { it.isDestroyed || it.isFinishing }?.finish()
                        }
                    }
                }
            }
        } finally {
            DataStore.profileLayoutMode = layout
            DataStore.pageTransitionDurationMs = duration
            DataStore.selectedGroup = selected
            profiles.deleteByGroup(group)
            groups.deleteById(group)
        }
    }

    @Test fun createProtocolFromManualMenuAndCreateGroupAndRouteDrawEditorHandoffs() {
        assumeTrue(instrumentation.targetContext.pageMotionEnabled())
        if (Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.grantRuntimePermission(
            instrumentation.targetContext.packageName, POST_NOTIFICATIONS,
        )
        val duration = DataStore.pageTransitionDurationMs
        // Reproduce the first open, even if a previous test populated the old display-only key.
        DataStore.profileCacheStore.remove("groupNodeFilterMode")
        try {
            DataStore.pageTransitionDurationMs = 1000
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var main: MainActivity
                scenario.onActivity { main = it }
                for ((action, destination) in listOf(
                    R.id.action_new_socks to SocksSettingsActivity::class.java,
                    R.id.action_new_group to GroupSettingsActivity::class.java,
                    R.id.action_new_route to RouteSettingsActivity::class.java,
                )) {
                    val open = DrawnPhases()
                    val back = DrawnPhases()
                    var editor: ThemedActivity? = null
                    val callback = ActivityLifecycleCallback { target, stage ->
                        if (stage == Stage.RESUMED && target is ThemedActivity && destination.isInstance(target)) {
                            editor = target
                            open.watch(target)
                        }
                    }
                    try {
                        if (action != R.id.action_new_route) {
                            tapPageControl<ConfigurationFragment>(main, R.id.native_topbar_add)
                            if (action == R.id.action_new_socks) tapPopupRow(main, R.id.action_manual_input)
                        } else {
                            tapPageControl<ConfigurationFragment>(main, R.id.compact_navigation_anchor)
                            tapPopupRow(main, R.id.nav_route)
                        }
                        instrumentation.runOnMainSync {
                            monitor.addLifecycleCallback(callback)
                            back.watch(main)
                        }
                        if (action == R.id.action_new_route) tapPageControl<RouteFragment>(main, action)
                        else tapPopupRow(main, action)
                        await("$destination fully revealed") {
                            editor?.takeIf { it.hasWindowFocus() && open.sawIncoming && !ConfigurationEditorMotion.blocksTouch(it) }
                        }
                        instrumentation.runOnMainSync {
                            open.assertComplete()
                            (editor as? GroupSettingsActivity)?.let { groupEditor ->
                                assertFalse("Opening an untouched group must not mark the draft dirty", groupEditor.needSave())
                                assertNull("The filter mode display must not write to the draft store",
                                    DataStore.profileCacheStore.getString("groupNodeFilterMode"))
                            }
                            if (editor is RouteSettingsActivity) {
                                val page = editor!!.supportFragmentManager.fragments
                                    .filterIsInstance<RouteSettingsActivity.MyPreferenceFragmentCompat>().single()
                                val list = page.listView
                                assertTrue(list.adapter is io.nekohasekai.sagernet.widget.SettingsCardAdapter)
                                assertTrue((0 until list.itemDecorationCount).any {
                                    list.getItemDecorationAt(it) is io.nekohasekai.sagernet.widget.SettingsCardDecoration
                                })
                            }
                        }
                        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                        await("return from $destination to its launching page") {
                            main.takeIf { it.hasWindowFocus() && back.sawIncoming && !ConfigurationEditorMotion.blocksTouch(it) &&
                                it.supportFragmentManager.fragments.any { page -> page.isVisible &&
                                    (if (action == R.id.action_new_route) page is RouteFragment else page is ConfigurationFragment) } }
                        }
                        instrumentation.runOnMainSync { back.assertComplete() }
                    } finally {
                        instrumentation.runOnMainSync {
                            monitor.removeLifecycleCallback(callback)
                            open.stop(); back.stop()
                            editor?.takeUnless { it.isFinishing || it.isDestroyed }?.finish()
                        }
                    }
                }
            }
        } finally { DataStore.pageTransitionDurationMs = duration }
    }

    private inline fun <reified P : ToolbarFragment> tapPageControl(main: MainActivity, id: Int) {
        tap(await("${P::class.java.simpleName} ${main.resources.getResourceEntryName(id)}") {
            if (!main.hasWindowFocus() || main.pageSlideTransition.isRunning) return@await null
            main.supportFragmentManager.fragments.filterIsInstance<P>().singleOrNull { it.isVisible }
                ?.view?.findViewById<View>(id)?.readyTapPoint()
        })
    }

    private fun tapPopupRow(main: MainActivity, id: Int) {
        tap(await("focused popup row ${main.resources.getResourceEntryName(id)}") {
            // FlMenu rows live in a separate focusable window, not in the host toolbar's Menu.
            WindowInspectorCompat.getGlobalWindowViews().singleOrNull { it !== main.window.decorView && it.hasWindowFocus() }
                ?.findViewById<View>(id)?.readyTapPoint()
        })
    }

    private fun View.readyTapPoint(): Pair<Float, Float>? {
        if (!isShown || !isEnabled || !isClickable || width <= 0 || height <= 0) return null
        // The popup springs out from its anchor. Don't inject into a still-moving row.
        if (generateSequence(this) { it.parent as? View }.any { it.alpha != 1f || !it.matrix.isIdentity }) return null
        return centerOnScreen()
    }

    private class DrawnPhases {
        private var root: View? = null
        private var sawOutgoing = false
        var sawIncoming = false
            private set
        private var overlapping = false
        private var windowWasTranslucent = false
        private var onDraw: ViewTreeObserver.OnDrawListener? = null

        fun watch(activity: ThemedActivity) {
            root = activity.window.decorView
            onDraw = ViewTreeObserver.OnDrawListener {
                val frame = ConfigurationEditorMotion.lastDrawnFrame(activity) ?: return@OnDrawListener
                if (frame.oldAlpha in 1..254 && frame.oldScale < 1f) sawOutgoing = true
                if (frame.canvasAlpha in 1..254 && frame.newScale > UiPageMotion.MIN_SCALE && frame.newScale < 1f) {
                    sawIncoming = true
                }
                overlapping = overlapping || (frame.oldAlpha > 0 && frame.canvasAlpha < 255)
                windowWasTranslucent = windowWasTranslucent || activity.window.attributes.alpha != 1f || root?.alpha != 1f
            }.also { root?.viewTreeObserver?.addOnDrawListener(it) }
        }

        fun stop() {
            val observer = root?.viewTreeObserver
            if (observer?.isAlive == true) observer.removeOnDrawListener(onDraw)
        }

        fun assertComplete() {
            assertTrue("Departing page did not visibly shrink and fade", sawOutgoing)
            assertTrue("Receiving page did not visibly grow and fade", sawIncoming)
            assertTrue("Missing ☰-style overlap on an opaque window", overlapping)
            assertFalse("Activity surface alpha changed", windowWasTranslucent)
        }
    }

    private fun View.centerOnScreen(): Pair<Float, Float> {
        val position = IntArray(2).also(::getLocationOnScreen)
        return position[0] + width / 2f to position[1] + height / 2f
    }

    private fun tap(point: Pair<Float, Float>) {
        val down = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, point.first, point.second, 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            try { instrumentation.sendPointerSync(event) } finally { event.recycle() }
        }
    }

    private fun <T : Any> await(description: String, condition: () -> T?): T {
        val deadline = SystemClock.uptimeMillis() + 8_000L
        do {
            var value: T? = null
            instrumentation.runOnMainSync { value = condition() }
            value?.let { return it }
            SystemClock.sleep(16)
        } while (SystemClock.uptimeMillis() < deadline)
        throw AssertionError("Timed out waiting for $description")
    }
}
