package io.nekohasekai.sagernet.ui

import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.aidl.ILatencyProbe
import io.nekohasekai.sagernet.aidl.ISagerNetService
import io.nekohasekai.sagernet.aidl.ISagerNetServiceCallback
import io.nekohasekai.sagernet.bg.SagerConnection
import io.nekohasekai.sagernet.bg.BaseService
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.utils.Theme
import io.nekohasekai.sagernet.widget.VpnControlBar
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VpnControlBarInstrumentedTest {
    @Test fun controlFailuresShowDistinctLocalizedReasonsEvenWithoutASnackbar() = runOnMain { bar ->
        bar.renderState(BaseService.State.Connected)
        val readout = bar.findViewById<TextView>(R.id.vpn_bar_delay)
        for (failure in io.nekohasekai.sagernet.bg.proto.ControlProbeFailure.entries) {
            bar.renderLatency(null, failure = failure)
            layout(bar, 320)
            assertEquals(bar.context.getString(failure.label), readout.text.toString())
            assertEquals(0, readout.layout.getEllipsisCount(0))
        }
    }

    @Test fun pendingAndConnectingShowProgressUntilReady() = runOnMain { bar ->
        val status = bar.findViewById<TextView>(R.id.vpn_bar_status)
        bar.renderState(BaseService.State.Stopped, pendingStart = true)
        assertEquals(bar.context.getString(R.string.vpn_bar_connecting), status.text.toString())
        bar.renderState(BaseService.State.Connecting)
        assertEquals(bar.context.getString(R.string.vpn_bar_connecting), status.text.toString())
        bar.renderState(BaseService.State.Connected)
        assertEquals(bar.context.getString(R.string.vpn_bar_connected), status.text.toString())
    }

    @Test fun centerTapDuringStoppingOnlyReachesRefreshAfterTheDelayedCheck() {
        var taps = 0
        ActivityScenario.launch(StunActivity::class.java).use { scenario ->
            lateinit var bar: VpnControlBar
            lateinit var toggle: View
            scenario.onActivity { host ->
                bar = VpnControlBar(host)
                host.setContentView(bar)
                bar.onToggle { taps++ }
                toggle = bar.findViewById(R.id.vpn_bar_toggle)
                bar.renderState(BaseService.State.Stopping)
            }
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            instrumentation.waitForIdleSync()
            scenario.onActivity { tap(bar, toggle) }
            instrumentation.waitForIdleSync()
            scenario.onActivity {
                assertEquals(0, taps)
                bar.renderState(BaseService.State.Stopping, delayed = true)
                assertEquals(bar.context.getString(R.string.vpn_bar_refresh), toggle.contentDescription)
                tap(bar, toggle)
            }
            instrumentation.waitForIdleSync()
            scenario.onActivity { assertEquals(1, taps) }
        }
    }

    @Test fun lostBindingAndOldCallbacksCannotPublishAfterRebind() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            lateinit var binding: android.content.ServiceConnection
            val ctx = object : android.content.ContextWrapper(instrumentation.targetContext) {
                override fun bindService(i: android.content.Intent, conn: android.content.ServiceConnection, flags: Int): Boolean {
                    binding = conn
                    return true
                }
                override fun unbindService(conn: android.content.ServiceConnection) = Unit
            }
            var ready = 0
            var lost = 0
            var states = 0
            val callback = object : SagerConnection.Callback {
                override fun onServiceConnected(service: ISagerNetService) { ready++ }
                override fun onServiceDisconnected() { lost++ }
                override fun stateChanged(state: BaseService.State, profileName: String?, msg: String?) { states++ }
            }
            val connection = SagerConnection(SagerConnection.CONNECTION_ID_MAIN_ACTIVITY_FOREGROUND, true)
            connection.connect(ctx, callback)
            val component = android.content.ComponentName(ctx, StunActivity::class.java)
            val first = FixtureService()
            val retired = binding
            retired.onServiceConnected(component, first)
            val stale = first.listener!!
            retired.onServiceDisconnected(component)
            assertNull(connection.service)
            assertEquals(1, lost)
            connection.disconnect(ctx)
            connection.connect(ctx, callback)
            val second = FixtureService()
            binding.onServiceConnected(component, second)
            stale.stateChanged(BaseService.State.Stopping.ordinal, null, null)
            retired.onServiceDisconnected(component)
            assertEquals(0, states)
            assertEquals(2, ready)
            assertEquals(second, connection.service)
            connection.disconnect(ctx)
        }
    }

    @Test fun activityDiscardsCommandsWhileUnboundAndResyncsAStaleStoppingState() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { host ->
                val service = FixtureService()
                val connection = host.connection
                connection.disconnect(host)
                host.onServiceDisconnected()
                host.toggleVpn()
                assertNull(host.nodeCommandState())
                val status = host.binding.vpnControlBar.findViewById<TextView>(R.id.vpn_bar_status)
                assertEquals(host.getString(R.string.vpn_bar_sync), status.text.toString())

                val fixtureContext = object : android.content.ContextWrapper(host) {
                    override fun bindService(i: android.content.Intent, c: android.content.ServiceConnection, flags: Int): Boolean {
                        c.onServiceConnected(requireNotNull(i.component), service)
                        return true
                    }
                    override fun unbindService(c: android.content.ServiceConnection) = Unit
                }
                try {
                    service.live = BaseService.State.Stopping
                    connection.connect(fixtureContext, host)
                    host.toggleVpn()
                    assertNull(host.nodeCommandState())
                    assertEquals(host.getString(R.string.vpn_bar_stopping), status.text.toString())
                    // Simulate a lost terminal callback. First tap repairs the display only.
                    service.live = BaseService.State.Stopped
                    host.toggleVpn()
                    assertEquals(host.getString(R.string.vpn_bar_idle), status.text.toString())
                    assertEquals(BaseService.State.Stopped, host.nodeCommandState())
                } finally {
                    connection.disconnect(fixtureContext)
                }
            }
        }
    }

    private class FixtureService : ISagerNetService.Stub() {
        var listener: ISagerNetServiceCallback? = null
        var live = BaseService.State.Stopped
        override fun getState() = live.ordinal
        override fun registerCallback(cb: ISagerNetServiceCallback, id: Int) { listener = cb }
        override fun unregisterCallback(cb: ISagerNetServiceCallback) { listener = null }
        override fun getProfileName() = "fixture"
        override fun getServiceMode() = io.nekohasekai.sagernet.Key.MODE_VPN
        override fun isVpnEstablished() = false
        override fun isRestartPending() = false
        override fun getControlProbeSession() = 0L
        override fun getServiceGeneration() = 0L
        override fun createLatencyProbe(session: Long): ILatencyProbe? = null
        override fun queryExitReport(profileId: Long): ByteArray? = null
    }

    @Test fun proxyOnlyDoesNotClaimToBeAVpn() = runOnMain { bar ->
        val status = bar.findViewById<TextView>(R.id.vpn_bar_status)
        val toggle = bar.findViewById<View>(R.id.vpn_bar_toggle)
        bar.renderState(BaseService.State.Stopped, proxyOnly = true)
        assertEquals(bar.context.getString(R.string.vpn_bar_proxy_start), toggle.contentDescription)
        bar.renderState(BaseService.State.Connected, proxyOnly = true)
        assertEquals(bar.context.getString(R.string.service_mode_proxy), status.text.toString())
        assertEquals(bar.context.getString(R.string.vpn_bar_proxy_stop), toggle.contentDescription)
        bar.renderState(BaseService.State.Connected)
        assertEquals(bar.context.getString(R.string.vpn_bar_connected), status.text.toString())
        assertEquals(bar.context.getString(R.string.vpn_bar_stop), toggle.contentDescription)
    }

    @Test fun ratesKeepTheirColumnsAndStatusAlignsWithMilliseconds() = runOnMain { bar ->
        bar.renderState(BaseService.State.Connected)
        for (width in listOf(320, 360, 412, 600)) {
            var arrowX: Int? = null
            val arrowDown = bar.findViewById<TextView>(R.id.vpn_bar_down_arrow)
            val arrowUp = bar.findViewById<TextView>(R.id.vpn_bar_up_arrow)
            for ((bytes, unit) in listOf(null to "kB/s", 0L to "kB/s", 487200L to "kB/s",
                999949L to "kB/s", 1000000L to "MB/s", 19711600L to "MB/s", 60500000L to "MB/s",
                2500000000L to "GB/s", Long.MAX_VALUE to "EB/s")) {
                bar.renderSpeed(100L, bytes)
                bar.renderLatency(76)
                layout(bar, width)
                val downX = leftOf(arrowDown, bar)
                assertEquals(downX, leftOf(arrowUp, bar))
                arrowX?.let { assertEquals(it, downX) }
                arrowX = downX
                val row = arrowDown.parent as ViewGroup
                val rate = row.getChildAt(1) as TextView
                val upRate = (arrowUp.parent as ViewGroup).getChildAt(1) as TextView
                assertEquals("▼", arrowDown.text.toString())
                assertEquals("▲", arrowUp.text.toString())
                assertEquals(unit, rate.text.toString().substringAfter(' '))
                assertEquals(leftOf(rate, bar), leftOf(upRate, bar))
                val gap = (8 * bar.resources.displayMetrics.density).roundToInt()
                val netGap = rate.left + rate.layout.getLineLeft(0) - arrowDown.left - arrowDown.layout.getLineRight(0)
                assertTrue(abs(netGap - gap) <= 2)
                val toggle = bar.findViewById<View>(R.id.vpn_bar_toggle)
                assertTrue(leftOf(row, bar) + row.width <= leftOf(toggle, bar))
                assertTrue("$width dp: ${rate.text} must fit", rate.layout.lineCount == 1 &&
                    rate.layout.getEllipsisCount(0) == 0 && rate.paint.measureText(rate.text.toString()) <= rate.width + 1)
                val status = bar.findViewById<TextView>(R.id.vpn_bar_status)
                assertTrue(leftOf(status, bar) >= leftOf(toggle, bar) + toggle.width)
            }
            val delay = bar.findViewById<TextView>(R.id.vpn_bar_delay)
            val dot = bar.findViewById<View>(R.id.vpn_bar_status_dot)
            for (ms in listOf(1287, 28765, 76)) {
                bar.renderLatency(ms)
                layout(bar, width)
                assertEquals("$ms ms", delay.text.toString())
                assertEquals("$width dp: $ms ms must fit", 0, delay.layout.getEllipsisCount(0))
                val dotEnd = leftOf(dot, bar) + dot.width
                val delayEnd = leftOf(delay, bar) + delay.layout.getLineRight(0)
                assertTrue("$ms ms should end at the right edge of the status dot", abs(dotEnd - delayEnd) <= 2)
            }
        }
    }

    @Test fun idleToggleDrawsTheSelectedThemeInBothModes() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val context = instrumentation.targetContext
            val oldSelection = DataStore.appTheme
            try {
                DataStore.appTheme = Theme.BLUE
                val blue = context.resources.getIntArray(R.array.material_colors)[Theme.BLUE - 1]
                for (mode in listOf(Configuration.UI_MODE_NIGHT_NO, Configuration.UI_MODE_NIGHT_YES)) {
                    val config = Configuration(context.resources.configuration).apply {
                        uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or mode
                    }
                    val bar = VpnControlBar(context.createConfigurationContext(config))
                    layout(bar, 360)
                    val toggle = bar.findViewById<View>(R.id.vpn_bar_toggle)
                    val bitmap = Bitmap.createBitmap(toggle.width, toggle.height, Bitmap.Config.ARGB_8888)
                    try {
                        toggle.draw(Canvas(bitmap))
                        assertEquals(blue, bitmap.getPixel(toggle.width / 4, toggle.height / 2))
                        assertEquals(Color.BLACK, bitmap.getPixel(toggle.width / 2, toggle.height / 2))
                    } finally {
                        bitmap.recycle()
                    }
                }
            } finally {
                DataStore.appTheme = oldSelection
            }
        }
    }

    @Test fun latencyWaitsForBothTheFirstDrawAndTheResult() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        lateinit var bar: VpnControlBar
        lateinit var delay: TextView
        lateinit var indicator: ImageView
        var indicatorVisibleAt100ms = false
        instrumentation.runOnMainSync {
            bar = VpnControlBar(instrumentation.targetContext)
            bar.renderState(BaseService.State.Connected)
            bar.renderLatency(120)
            layout(bar, 360)
            delay = bar.findViewById(R.id.vpn_bar_delay)
            indicator = bar.findViewById(R.id.vpn_bar_delay_indicator)
            val dot = bar.findViewById<View>(R.id.vpn_bar_status_dot)
            val slot = delay.parent as View
            val slotTop = topOf(slot, bar)
            val slotHeight = slot.height
            bar.onTest {
                bar.renderLatency(null, checking = true)
                bar.renderLatency(60)
            }
            bar.findViewById<View>(R.id.vpn_bar_readouts).performClick()
            layout(bar, 360)
            assertEquals(View.INVISIBLE, delay.visibility)
            assertEquals(View.VISIBLE, indicator.visibility)
            assertEquals(slotTop, topOf(slot, bar))
            assertEquals(slotHeight, slot.height)
            assertEquals(leftOf(dot, bar) + dot.width, leftOf(indicator, bar) + indicator.width)
            drawIndicator(indicator)
            assertEquals(View.INVISIBLE, delay.visibility)
            Handler(Looper.getMainLooper()).postDelayed({
                indicatorVisibleAt100ms = indicator.visibility == View.VISIBLE && delay.visibility == View.INVISIBLE
            }, 100L)
        }
        SystemClock.sleep(200)
        instrumentation.runOnMainSync {
            assertTrue(indicatorVisibleAt100ms)
            assertEquals("60 ms", delay.text.toString())
            assertEquals(View.VISIBLE, delay.visibility)
            assertEquals(View.INVISIBLE, indicator.visibility)
            bar.renderLatency(null, checking = true)
            drawIndicator(indicator)
        }
        SystemClock.sleep(400)
        instrumentation.runOnMainSync {
            assertEquals(View.VISIBLE, indicator.visibility)
            bar.renderLatency(400)
            assertEquals("400 ms", delay.text.toString())
            assertEquals(View.VISIBLE, delay.visibility)
            assertEquals(View.INVISIBLE, indicator.visibility)
            bar.renderLatency(null, checking = true)
            drawIndicator(indicator)
            bar.renderLatency(70)
            bar.renderState(BaseService.State.Stopped)
            assertEquals("-- ms", delay.text.toString())
            assertEquals(View.INVISIBLE, indicator.visibility)
        }
        SystemClock.sleep(200)
        instrumentation.runOnMainSync { assertEquals("-- ms", delay.text.toString()) }
    }

    private fun drawIndicator(indicator: ImageView) {
        val bitmap = Bitmap.createBitmap(indicator.width, indicator.height, Bitmap.Config.ARGB_8888)
        try {
            indicator.draw(Canvas(bitmap))
        } finally {
            bitmap.recycle()
        }
    }

    @Test fun panelOverlapsFullHeightFragmentHolder() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val root = LayoutInflater.from(activity).inflate(R.layout.layout_main, null) as ViewGroup
                val holder = root.findViewById<View>(R.id.fragment_holder)
                val bar = root.findViewById<VpnControlBar>(R.id.vpn_control_bar)
                val panel = bar.findViewById<View>(R.id.vpn_bar_readouts)
                val density = root.resources.displayMetrics.density
                val width = (600 * density).roundToInt()
                val height = (400 * density).roundToInt()
                root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
                root.layout(0, 0, width, height)

                assertEquals(height, holder.height)
                assertEquals(holder.parent, bar.parent)
                assertEquals(height, bar.bottom)
                assertEquals((440 * density).roundToInt(), panel.width)
                assertTrue(bar.width < width)
                assertTrue(topOf(panel, root) < topOf(holder, root) + holder.height)
                assertNull(bar.background)
            }
        }
    }

    @Test fun statusAndSpeedTapTestLatencyWhileCenterOnlyToggles() {
        val main = Handler(Looper.getMainLooper())
        fun onUi(action: () -> Unit) {
            val task = java.util.concurrent.FutureTask<Unit> { action() }
            main.post(task)
            task.get(10, java.util.concurrent.TimeUnit.SECONDS)
        }
        var tests = 0
        var toggles = 0
        ActivityScenario.launch(StunActivity::class.java).use { scenario ->
            lateinit var bar: VpnControlBar
            scenario.onActivity { activity ->
                bar = VpnControlBar(activity)
                activity.setContentView(bar)
                bar.onTest { tests++ }
                bar.onToggle { toggles++ }
                bar.renderState(BaseService.State.Connected)
                layout(bar, 360)
                assertNull(bar.findViewById<View>(R.id.vpn_bar_toggle).background)
            }
            for (id in listOf(R.id.vpn_bar_status, R.id.vpn_bar_up_arrow, R.id.vpn_bar_toggle)) {
                onUi { tap(bar, bar.findViewById(id)) }
            }
            // View posts performClick on this looper. A subsequent message observes it
            // without requiring the whole animated window's event queue to go idle.
            onUi {
                assertEquals(2, tests)
                assertEquals(1, toggles)
                bar.renderState(BaseService.State.Stopped)
                tap(bar, bar.findViewById(R.id.vpn_bar_up_arrow))
            }
            onUi { assertEquals(2, tests) }
        }
    }

    @Test fun stoppedReadoutsConsumeTouchBeforeItReachesTheNodeCard() {
        var nodeClicks = 0
        var starts = 0
        var tests = 0
        ActivityScenario.launch(StunActivity::class.java).use { scenario ->
            lateinit var root: android.widget.FrameLayout
            lateinit var bar: VpnControlBar
            scenario.onActivity { host ->
                root = android.widget.FrameLayout(host)
                bar = VpnControlBar(host)
                root.addView(View(host).apply { setOnClickListener { nodeClicks++ } },
                    android.widget.FrameLayout.LayoutParams(-1, -1))
                root.addView(bar, android.widget.FrameLayout.LayoutParams(-1, -2, android.view.Gravity.BOTTOM))
                bar.onTest { tests++ }
                bar.onToggle { starts++ }
                bar.renderState(BaseService.State.Stopped)
                host.setContentView(root)
            }
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            for (id in listOf(R.id.vpn_bar_up_arrow, R.id.vpn_bar_status, R.id.vpn_bar_toggle)) {
                instrumentation.waitForIdleSync()
                scenario.onActivity {
                    assertTrue(bar.isLaidOut)
                    tap(root, bar.findViewById(id))
                }
            }
            instrumentation.waitForIdleSync()
        }
        assertEquals(0, nodeClicks)
        assertEquals(0, tests)
        assertEquals(1, starts)
    }

    private fun runOnMain(test: (VpnControlBar) -> Unit) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val context = instrumentation.targetContext
            val config = Configuration(context.resources.configuration).apply {
                setLocale(Locale.SIMPLIFIED_CHINESE)
                fontScale = 1f
            }
            test(VpnControlBar(context.createConfigurationContext(config)))
        }
    }

    private fun layout(bar: VpnControlBar, widthDp: Int) {
        val width = (widthDp * bar.resources.displayMetrics.density).roundToInt()
        bar.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), 0)
        bar.layout(0, 0, width, bar.measuredHeight)
    }

    private fun leftOf(child: View, root: View): Int =
        if (child === root) 0 else child.left + leftOf(child.parent as View, root)

    private fun topOf(child: View, root: View): Int =
        if (child === root) 0 else child.top + topOf(child.parent as View, root)

    private fun tap(bar: View, child: View) {
        val t = SystemClock.uptimeMillis()
        val x = leftOf(child, bar) + child.width / 2f
        val y = topOf(child, bar) + child.height / 2f
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            MotionEvent.obtain(t, t, action, x, y, 0).also { event ->
                bar.dispatchTouchEvent(event)
                event.recycle()
            }
        }
    }
}
