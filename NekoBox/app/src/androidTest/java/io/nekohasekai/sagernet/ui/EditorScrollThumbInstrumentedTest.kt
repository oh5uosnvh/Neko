package io.nekohasekai.sagernet.ui

import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.text.InputType
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.doOnPreDraw
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.material.snackbar.Snackbar
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.widget.useCardSurface
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

@RunWith(AndroidJUnit4::class)
class EditorScrollThumbInstrumentedTest {
    @Test fun conversionNoticeSurfaceUsesDayAndNightColors() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val base = instrumentation.targetContext
            val fills = listOf(Configuration.UI_MODE_NIGHT_NO, Configuration.UI_MODE_NIGHT_YES).map { mode ->
                val config = Configuration(base.resources.configuration)
                config.uiMode = (config.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or mode
                val context = ContextThemeWrapper(base.createConfigurationContext(config), R.style.Theme_SagerNet)
                val parent = FrameLayout(context).apply { id = android.R.id.content }
                val notice = Snackbar.make(parent, "Fixture", Snackbar.LENGTH_LONG).useCardSurface()
                val text = notice.view.findViewById<TextView>(com.google.android.material.R.id.snackbar_text)
                assertEquals(context.editorColor(R.color.vpn_bar_text), text.currentTextColor)
                val fill = (notice.view.background as GradientDrawable).color!!.defaultColor
                assertEquals(context.editorColor(R.color.vpn_bar_panel), fill)
                fill
            }
            assertFalse(fills[0] == fills[1])
        }
    }
    @Test fun thumbOwnsOnlyItsDragAndReportsLogicalLinesWhileHeld() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val context = ContextThemeWrapper(instrumentation.targetContext, R.style.Theme_SagerNet)
            val host = View(context).apply { layout(0, 0, context.editorDp(300), context.editorDp(400)) }
            var scrollY = 0
            val labels = mutableListOf<String>()
            // Simulate five visual rows over three logical lines, with lines 1 and 2 wrapped.
            val lines = EditorLogicalLines("wrapped one\nwrapped two\nthree")
            val rowStarts = intArrayOf(0, 8, 12, 20, 24)
            val thumb = EditorScrollThumb(host, { 0 }, { host.height }, { 6000 }, { scrollY }, { scrollY = it }) {
                val row = (it * rowStarts.size).toInt().coerceAtMost(rowStarts.lastIndex)
                "${lines.lineAt(rowStarts[row])}/${lines.count}".also(labels::add)
            }
            val bitmap = Bitmap.createBitmap(host.width, host.height, Bitmap.Config.ARGB_8888)
            try {
                val canvas = Canvas(bitmap)
                val down = SystemClock.uptimeMillis()
                val x = host.width - context.editorDp(4)
                val y = context.editorDp(16)
                val badgeX = host.width - context.editorDp(17)
                fun touch(action: Int, touchX: Float, y: Float): Boolean {
                    val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, touchX, y, 0)
                    return try { thumb.onTouchEvent(event) } finally { event.recycle() }
                }

                thumb.draw(canvas)
                assertTrue(labels.isEmpty())
                assertEquals(context.editorDp(2) + context.editorDp(8) + context.editorDp(6), thumb.contentInset)
                assertEquals(thumb.accent, bitmap.getPixel(x, y))
                assertEquals(Color.TRANSPARENT, bitmap.getPixel(badgeX, y))
                assertFalse(touch(MotionEvent.ACTION_DOWN, badgeX.toFloat(), y.toFloat()))
                assertFalse(touch(MotionEvent.ACTION_MOVE, x.toFloat(), context.editorDp(20).toFloat()))
                assertFalse(touch(MotionEvent.ACTION_DOWN, x.toFloat(), host.height / 2f))
                assertTrue(touch(MotionEvent.ACTION_DOWN, x.toFloat(), y.toFloat()))
                thumb.draw(canvas)
                assertEquals(context.editorColor(R.color.vpn_bar_panel), bitmap.getPixel(badgeX, y))
                assertTrue(touch(MotionEvent.ACTION_MOVE, x.toFloat(), y + host.height / 4f))
                thumb.draw(canvas)
                assertTrue(touch(MotionEvent.ACTION_MOVE, x.toFloat(), y + host.height / 2f))
                thumb.draw(canvas)
                assertTrue(touch(MotionEvent.ACTION_MOVE, x.toFloat(), (y + host.height).toFloat()))
                thumb.draw(canvas)
                assertEquals(6000, scrollY)
                assertTrue(touch(MotionEvent.ACTION_UP, x.toFloat(), (y + host.height).toFloat()))
                thumb.draw(canvas)
                assertEquals(listOf("1/3", "1/3", "2/3", "3/3"), labels)

                scrollY = 0
                assertTrue(touch(MotionEvent.ACTION_DOWN, x.toFloat(), y.toFloat()))
                assertTrue(touch(MotionEvent.ACTION_CANCEL, x.toFloat(), y.toFloat()))
                bitmap.eraseColor(Color.TRANSPARENT)
                thumb.draw(canvas)
                assertEquals(Color.TRANSPARENT, bitmap.getPixel(badgeX, y))
                assertEquals(4, labels.size)
            } finally {
                bitmap.recycle()
            }
        }
    }

    @Test fun framedInputsKeepTheEdgeThumbWithoutALineBadge() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val context = ContextThemeWrapper(instrumentation.targetContext, R.style.Theme_SagerNet)
            val width = context.editorDp(300)
            val height = context.editorDp(180)
            val input = SheetEditText(context).apply {
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
                setSingleLine(false)
                setHorizontallyScrolling(false)
                isVerticalScrollBarEnabled = false
                gravity = Gravity.TOP
                background = null
                setPadding(context.editorDp(10), context.editorDp(12), thumbInset, context.editorDp(12))
                setText(List(100) { "Fixture line" }.joinToString("\n"))
                setSelection(0)
                measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
                layout(0, 0, width, height)
                resetScroll()
            }
            val x = width - context.editorDp(6)
            val y = input.compoundPaddingTop + context.editorDp(15)
            val idle = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val held = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            try {
                val start = SystemClock.uptimeMillis()
                fun touch(action: Int, touchY: Float): Boolean {
                    val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, x.toFloat(), touchY, 0)
                    return try { input.onTouchEvent(event) } finally { event.recycle() }
                }
                assertTrue(input.paddingRight <= context.editorDp(18))
                input.draw(Canvas(idle))
                assertEquals(input.accent, idle.getPixel(x, y))
                assertTrue(touch(MotionEvent.ACTION_DOWN, y.toFloat()))
                input.draw(Canvas(held))
                assertTrue("Holding an ordinary field's thumb does not add a badge", idle.sameAs(held))
                assertTrue(touch(MotionEvent.ACTION_MOVE, (y + height).toFloat()))
                assertTrue(input.scrollY > 0)
                assertTrue(touch(MotionEvent.ACTION_UP, (y + height).toFloat()))
                assertFalse(input.hasFocus())
                assertEquals(0, input.selectionStart)
            } finally {
                held.recycle()
                idle.recycle()
            }
        }
    }

    @Test fun editorAndLogThumbsFadeAndReturnAfterNativeScrolling() {
        ActivityScenario.launch(StunActivity::class.java).use { scenario ->
            lateinit var input: SheetEditText
            lateinit var log: AccentScrollView
            val laidOut = CountDownLatch(1)
            val faded = CountDownLatch(1)
            fun thumbVisible(host: View): Boolean {
                val bitmap = Bitmap.createBitmap(host.width, host.height, Bitmap.Config.ARGB_8888)
                return try {
                    val canvas = Canvas(bitmap)
                    canvas.translate(-host.scrollX.toFloat(), -host.scrollY.toFloat())
                    host.draw(canvas)
                    val x = host.width - host.context.editorDp(8)
                    (0 until host.height).any { bitmap.getPixel(x, it) != Color.TRANSPARENT }
                } finally { bitmap.recycle() }
            }
            scenario.onActivity { activity ->
                val context = ContextThemeWrapper(activity, R.style.Theme_SagerNet)
                val text = List(100) { "Fixture line" }.joinToString("\n")
                input = SheetEditText(context).apply {
                    background = null
                    setSingleLine(false)
                    isVerticalScrollBarEnabled = false
                    setPadding(0, 0, thumbInset, 0)
                    setText(text)
                }
                log = AccentScrollView(context).apply {
                    setPadding(0, 0, context.editorDp(20), 0)
                    addView(TextView(context).apply { this.text = text })
                }
                activity.setContentView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(input, LinearLayout.LayoutParams(-1, context.editorDp(120)))
                    addView(log, LinearLayout.LayoutParams(-1, context.editorDp(120)))
                })
                log.doOnPreDraw { laidOut.countDown() }
            }
            assertTrue(laidOut.await(4, TimeUnit.SECONDS))
            scenario.onActivity {
                for (view in listOf(input, log)) {
                    view.scrollTo(0, 72)
                    assertTrue("Thumb not visible after scroll", thumbVisible(view))
                }
                log.postDelayed({ faded.countDown() }, 1600L)
            }
            assertTrue(faded.await(5, TimeUnit.SECONDS))
            scenario.onActivity {
                for (view in listOf(input, log)) {
                    assertFalse("Idle thumb still visible", thumbVisible(view))
                    view.scrollTo(0, 144)
                    assertTrue("Thumb did not redisplay", thumbVisible(view))
                }
            }
        }
    }
}
