package io.nekohasekai.sagernet.ui

import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.Choreographer
import android.view.PixelCopy
import android.view.View
import android.view.Window
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.material.snackbar.Snackbar
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.widget.LatencySpinnerView
import io.nekohasekai.sagernet.widget.LatencyTestStrip
import io.nekohasekai.sagernet.widget.ConfigurationNodeList
import io.nekohasekai.sagernet.widget.useCardSurface
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class CardLatencyBindingInstrumentedTest {
    @Test fun timeoutWavesStayBoundedWhileRecyclerViewScrollsAndReusesCards() {
        ActivityScenario.launch(StunActivity::class.java).use { scenario ->
            val count = 96
            val start = CountDownLatch(1)
            val done = CountDownLatch(1)
            var error: Throwable? = null
            scenario.onActivity { activity ->
                val list = ConfigurationNodeList(activity).apply {
                    layoutManager = LinearLayoutManager(activity)
                }
                val failures = HashMap<Int, String>()
                val drawn = HashSet<Int>()
                var scrolledFrames = 0
                var frameTime = Long.MIN_VALUE
                var updatesThisFrame = 0
                var maxPerFrame = 0
                class Holder(val label: TextView, item: FrameLayout) : RecyclerView.ViewHolder(item) {
                    val latency = CardLatencyBinding(label)
                    var key = -1
                    fun update(error: String) {
                        latency.showResult(animate = false) { label.text = error }
                        check(label.alpha == 1f && label.scaleX == 1f && label.scaleY == 1f)
                        drawn.add(key)
                    }
                }
                val choreographer = Choreographer.getInstance()
                val callbacks = HashMap<Runnable, Choreographer.FrameCallback>()
                val queue = CardLatencyRenderQueue<Holder>({ task ->
                    val callback = Choreographer.FrameCallback { now ->
                        callbacks.remove(task)
                        if (now != frameTime) {
                            frameTime = now
                            updatesThisFrame = 0
                        }
                        task.run()
                    }
                    callbacks[task] = callback
                    choreographer.postFrameCallback(callback)
                }, { callbacks.remove(it)?.let(choreographer::removeFrameCallback) }) { holder, _ ->
                    failures[holder.key]?.let { holder.update(it) }
                    updatesThisFrame++
                    maxPerFrame = maxOf(maxPerFrame, updatesThisFrame)
                }
                list.adapter = object : RecyclerView.Adapter<Holder>() {
                    override fun getItemCount() = count
                    override fun onCreateViewHolder(parent: android.view.ViewGroup, viewType: Int): Holder {
                        val row = FrameLayout(activity).apply {
                            layoutParams = RecyclerView.LayoutParams(-1, (56 * resources.displayMetrics.density).toInt())
                        }
                        val label = TextView(activity)
                        row.addView(label, FrameLayout.LayoutParams(-2, -1, android.view.Gravity.END))
                        return Holder(label, row)
                    }
                    override fun onBindViewHolder(holder: Holder, position: Int) {
                        queue.remove(holder)
                        if (holder.key != position) holder.latency.reset()
                        holder.key = position
                        failures[position]?.let { holder.update(it) } ?: holder.latency.showPending(Color.WHITE, false)
                    }
                    override fun onViewDetachedFromWindow(holder: Holder) = queue.remove(holder)
                }
                val handler = Handler(activity.mainLooper)
                val results = CardLatencyResults<String>((0 until count).map { it.toLong() }.toSet(),
                    { task, delay -> handler.postDelayed(task, delay) }, { handler.removeCallbacks(it) }) { published ->
                    for ((id, label) in published.changes) failures[id.toInt()] = label
                    for (i in 0 until list.childCount) {
                        val holder = list.getChildViewHolder(list.getChildAt(i)) as Holder
                        if (holder.key.toLong() in published.changes) queue.enqueue(holder, animate = false)
                    }
                }
                activity.setContentView(list)
                list.post {
                    start.countDown()
                    var frames = 0
                    var direction = 1
                    fun tick() {
                        try {
                            if (frames % 12 == 0 && frames < 48) {
                                val first = (frames / 12) * 24
                                for (id in first until first + 24) results.complete(id.toLong(), "timeout", false)
                            }
                            if (!list.canScrollVertically(direction)) direction *= -1
                            val before = list.computeVerticalScrollOffset()
                            list.scrollBy(0, direction * 135)
                            if (before != list.computeVerticalScrollOffset()) {
                                scrolledFrames++
                                check(!list.canAnimateLatencyCards())
                            }
                            frames++
                            if (frames < 64) list.postOnAnimation(::tick)
                            else {
                                check(results.counts().failed == count && failures.size == count)
                                check(scrolledFrames > 30 && drawn.size > 12)
                                check(maxPerFrame in 1..CardLatencyRenderQueue.MAX_CARDS_PER_FRAME)
                                queue.clear()
                                results.stop()
                                done.countDown()
                            }
                        } catch (e: Throwable) {
                            error = e
                            queue.clear()
                            results.stop()
                            done.countDown()
                        }
                    }
                    list.postOnAnimation(::tick)
                }
            }
            assertTrue(start.await(4, TimeUnit.SECONDS))
            assertTrue("scroll/timeout regression did not finish", done.await(10, TimeUnit.SECONDS))
            error?.let { throw it }
        }
    }

    @SdkSuppress(minSdkVersion = 26)
    @Test fun liveTrafficReversesClearAndUpdatesDigitsWithoutRestarting() = withAnimationsEnabled {
        ActivityScenario.launch(StunActivity::class.java).use { scenario ->
            lateinit var binding: CardTrafficBinding
            lateinit var label: TextView
            val ready = CountDownLatch(1)
            val done = CountDownLatch(1)
            var reversed = false
            var updated = false
            scenario.onActivity { activity ->
                val slot = FrameLayout(activity)
                label = TextView(activity).apply { visibility = View.GONE }
                slot.addView(label)
                activity.setContentView(slot)
                binding = CardTrafficBinding(label)
                binding.bind("100 B", false)
                slot.post { ready.countDown() }
            }
            assertTrue(ready.await(4, TimeUnit.SECONDS))
            scenario.onActivity {
                binding.bind(null, true)
                assertEquals("100 B", label.text.toString())
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
                fun observe(frame: Long) {
                    val alpha = label.alpha
                    if (!reversed && alpha in .01f.. .99f && label.scaleX < 1f) {
                        binding.bind("1 B", true)
                        assertEquals(alpha, label.alpha, .001f)
                        reversed = true
                    } else if (reversed && !updated && alpha in .01f.. .99f) {
                        binding.bind("2 B", true)
                        assertEquals(alpha, label.alpha, .001f)
                        updated = true
                    }
                    if (updated && label.alpha == 1f) done.countDown()
                    else if (frame < deadline && label.visibility == View.VISIBLE) {
                        Choreographer.getInstance().postFrameCallback(::observe)
                    }
                }
                Choreographer.getInstance().postFrameCallback(::observe)
            }
            assertTrue(done.await(4, TimeUnit.SECONDS))
            scenario.onActivity {
                assertEquals("2 B", label.text.toString())
                assertEquals(View.VISIBLE, label.visibility)
                binding.bind("3 B", true)
                assertEquals(1f, label.alpha, 0f)
                binding.bind(null, true)
                binding.reset() // holder recycled during exit
                assertEquals(View.GONE, label.visibility)
                binding.bind("other node", false)
                assertEquals(1f, label.scaleX, 0f)
                assertEquals("other node", label.text.toString())
                binding.bind(null, false)
                assertEquals(View.GONE, label.visibility)
                binding.bind("4 B", true)
                assertEquals(0f, label.alpha, .001f)
                assertTrue(label.scaleY < 1f)
                binding.finish() // detached while entering
                assertEquals(1f, label.alpha, 0f)
            }
        }
    }

    @Test fun clearLatencyDropsTheErrorActionAndDoesNotShowPendingDots() {
        ActivityScenario.launch(StunActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val slot = FrameLayout(activity)
                val label = TextView(activity)
                slot.addView(label)
                val binding = CardLatencyBinding(label)
                for (animate in listOf(false, true)) {
                    binding.showResult(false) {
                        label.text = "timeout"
                        label.setOnClickListener { error("old action") }
                    }
                    binding.clearResult(animate) {
                        label.text = ""
                        label.setOnClickListener(null)
                        label.isClickable = false
                    }
                    assertFalse(label.performClick())
                    assertEquals("", label.text.toString())
                    assertEquals(View.INVISIBLE, slot.getChildAt(1).visibility)
                    assertFalse(binding.isPending)
                }
            }
        }
    }

    @SdkSuppress(minSdkVersion = 26)
    @Test fun storedLatencyShrinksBeforePendingDotsEnter() = withAnimationsEnabled {
        ActivityScenario.launch(StunActivity::class.java).use { scenario ->
            lateinit var binding: CardLatencyBinding
            lateinit var label: TextView
            lateinit var spinner: LatencySpinnerView
            val laidOut = CountDownLatch(1)
            val done = CountDownLatch(1)
            var sawExit = false
            var sawEnter = false
            scenario.onActivity { activity ->
                val slot = FrameLayout(activity)
                label = TextView(activity).apply { text = "42 ms" }
                slot.addView(label, FrameLayout.LayoutParams(180, 48))
                binding = CardLatencyBinding(label)
                spinner = slot.getChildAt(1) as LatencySpinnerView
                activity.setContentView(slot)
                slot.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
                    override fun onPreDraw(): Boolean {
                        slot.viewTreeObserver.removeOnPreDrawListener(this)
                        laidOut.countDown()
                        return true
                    }
                })
            }
            assertTrue(laidOut.await(4, TimeUnit.SECONDS))
            scenario.onActivity {
                binding.showPending(Color.WHITE)
                assertEquals("42 ms", label.text.toString())
                assertEquals(View.VISIBLE, label.visibility)
                assertEquals(View.INVISIBLE, spinner.visibility)
                fun observe(frame: Long) {
                    if (label.visibility == View.VISIBLE && label.alpha in .01f.. .99f && label.scaleX < 1f) sawExit = true
                    if (spinner.visibility == View.VISIBLE && spinner.alpha in .01f.. .99f && spinner.scaleX < 1f) {
                        sawEnter = sawExit && label.visibility == View.INVISIBLE
                    }
                    if (frame > 0 && spinner.visibility == View.VISIBLE && spinner.alpha == 1f) done.countDown()
                    else Choreographer.getInstance().postFrameCallback(::observe)
                }
                Choreographer.getInstance().postFrameCallback(::observe)
            }
            assertTrue(done.await(4, TimeUnit.SECONDS))
            assertTrue("Old latency must shrink before the spinner grows", sawExit && sawEnter)
        }
    }

    @SdkSuppress(minSdkVersion = 26)
    @Test fun latencyResultsRevealAndRetractAtTheCardBaseline() = withAnimationsEnabled {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var strip: LatencyTestStrip
            lateinit var host: FrameLayout
            val retired = CountDownLatch(1)
            var sawRest = false
            var sawReveal = false
            var sawRetract = false
            var outOfBand = false
            scenario.onActivity { activity ->
                host = activity.findViewById(android.R.id.content)
                strip = LatencyTestStrip(activity)
                host.addView(strip, FrameLayout.LayoutParams(-1, 120))
                val baseline = 160
                strip.positionAtBaseline(baseline)
                strip.showResult(1, 0)
                fun observe(frame: Long) {
                    if (strip.visibility == View.GONE) {
                        retired.countDown()
                        return
                    }
                    if (strip.height > 0 && frame > 0L) {
                        val y = strip.translationY
                        if (y < baseline - strip.height - 1 || y > baseline + 1) outOfBand = true
                        if (y == baseline.toFloat()) sawRest = true
                        else if (y > baseline - strip.height && y < baseline) {
                            if (sawRest) sawRetract = true else sawReveal = true
                        }
                    }
                    Choreographer.getInstance().postFrameCallback(::observe)
                }
                Choreographer.getInstance().postFrameCallback(::observe)
            }
            assertTrue(retired.await(5, TimeUnit.SECONDS))
            scenario.onActivity {
                assertTrue(sawReveal && sawRest && sawRetract)
                assertFalse(outOfBand)
                assertEquals(160f - strip.height, strip.translationY, 0f)
                assertEquals(LatencyTestStrip.State.HIDDEN, strip.state)
                strip.updateRunning(0, 1, 0)
                assertEquals(1f, strip.alpha, 0f)
                assertEquals(1f, strip.scaleX, 0f)
                host.removeView(strip)
            }
        }
    }

    @SdkSuppress(minSdkVersion = 26)
    @Test fun fastRetestKeepsShellThroughOldRetirementAndPublishesLatestCounts() = withAnimationsEnabled {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var strip: LatencyTestStrip
            lateinit var bounds: Rect
            var cancelled = 0
            scenario.onActivity { activity ->
                strip = LatencyTestStrip(activity)
                activity.findViewById<FrameLayout>(android.R.id.content)
                    .addView(strip, FrameLayout.LayoutParams(-1, 120))
                strip.positionAtBaseline(160)
                strip.setCancelListener { cancelled++ }
                strip.showResult(41, 1)
            }
            afterFrames(scenario, 650L)
            scenario.onActivity {
                bounds = windowRect(strip)
                assertFalse(strip.performClick())
                strip.holdForRetest()
            }
            // Expire the original timer while the menu selection is held. The shell must not move.
            afterFrames(scenario, 2100L)
            scenario.onActivity {
                assertEquals(LatencyTestStrip.State.RESULT, strip.state)
                assertEquals(bounds, windowRect(strip))
                assertTrue(strip.beginRetest())
                assertEquals(LatencyTestStrip.State.PREPARING, strip.state)
                assertEquals(bounds, windowRect(strip))
                assertTrue(strip.performClick())
                assertEquals(1, cancelled)
                strip.updateRunning(0, 12, 0)
                strip.updateRunning(8, 12, 3)
            }
            afterFrames(scenario, 300L)
            scenario.onActivity {
                assertEquals(LatencyTestStrip.State.RUNNING, strip.state)
                assertEquals(bounds, windowRect(strip))
                assertEquals(1f, strip.alpha, 0f)
                assertEquals(1f, strip.scaleX, 0f)
                assertEquals(8, strip.displayedDone)
                assertEquals(12, strip.displayedTotal)
                assertEquals(3, strip.displayedFailed)
                assertTrue(strip.getChildAt(0).isShown)
                strip.showResult(9, 3)
                // A second retest before result content has finished swapping, with no targets.
                assertTrue(strip.beginRetest())
                strip.showEmpty("No matching nodes")
                strip.finishRetestPreparation(interrupted = true, showSummary = true)
            }
            afterFrames(scenario, 300L)
            scenario.onActivity {
                assertEquals(LatencyTestStrip.State.EMPTY, strip.state)
                assertEquals("No matching nodes", strip.displayedMessage)
                assertEquals(bounds, windowRect(strip))
                assertFalse(strip.performClick())
                assertFalse(strip.getChildAt(0).isShown)
            }
            afterFrames(scenario, 2250L)
            scenario.onActivity { assertEquals(LatencyTestStrip.State.HIDDEN, strip.state) }
        }
    }

    @Test fun latencyOverlayUsesSnackbarDimensionsAndLeavesCardsInPlace() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var overlay: LatencyTestOverlay
            lateinit var cards: FrameLayout
            lateinit var anchor: View
            lateinit var reference: Snackbar
            lateinit var windowContent: FrameLayout
            lateinit var cardBounds: Rect
            scenario.onActivity { activity ->
                windowContent = activity.findViewById(android.R.id.content)
                cards = FrameLayout(activity)
                anchor = View(activity)
                cards.addView(anchor, FrameLayout.LayoutParams(1, 1).apply { topMargin = 160 })
                windowContent.addView(cards, FrameLayout.LayoutParams(-1, -1))
                reference = Snackbar.make(cards, "0/0", Snackbar.LENGTH_INDEFINITE).useCardSurface()
                reference.show()
            }
            afterFrames(scenario)
            scenario.onActivity {
                cardBounds = windowRect(cards)
                overlay = LatencyTestOverlay(windowContent, anchor, fallbackCardInset = 12) { error("No cancel expected") }
                overlay.running(0, 42, 0)
            }
            afterFrames(scenario)
            lateinit var strip: LatencyTestStrip
            lateinit var stripBounds: Rect
            scenario.onActivity {
                // Find the overlay added after the stand-in cards, independently of MainActivity's strip.
                strip = windowContent.getChildAt(windowContent.childCount - 1).findViewById(R.id.latency_test_strip)
                stripBounds = windowRect(strip)
                assertEquals(windowRect(anchor).top + 12, stripBounds.top)
                assertEquals(reference.view.width, strip.width)
                assertEquals(strip.compactHeight(reference.view.height), strip.height)
                assertTrue(strip.height < reference.view.height)
                assertEquals(cardBounds, windowRect(cards))
                val expectedFill = ContextCompat.getColor(strip.context, R.color.vpn_bar_panel)
                fun backgroundPixel(view: View): Int {
                    val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
                    return try {
                        view.background.draw(android.graphics.Canvas(bitmap))
                        bitmap.getPixel(view.width / 2, view.height / 2)
                    } finally { bitmap.recycle() }
                }
                assertEquals(expectedFill, backgroundPixel(strip))
                assertEquals(expectedFill, backgroundPixel(reference.view))
                overlay.completed(41, 1, false)
                assertFalse(strip.performClick())
                assertEquals(stripBounds, windowRect(strip))
            }
            afterFrames(scenario, 430L)
            scenario.onActivity {
                assertEquals(stripBounds, windowRect(strip))
                assertEquals(cardBounds, windowRect(cards))
                assertEquals(LatencyTestStrip.State.RESULT, strip.state)
                assertEquals(41, strip.displayedAvailable)
                assertEquals(1, strip.displayedFailed)
                anchor.visibility = View.GONE
            }
            afterFrames(scenario)
            scenario.onActivity {
                assertFalse(strip.isShown)
                overlay.release()
                reference.dismiss()
                windowContent.removeView(cards)
            }
        }
    }

    @SdkSuppress(minSdkVersion = 26)
    @Test fun stripAndPendingCardKeepAnimatingWhileMainIsBusy() = withAnimationsEnabled {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val scaleDeadline = SystemClock.uptimeMillis() + 2_000L
            while (!ValueAnimator.areAnimatorsEnabled() && SystemClock.uptimeMillis() < scaleDeadline) {
                SystemClock.sleep(20L)
            }
            assertTrue("The device must deliver the enabled animator scale", ValueAnimator.areAnimatorsEnabled())
            lateinit var host: FrameLayout
            lateinit var strip: LatencyTestStrip
            lateinit var first: TextView
            lateinit var second: TextView
            lateinit var firstBinding: CardLatencyBinding
            lateinit var secondBinding: CardLatencyBinding
            lateinit var secondSpinner: LatencySpinnerView
            lateinit var stripSpinner: LatencySpinnerView
            scenario.onActivity { activity ->
                host = FrameLayout(activity).apply { setBackgroundColor(Color.BLACK) }
                activity.findViewById<FrameLayout>(android.R.id.content).addView(host)
                fun addCard(top: Int): TextView {
                    val slot = FrameLayout(activity)
                    host.addView(slot, FrameLayout.LayoutParams(180, 80).apply { topMargin = top })
                    return TextView(activity).apply {
                        text = "42 ms"
                        slot.addView(this)
                    }
                }
                strip = LatencyTestStrip(activity)
                host.addView(strip, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, 110))
                strip.updateRunning(0, 42, 0)
                stripSpinner = strip.getChildAt(0) as LatencySpinnerView
                first = addCard(140)
                second = addCard(240)
                firstBinding = CardLatencyBinding(first)
                secondBinding = CardLatencyBinding(second)
                firstBinding.showPending(Color.WHITE)
                secondBinding.showPending(Color.WHITE)
                secondSpinner = (second.parent as FrameLayout).getChildAt(1) as LatencySpinnerView
                assertEquals(View.INVISIBLE, first.visibility)
                assertEquals(View.VISIBLE, secondSpinner.visibility)
                assertEquals(42, strip.displayedTotal)
                assertEquals(0, strip.displayedDone)
            }
            afterFrames(scenario)
            scenario.onActivity {
                assertFalse(strip.isLayoutRequested)
                strip.updateRunning(1, 42, 0)
                assertFalse(strip.isLayoutRequested)
                first.text = "23 ms"
                firstBinding.reset()
                assertEquals("23 ms", first.text.toString())
                assertEquals(1f, first.alpha, 0f)
                assertEquals(View.INVISIBLE, (first.parent as FrameLayout).getChildAt(1).visibility)
                assertEquals(View.INVISIBLE, second.visibility)
                assertEquals(1, strip.displayedDone)
            }
            afterFrames(scenario)
            val copyThread = HandlerThread("SpinnerPixelCopy").apply { start() }
            try {
                scenario.onActivity { activity ->
                    // Settle the strip entrance before fixing its screen bounds. Keep main occupied
                    // during both captures so a Choreographer-driven implementation fails here.
                    assertTrue(stripSpinner.isHardwareAccelerated)
                    val stripRect = windowRect(stripSpinner)
                    val cardRect = windowRect(secondSpinner)
                    val handler = Handler(copyThread.looper)
                    val firstStrip = pixels(activity.window, stripRect, handler)
                    val firstCard = pixels(activity.window, cardRect, handler)
                    for (attempt in 1..4) {
                        android.os.SystemClock.sleep(65L)
                        val stripMoved = !firstStrip.contentEquals(pixels(activity.window, stripRect, handler))
                        val cardMoved = !firstCard.contentEquals(pixels(activity.window, cardRect, handler))
                        if (stripMoved && cardMoved) return@onActivity
                    }
                    throw AssertionError("Both spinner crops must change while the UI thread is blocked")
                }
            } finally {
                copyThread.quitSafely()
            }
            scenario.onActivity {
                // Parent hiding, showing and detaching cover the cases cards cannot drive directly.
                host.visibility = View.INVISIBLE
                assertFalse(stripSpinner.hasAnimationStarted)
                assertFalse(secondSpinner.hasAnimationStarted)
                host.visibility = View.VISIBLE
                assertTrue(stripSpinner.hasAnimationStarted)
                assertTrue(secondSpinner.hasAnimationStarted)
                strip.showResult(1, 0, interrupted = true)
            }
            afterFrames(scenario, 430L)
            scenario.onActivity {
                assertEquals(View.INVISIBLE, stripSpinner.visibility)
                assertFalse(stripSpinner.hasAnimationStarted)
                (host.parent as FrameLayout).removeView(host)
                assertFalse(secondSpinner.hasAnimationStarted)
                secondBinding.reset()
                assertEquals(View.INVISIBLE, secondSpinner.visibility)
                assertEquals(View.VISIBLE, second.visibility)
            }
        }
    }

    private fun withAnimationsEnabled(block: () -> Unit) {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        fun settings(command: String): String =
            ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand("settings $command"))
                .bufferedReader().use { it.readText().trim() }
        val previous = settings("get global animator_duration_scale").toFloatOrNull()
        try {
            // The CI emulator runner sets animator duration scale to zero by default.
            settings("put global animator_duration_scale 1.0")
            block()
        } finally {
            if (previous == null) settings("delete global animator_duration_scale")
            else settings("put global animator_duration_scale $previous")
        }
    }

    private fun windowRect(view: View): Rect {
        val point = IntArray(2)
        view.getLocationInWindow(point)
        return Rect(point[0], point[1], point[0] + view.width, point[1] + view.height)
    }

    private fun pixels(window: Window, rect: Rect, handler: Handler): IntArray {
        val latch = CountDownLatch(1)
        var status = PixelCopy.ERROR_UNKNOWN
        val bitmap = Bitmap.createBitmap(rect.width(), rect.height(), Bitmap.Config.ARGB_8888)
        try {
            PixelCopy.request(window, Rect(rect), bitmap, { status = it; latch.countDown() }, handler)
            assertTrue(latch.await(2, TimeUnit.SECONDS))
            assertEquals(PixelCopy.SUCCESS, status)
            return IntArray(bitmap.width * bitmap.height).also {
                bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            }
        } finally {
            bitmap.recycle()
        }
    }

    private fun afterFrames(scenario: ActivityScenario<MainActivity>, waitMillis: Long = 250L) {
        val latch = CountDownLatch(1)
        scenario.onActivity {
            // Let the requested animation phase finish and the view nodes reach RenderThread.
            Handler(it.mainLooper).postDelayed({
                Choreographer.getInstance().postFrameCallback {
                    Choreographer.getInstance().postFrameCallback { latch.countDown() }
                }
            }, waitMillis)
        }
        assertTrue(latch.await(3, TimeUnit.SECONDS))
    }
}
