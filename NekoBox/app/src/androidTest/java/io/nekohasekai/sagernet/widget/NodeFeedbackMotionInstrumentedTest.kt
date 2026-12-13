package io.nekohasekai.sagernet.widget

import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.Choreographer
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.doOnPreDraw
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import io.nekohasekai.sagernet.ui.StunActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 26)
class NodeFeedbackMotionInstrumentedTest {
    @Test fun addressGlyphsKeepTheirProportionsWhileTheRowResizes() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val endpoint = "192.0.2.177:10000"
            val context = instrumentation.targetContext
            val rowHeight = context.resources.getDimensionPixelSize(
                io.nekohasekai.sagernet.R.dimen.profile_card_address_row_height,
            )
            val label = EndpointTextView(context).apply {
                text = endpoint
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, rowHeight / 2f)
            }
            fun drawAtHeight(height: Int) {
                val width = rowHeight * 10
                label.measure(
                    View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
                )
                label.layout(0, 0, width, height)
                val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                try {
                    label.draw(Canvas(bitmap))
                } finally {
                    bitmap.recycle()
                }
            }
            drawAtHeight(rowHeight)
            assertEquals(1f, label.renderedScale, 0f)
            drawAtHeight(rowHeight / 3)
            assertEquals(1f, label.renderedScale, 0f)
            assertEquals(endpoint, label.renderedLayout?.text?.toString())
            assertEquals(endpoint, label.text.toString())
        }
    }

    @Test fun addressHeightFinishesBeforeFadeAndPrivacyClearsImmediately() = withMotion {
        ActivityScenario.launch(StunActivity::class.java).use { scenario ->
            lateinit var motion: NodeAddressMotion
            lateinit var row: FrameLayout
            lateinit var label: TextView
            var middleHeight = false
            var fadedAtFullHeight = false
            val done = CountDownLatch(1)
            val laidOut = CountDownLatch(1)
            scenario.onActivity { activity ->
                val host = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
                row = FrameLayout(activity)
                label = TextView(activity)
                row.addView(label, FrameLayout.LayoutParams(-1, -1))
                host.addView(row, LinearLayout.LayoutParams(-1, 80))
                motion = NodeAddressMotion(row, label)
                motion.bind(null, animate = false)
                activity.setContentView(host)
                host.doOnPreDraw { laidOut.countDown() }
            }
            assertTrue(laidOut.await(4, TimeUnit.SECONDS))
            scenario.onActivity {
                motion.bind("example.invalid:443", animate = true)
                assertEquals(0, row.layoutParams.height)
                assertEquals(0f, label.alpha, 0f)
                fun observe(frame: Long) {
                    if (row.layoutParams.height in 1..79 && label.alpha == 0f) middleHeight = true
                    if (row.layoutParams.height == 80 && label.alpha in .01f.. .99f) fadedAtFullHeight = true
                    if (label.alpha == 1f && frame > 0L) done.countDown()
                    else Choreographer.getInstance().postFrameCallback(::observe)
                }
                Choreographer.getInstance().postFrameCallback(::observe)
            }
            assertTrue(done.await(4, TimeUnit.SECONDS))
            scenario.onActivity {
                assertTrue(middleHeight && fadedAtFullHeight)
                assertEquals("example.invalid:443", label.text.toString())
                motion.bind(null, animate = true)
                assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, label.importantForAccessibility)
                motion.bind(null, animate = false)
                assertEquals("", label.text.toString())
                assertEquals(View.GONE, row.visibility)
                assertEquals(80, row.layoutParams.height)
            }
        }
    }

    @Test fun contentIsCurrentImmediatelyAndDetachClearsVisualSwap() = withMotion {
        ActivityScenario.launch(StunActivity::class.java).use { scenario ->
            lateinit var root: FrameLayout
            lateinit var label: TextView
            lateinit var host: FrameLayout
            val laidOut = CountDownLatch(1)
            scenario.onActivity { activity ->
                root = FrameLayout(activity)
                host = FrameLayout(activity)
                label = TextView(activity).apply { text = "old" }
                host.addView(label, FrameLayout.LayoutParams(-2, -2))
                root.addView(host, FrameLayout.LayoutParams(180, 44))
                activity.setContentView(root)
                label.doOnPreDraw { laidOut.countDown() }
            }
            assertTrue(laidOut.await(4, TimeUnit.SECONDS))
            scenario.onActivity {
                val swap = ContentSwap(host)
                swap.change(label, label) { label.text = "new" }
                assertEquals("new", label.text.toString())
                assertEquals(0f, label.alpha, 0f)
                swap.change(label, label) { label.text = "latest" }
                assertEquals("latest", label.text.toString())
                root.removeView(host)
                assertEquals(1f, label.alpha, 0f)
                assertEquals(1f, label.scaleX, 0f)
            }
        }
    }

    @Test fun oldColumnsShrinkAndFadeBeforeNewColumnsGrowAndNeighboursAnimate() = withMotion {
        ActivityScenario.launch(StunActivity::class.java).use { scenario ->
            lateinit var list: ConfigurationNodeList
            val adapter = Cards()
            val laidOut = CountDownLatch(1)
            val changed = CountDownLatch(1)
            val animated = CountDownLatch(1)
            val removal = CountDownLatch(1)
            val insertion = CountDownLatch(1)
            var firstAlpha = 1f
            var firstScale = 1f
            var left = -1
            var outgoing = false
            var incoming = false
            var removedMoved = false
            var insertedMoved = false
            scenario.onActivity { activity ->
                list = ConfigurationNodeList(activity).apply {
                    layoutManager = LinearLayoutManager(activity)
                    itemAnimator = NodeCardAnimator()
                    this.adapter = adapter
                }
                activity.setContentView(list)
                list.doOnPreDraw { laidOut.countDown() }
            }
            assertTrue(laidOut.await(4, TimeUnit.SECONDS))
            scenario.onActivity {
                list.transitionLayout {
                    assertEquals(0f, list.alpha, 0f)
                    list.layoutManager = GridLayoutManager(list.context, 2)
                    list.doOnPreDraw {
                        firstAlpha = list.alpha
                        firstScale = list.scaleX
                        left = list.findViewHolderForItemId(2)!!.itemView.left
                        changed.countDown()
                    }
                }
                assertTrue(list.layoutManager !is GridLayoutManager)
                fun observe(frame: Long) {
                    val grid = list.layoutManager is GridLayoutManager
                    if (list.alpha in .01f.. .99f && list.scaleX in ContentMotion.MIN_SCALE.. .99f) {
                        if (grid) incoming = true else outgoing = true
                    }
                    if (grid && list.alpha == 1f && frame > 0L) animated.countDown()
                    else Choreographer.getInstance().postFrameCallback(::observe)
                }
                Choreographer.getInstance().postFrameCallback(::observe)
            }
            assertTrue(changed.await(4, TimeUnit.SECONDS))
            assertEquals(0f, firstAlpha, 0f)
            assertEquals(ContentMotion.MIN_SCALE, firstScale, 0f)
            assertTrue(left > 0)
            assertTrue(animated.await(4, TimeUnit.SECONDS))
            assertTrue(outgoing && incoming)
            scenario.onActivity {
                adapter.ids.removeAt(0)
                adapter.notifyItemRemoved(0)
                list.doOnPreDraw {
                    val next = list.findViewHolderForItemId(2)!!.itemView
                    removedMoved = list.itemAnimator?.isRunning == true && next.translationX > 0f
                    list.itemAnimator!!.isRunning { removal.countDown() }
                }
            }
            assertTrue(removal.await(4, TimeUnit.SECONDS))
            assertTrue(removedMoved)
            scenario.onActivity {
                adapter.ids.add(0, 1L)
                adapter.notifyItemInserted(0)
                list.doOnPreDraw {
                    val restored = list.findViewHolderForItemId(1L)!!.itemView
                    assertEquals(0f, restored.alpha, 0f)
                    assertEquals(ContentMotion.MIN_SCALE, restored.scaleX, 0f)
                    val next = list.findViewHolderForItemId(2)!!.itemView
                    insertedMoved = list.itemAnimator?.isRunning == true && next.translationX < 0f
                    list.itemAnimator!!.isRunning { insertion.countDown() }
                }
            }
            assertTrue(insertion.await(4, TimeUnit.SECONDS))
            scenario.onActivity {
                assertTrue(insertedMoved)
                assertEquals(1f, list.findViewHolderForItemId(1L)!!.itemView.scaleX, 0f)
                assertEquals(0f, list.findViewHolderForItemId(2)!!.itemView.translationX, 0f)
                assertEquals(1f, list.alpha, 0f)
                assertEquals(1f, list.scaleX, 0f)
                // Reversing a pending switch should leave the current page in place.
                list.transitionLayout { error("Cancelled mode change") }
                list.finishLayoutChange()
                assertEquals(1f, list.alpha, 0f)
                assertEquals(1f, list.scaleX, 0f)
            }
        }
    }

    @Test fun expandedThumbHitAreaOwnsOnlyVisibleStreamsAndFadesAfterRelease() = withMotion {
        ActivityScenario.launch(StunActivity::class.java).use { scenario ->
            lateinit var list: AccentScrollRecyclerView
            lateinit var host: FrameLayout
            var parentInterceptDisallowed = false
            var contentTouches = 0
            var density = 1f
            var downTime = 0L
            val laidOut = CountDownLatch(1)
            val held = CountDownLatch(1)
            val faded = CountDownLatch(1)
            var trackTop = 0
            val background = 0xff010203.toInt()
            fun thumbVisible(): Boolean {
                val bitmap = Bitmap.createBitmap(list.width, list.height, Bitmap.Config.ARGB_8888)
                return try {
                    list.draw(Canvas(bitmap))
                    val x = (list.width - 6 * density).toInt()
                    (0 until list.height).any { y -> bitmap.getPixel(x, y) != background }
                } finally { bitmap.recycle() }
            }
            fun touch(action: Int, y: Float, x: Float = list.width - 17 * density): Boolean {
                val now = SystemClock.uptimeMillis()
                if (action == MotionEvent.ACTION_DOWN) downTime = now
                val event = MotionEvent.obtain(downTime, now, action, x, y, 0)
                return try { host.dispatchTouchEvent(event) } finally { event.recycle() }
            }
            scenario.onActivity { activity ->
                density = activity.resources.displayMetrics.density
                trackTop = (60 * density).toInt()
                // Route and Group pages only leave 8dp beside their cards.
                val gutter = (8 * density).toInt()
                host = object : FrameLayout(activity) {
                    override fun requestDisallowInterceptTouchEvent(disallowIntercept: Boolean) {
                        parentInterceptDisallowed = disallowIntercept
                        super.requestDisallowInterceptTouchEvent(disallowIntercept)
                    }
                }
                list = object : AccentScrollRecyclerView(activity) {
                    override fun onTouchEvent(event: MotionEvent): Boolean {
                        if (event.actionMasked == MotionEvent.ACTION_DOWN) contentTouches++
                        return super.onTouchEvent(event)
                    }
                }.apply {
                    setBackgroundColor(background)
                    setPadding(gutter, trackTop, gutter, 0)
                    layoutManager = LinearLayoutManager(activity)
                    adapter = Cards()
                }
                host.addView(list, FrameLayout.LayoutParams(-1, (240 * density).toInt()))
                activity.setContentView(host)
                list.doOnPreDraw { laidOut.countDown() }
            }
            assertTrue(laidOut.await(4, TimeUnit.SECONDS))
            scenario.onActivity {
                // Reset the idle timer; synchronization after first pre-draw may be slow.
                list.scrollBy(0, 1)
                list.scrollBy(0, -1)
                assertTrue("Thumb didn't redisplay after scrolling", thumbVisible())
                if (android.os.Build.VERSION.SDK_INT >= 29) {
                    val grip = list.systemGestureExclusionRects.single()
                    assertTrue(grip.contains(list.width - 1, trackTop))
                    assertFalse(grip.contains(list.width - 1, list.height - 1))
                }
                val extendedY = trackTop - 9 * density
                assertTrue(touch(MotionEvent.ACTION_DOWN, extendedY))
                assertTrue("Expanded hit area must actually grab the thumb", parentInterceptDisallowed)
                assertEquals(0, contentTouches)
                list.postDelayed({ held.countDown() }, 1200L)
            }
            assertTrue(held.await(4, TimeUnit.SECONDS))
            scenario.onActivity {
                // A held thumb stays visible beyond the inactivity interval.
                assertTrue("Thumb faded while held", thumbVisible())
                assertTrue(touch(MotionEvent.ACTION_MOVE, trackTop + 12 * density, list.width / 2f))
                assertTrue("Dragging must scroll the list", list.canScrollVertically(-1))
                assertEquals(0, contentTouches)
                assertTrue(touch(MotionEvent.ACTION_CANCEL, trackTop + 12 * density))
                assertFalse(parentInterceptDisallowed)
                list.postDelayed({ faded.countDown() }, 1500L)
            }
            assertTrue(faded.await(5, TimeUnit.SECONDS))
            scenario.onActivity {
                assertFalse(thumbVisible())
                if (android.os.Build.VERSION.SDK_INT >= 29) assertTrue(list.systemGestureExclusionRects.isEmpty())
                touch(MotionEvent.ACTION_DOWN, trackTop + 24 * density)
                touch(MotionEvent.ACTION_UP, trackTop + 24 * density)
                assertEquals(1, contentTouches)
                list.scrollBy(0, 100)
                assertTrue(thumbVisible())
                list.setPageThumbSuppressed(true)
                assertFalse("Pager motion must hide the thumb immediately", thumbVisible())
                list.scrollBy(0, 1)
                assertFalse("Offscreen list updates must not resurrect the thumb", thumbVisible())
                if (android.os.Build.VERSION.SDK_INT >= 29) assertTrue(list.systemGestureExclusionRects.isEmpty())
                list.setPageThumbSuppressed(false)
                assertFalse("Settling on a page must not flash the thumb", thumbVisible())
                list.scrollBy(0, 1)
                assertTrue("Vertical scrolling on the settled group should wake the thumb", thumbVisible())
            }
        }
    }

    private class Cards : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        val ids = (1L..16L).toMutableList()
        init { setHasStableIds(true) }
        override fun getItemCount() = ids.size
        override fun getItemId(position: Int) = ids[position]
        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) = Unit
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder =
            object : RecyclerView.ViewHolder(View(parent.context).apply {
                layoutParams = RecyclerView.LayoutParams(-1, 80)
            }) {}
    }

    private fun withMotion(action: () -> Unit) {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        fun settings(command: String): String =
            ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand("settings $command"))
                .bufferedReader().use { it.readText().trim() }
        val previous = settings("get global animator_duration_scale").toFloatOrNull()
        try {
            settings("put global animator_duration_scale 1.0")
            val timeout = SystemClock.uptimeMillis() + 2000L
            while (!ValueAnimator.areAnimatorsEnabled() && SystemClock.uptimeMillis() < timeout) SystemClock.sleep(20L)
            assertTrue(ValueAnimator.areAnimatorsEnabled())
            action()
        } finally {
            if (previous == null) settings("delete global animator_duration_scale")
            else settings("put global animator_duration_scale $previous")
        }
    }
}
