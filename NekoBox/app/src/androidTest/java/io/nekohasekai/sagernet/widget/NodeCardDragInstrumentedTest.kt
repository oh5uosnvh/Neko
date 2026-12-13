package io.nekohasekai.sagernet.widget

import android.graphics.PointF
import android.graphics.Rect
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.view.doOnPreDraw
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.nekohasekai.sagernet.ktx.FixedLinearLayoutManager
import io.nekohasekai.sagernet.ui.DragScrollPolicy
import io.nekohasekai.sagernet.ui.NodeCardOrder
import io.nekohasekai.sagernet.ui.StunActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class NodeCardDragInstrumentedTest {
    @Test fun longPressMovesOnceAndCancelDoesNotCommitInEitherLayout() {
        ActivityScenario.launch(StunActivity::class.java).use { scenario ->
            for (columns in listOf(1, 2)) {
                val cards = Cards()
                val saved = mutableListOf<List<Long>>()
                val moves = mutableListOf<Pair<Int, Int>>()
                val finishes = mutableListOf<Boolean>()
                lateinit var list: ConfigurationNodeList
                lateinit var original: List<Long>
                lateinit var lifted: CountDownLatch
                var started = 0
                scenario.onActivity { host ->
                    list = ConfigurationNodeList(host).apply {
                        val motion = NodeCardAnimator()
                        itemAnimator = motion
                        layoutManager = if (columns == 1) LinearLayoutManager(host) else NodeCardGridLayoutManager(this)
                        adapter = cards
                        val drag = NodeCardDragCallback(this, motion, canStart = { true },
                            start = {
                                started++
                                original = cards.ids.toList()
                                lifted.countDown()
                            }, move = { fromPosition, toPosition ->
                                cards.move(fromPosition, toPosition).also { moved ->
                                    if (moved) moves += fromPosition to toPosition
                                }
                            },
                            finish = { cancelled ->
                                finishes += cancelled
                                if (cancelled) {
                                    cards.ids = original.toMutableList()
                                    cards.notifyDataSetChanged()
                                } else saved.add(cards.ids.toList())
                            }, scroll = { _, _ -> 0 })
                        ItemTouchHelper(drag).attachToRecyclerView(this)
                    }
                    host.setContentView(list)
                }
                val target = if (columns == 1) 2 else 1
                fun drag(cancel: Boolean) {
                    val stage = "$columns columns, ${if (cancel) "CANCEL" else "UP"}"
                    val positioned = CountDownLatch(1)
                    scenario.onActivity {
                        // A move can shift RecyclerView's layout anchor, so show the first row
                        // again before looking up the cards for the next gesture.
                        (list.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(0, 0)
                        list.doOnPreDraw { positioned.countDown() }
                    }
                    assertTrue("$stage: list did not draw after positioning at the first row",
                        positioned.await(5, TimeUnit.SECONDS))

                    val pressed = CountDownLatch(1)
                    val movedDraw = CountDownLatch(1)
                    val settled = CountDownLatch(1)
                    val from = PointF()
                    val to = PointF()
                    var down = 0L
                    lateinit var before: List<Long>
                    lateinit var savedBefore: List<List<Long>>
                    val expectedStartCount = if (cancel) 2 else 1
                    scenario.onActivity {
                        fun cardAt(position: Int): View = checkNotNull(list.findViewHolderForAdapterPosition(position)) {
                            "$stage: card $position isn't attached (children=${list.childCount}, order=${cards.ids})"
                        }.itemView
                        val source = cardAt(0)
                        val destination = cardAt(target)
                        from.set(source.left + source.width / 2f, source.top + source.height / 2f)
                        to.set(destination.left + destination.width / 2f, destination.top + destination.height / 2f)
                        before = cards.ids.toList()
                        savedBefore = saved.toList()
                        moves.clear()
                        lifted = pressed
                        down = SystemClock.uptimeMillis()
                        assertTrue("$stage: DOWN at $from was unhandled",
                            send(list, down, MotionEvent.ACTION_DOWN, from))
                        assertEquals("$stage: DOWN must not lift a card immediately", expectedStartCount - 1, started)
                    }
                    val didLift = pressed.await(ViewConfiguration.getLongPressTimeout() + 3_000L, TimeUnit.MILLISECONDS)
                    scenario.onActivity {
                        assertTrue("$stage: long press at $from never lifted card ${before.first()} (starts=$started)", didLift)
                        assertEquals("$stage: long press start count", expectedStartCount, started)
                        assertEquals("$stage: order before MOVE", before, cards.ids)

                        // The first MOVE hands off the touch from the card to ItemTouchHelper.
                        // Send that MOVE in place so the following MOVE delivers the displacement.
                        send(list, down, MotionEvent.ACTION_MOVE, from)
                        assertTrue("$stage: MOVE from $from to $to was unhandled",
                            send(list, down, MotionEvent.ACTION_MOVE, to))
                        list.doOnPreDraw { movedDraw.countDown() }
                    }
                    assertTrue("$stage: list did not draw after MOVE", movedDraw.await(5, TimeUnit.SECONDS))
                    scenario.onActivity {
                        val reordered = before.drop(1).toMutableList().apply { add(target, before.first()) }
                        assertEquals("$stage: accepted moves from $from to $to (order=${cards.ids})",
                            listOf(0 to target), moves)
                        assertEquals("$stage: order during drag", reordered, cards.ids)
                        assertEquals("$stage: commits before release", savedBefore, saved)

                        val release = if (cancel) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP
                        assertTrue("$stage: release at $to was unhandled", send(list, down, release, to))
                        assertEquals("$stage: finish callbacks", if (cancel) listOf(false, true) else listOf(false), finishes)
                        assertEquals("$stage: commits after release", if (cancel) savedBefore else savedBefore + listOf(reordered), saved)
                        assertEquals("$stage: order after release", if (cancel) before else reordered, cards.ids)
                        if (!cancel) {
                            // Let the UP layout and neighbour animations settle before repositioning.
                            list.doOnPreDraw { list.itemAnimator!!.isRunning { settled.countDown() } }
                        }
                    }
                    if (!cancel) assertTrue("$stage: list did not settle after release",
                        settled.await(5, TimeUnit.SECONDS))
                }
                drag(cancel = false)
                drag(cancel = true)
            }
        }
    }

    @Test fun singleColumnKeepsLiftedCardAcrossBothEdgesAndCommitsOnRelease() {
        ActivityScenario.launch(StunActivity::class.java).use { scenario ->
            val cards = Cards(count = 60, unevenHeights = true)
            val finishes = mutableListOf<Boolean>()
            val commits = mutableListOf<List<Long>>()
            lateinit var list: ConfigurationNodeList
            lateinit var layout: LinearLayoutManager
            lateinit var lifted: CountDownLatch
            var starts = 0
            var scrollY = 0
            scenario.onActivity { host ->
                list = ConfigurationNodeList(host).apply {
                    clipToPadding = false
                    setPadding(8, 24, 8, 32)
                    layout = FixedLinearLayoutManager(this)
                    layoutManager = layout
                    adapter = cards
                    val motion = NodeCardAnimator()
                    itemAnimator = motion
                    val drag = NodeCardDragCallback(this, motion, canStart = { true }, start = {
                        starts++
                        lifted.countDown()
                    }, move = cards::move, finish = { cancelled ->
                        finishes += cancelled
                        if (!cancelled) commits += cards.ids.toList()
                    }, scroll = { _, edge -> DragScrollPolicy.pixels(12, edge, 1f) })
                    ItemTouchHelper(drag).attachToRecyclerView(this)
                    addOnScrollListener(object : RecyclerView.OnScrollListener() {
                        override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) { scrollY += dy }
                    })
                }
                host.setContentView(FrameLayout(host).apply {
                    addView(list, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 536))
                })
            }

            for ((gesture, direction) in listOf(1, -1).withIndex()) {
                val stage = if (direction > 0) "first drag down" else "second drag up"
                val source = if (direction > 0) 0 else cards.itemCount - 1
                val positioned = CountDownLatch(1)
                scenario.onActivity {
                    layout.scrollToPositionWithOffset(source, 0)
                    list.doOnPreDraw { positioned.countDown() }
                }
                assertTrue("$stage: start viewport", positioned.await(5, TimeUnit.SECONDS))

                val pressed = CountDownLatch(1)
                val from = PointF()
                val interior = PointF()
                val edge = PointF()
                var down = 0L
                var sourceId = 0L
                var boundary = 0
                var anchorEdge = 0
                var destinationEdge = 0
                lateinit var sourceHolder: RecyclerView.ViewHolder
                lateinit var before: List<Long>
                scenario.onActivity {
                    before = cards.ids.toList()
                    sourceId = before[source]
                    sourceHolder = checkNotNull(list.findViewHolderForAdapterPosition(source))
                    val card = sourceHolder.itemView
                    from.set(card.left + card.width / 2f, card.top + card.height / 2f)
                    val neighbour = checkNotNull(layout.findViewByPosition(source + direction))
                    interior.set(from.x, neighbour.top + neighbour.height / 2f)
                    val bounds = Rect()
                    layout.getDecoratedBoundsWithMargins(card, bounds)
                    anchorEdge = if (direction > 0) bounds.top else bounds.bottom
                    layout.getDecoratedBoundsWithMargins(neighbour, bounds)
                    destinationEdge = if (direction > 0) bounds.bottom else bounds.top
                    edge.set(from.x, if (direction > 0) (list.height - list.paddingBottom - 8).toFloat()
                        else (list.paddingTop + 8).toFloat())
                    boundary = if (direction > 0) layout.findLastVisibleItemPosition()
                        else layout.findFirstVisibleItemPosition()
                    scrollY = 0
                    lifted = pressed
                    down = SystemClock.uptimeMillis()
                    assertTrue("$stage: DOWN", send(list, down, MotionEvent.ACTION_DOWN, from))
                    assertEquals(gesture, starts)
                }
                assertTrue("$stage: long press", pressed.await(ViewConfiguration.getLongPressTimeout() + 3_000L,
                    TimeUnit.MILLISECONDS))

                val moved = CountDownLatch(1)
                scenario.onActivity {
                    send(list, down, MotionEvent.ACTION_MOVE, from)
                    assertTrue("$stage: interior MOVE", send(list, down, MotionEvent.ACTION_MOVE, interior))
                    list.doOnPreDraw { moved.countDown() }
                }
                assertTrue("$stage: interior move layout", moved.await(5, TimeUnit.SECONDS))

                val crossed = CountDownLatch(1)
                val otherFinger = PointF()
                scenario.onActivity {
                    otherFinger.set(edge.x, if (direction > 0) (list.paddingTop + 8).toFloat()
                        else (list.height - list.paddingBottom - 8).toFloat())
                    val anchor = if (direction > 0) layout.findFirstVisibleItemPosition()
                        else layout.findLastVisibleItemPosition()
                    assertEquals("$stage: interior swap must keep the viewport anchored", source, anchor)
                    assertEquals("$stage: interior swap", source + direction, cards.ids.indexOf(sourceId))
                    val bounds = Rect()
                    layout.getDecoratedBoundsWithMargins(checkNotNull(layout.findViewByPosition(anchor)), bounds)
                    assertEquals("$stage: anchored row must keep its outer edge", anchorEdge,
                        if (direction > 0) bounds.top else bounds.bottom)
                    layout.getDecoratedBoundsWithMargins(sourceHolder.itemView, bounds)
                    assertEquals("$stage: lifted row must occupy its destination slot", destinationEdge,
                        if (direction > 0) bounds.bottom else bounds.top)
                    assertEquals("$stage: interior swap must not scroll", 0, scrollY)
                    assertEquals(gesture, finishes.size)

                    // The second finger is at the opposite edge. The original pointer still
                    // controls the selected card and must keep scrolling even without MOVE events.
                    assertTrue(sendTwoPointers(list, down,
                        MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                        interior, otherFinger))
                    assertTrue(sendTwoPointers(list, down, MotionEvent.ACTION_MOVE, edge, otherFinger))
                    list.postOnAnimation(object : Runnable {
                        override fun run() {
                            if (finishes.size != gesture ||
                                (cards.ids.indexOf(sourceId) - boundary) * direction >= 2 &&
                                !list.hasPendingAdapterUpdates()) {
                                crossed.countDown()
                            } else if (crossed.count > 0) list.postOnAnimation(this)
                        }
                    })
                }
                val didCross = crossed.await(5, TimeUnit.SECONDS)
                scenario.onActivity {
                    crossed.countDown()
                    val position = cards.ids.indexOf(sourceId)
                    assertEquals("$stage: still dragging while pointer is down", gesture, finishes.size)
                    assertTrue("$stage: held at edge did not cross $boundary (at $position, scroll=$scrollY)",
                        didCross && (position - boundary) * direction >= 2)
                    assertTrue("$stage: scroll direction", scrollY * direction > 0)
                    assertEquals("$stage: original holder stayed attached", sourceHolder,
                        list.findViewHolderForAdapterPosition(position))
                    assertEquals(gesture, commits.size)

                    assertTrue(sendTwoPointers(list, down,
                        MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                        edge, otherFinger))
                    assertEquals("$stage: lifting the other finger must not finish", gesture, finishes.size)
                    assertTrue("$stage: UP", send(list, down, MotionEvent.ACTION_UP, edge))
                    assertEquals(List(gesture + 1) { false }, finishes)
                    assertEquals(gesture + 1, starts)
                    assertEquals(gesture + 1, commits.size)
                    val expected = before.toMutableList().apply { add(position, removeAt(source)) }
                    assertEquals("$stage: only the lifted card was moved", expected, commits.last())
                }
            }
        }
    }

    @Test fun gridKeepsTheSameCardLiftedWhenCrossingTheMiddleDuringUpwardScroll() {
        ActivityScenario.launch(StunActivity::class.java).use { scenario ->
            val cards = Cards(count = 80, unevenHeights = true)
            val before = cards.ids.toList()
            val finishes = mutableListOf<Boolean>()
            val saved = mutableListOf<List<Long>>()
            val lifted = CountDownLatch(1)
            val ready = CountDownLatch(1)
            lateinit var list: ConfigurationNodeList
            lateinit var layout: GridLayoutManager
            var scrollY = 0
            scenario.onActivity { host ->
                list = ConfigurationNodeList(host).apply {
                    clipToPadding = false
                    setPadding(8, 24, 8, 32)
                    layout = NodeCardGridLayoutManager(this)
                    layoutManager = layout
                    adapter = cards
                    val motion = NodeCardAnimator()
                    itemAnimator = motion
                    ItemTouchHelper(NodeCardDragCallback(this, motion, canStart = { true },
                        start = { lifted.countDown() }, move = cards::move, finish = { cancelled ->
                            finishes += cancelled
                            if (!cancelled) saved += cards.ids.toList()
                        }, scroll = { _, edge -> DragScrollPolicy.pixels(12, edge, 1f) }))
                        .attachToRecyclerView(this)
                    addOnScrollListener(object : RecyclerView.OnScrollListener() {
                        override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) { scrollY += dy }
                    })
                }
                host.setContentView(FrameLayout(host).apply {
                    addView(list, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 536))
                })
                layout.scrollToPosition(cards.itemCount - 1)
                list.doOnPreDraw { ready.countDown() }
            }
            assertTrue("bottom rows were not laid out", ready.await(5, TimeUnit.SECONDS))

            val from = PointF()
            val edge = PointF()
            val left = PointF()
            var down = 0L
            var firstVisible = 0
            val source = before.lastIndex
            val sourceId = before[source]
            lateinit var holder: RecyclerView.ViewHolder
            scenario.onActivity {
                holder = checkNotNull(list.findViewHolderForAdapterPosition(source))
                val card = holder.itemView
                from.set(card.left + card.width / 2f, card.top + card.height / 2f)
                edge.set(from.x, list.paddingTop + card.height * .25f)
                // Cross just beyond the column boundary, then keep the finger still.
                left.set(list.width / 2f - card.width * .18f, edge.y)
                firstVisible = layout.findFirstVisibleItemPosition()
                down = SystemClock.uptimeMillis()
                assertTrue(send(list, down, MotionEvent.ACTION_DOWN, from))
            }
            assertTrue("card did not lift", lifted.await(ViewConfiguration.getLongPressTimeout() + 3_000L,
                TimeUnit.MILLISECONDS))

            val finished = CountDownLatch(1)
            val running = java.util.concurrent.atomic.AtomicBoolean(true)
            var result: Result<Unit>? = null
            var stage = "right edge"
            scenario.onActivity {
                send(list, down, MotionEvent.ACTION_MOVE, from)
                assertTrue(send(list, down, MotionEvent.ACTION_MOVE, edge))
                var rightPosition = RecyclerView.NO_POSITION
                var scrollAtCrossing = 0
                var positionAtCrossing = RecyclerView.NO_POSITION
                var deadline = SystemClock.uptimeMillis() + 5_000L
                // Keep every transition in the same UI frame loop. ActivityScenario's idle
                // synchronization between stages lets a held edge scroll all the way to row 0.
                list.postOnAnimation(object : Runnable {
                    override fun run() {
                        if (!running.get()) return
                        val frame = runCatching {
                            val position = cards.ids.indexOf(sourceId)
                            val first = layout.findFirstVisibleItemPosition()
                            val state = "$stage: scrollY=$scrollY first=$first position=$position"
                            assertTrue("$state: drag ended before ACTION_UP", finishes.isEmpty() && saved.isEmpty())
                            assertTrue("$state: no progress before timeout", SystemClock.uptimeMillis() < deadline)
                            if (list.hasPendingAdapterUpdates()) return@runCatching false
                            assertEquals("$state: original holder stayed attached", holder,
                                list.findViewHolderForAdapterPosition(position))
                            when (stage) {
                                "right edge" -> if (first <= firstVisible - 2 && scrollY < 0) {
                                    rightPosition = position
                                    stage = "cross into left column"
                                    deadline = SystemClock.uptimeMillis() + 5_000L
                                    assertTrue(send(list, down, MotionEvent.ACTION_MOVE, left))
                                }
                                "cross into left column" -> if (position < rightPosition && position % 2 == 0) {
                                    scrollAtCrossing = scrollY
                                    positionAtCrossing = position
                                    stage = "held on left"
                                    deadline = SystemClock.uptimeMillis() + 5_000L
                                }
                                "held on left" -> if (scrollY < scrollAtCrossing && position < positionAtCrossing) {
                                    // No new MOVE after crossing: the helper must keep scrolling on its own.
                                    assertTrue(send(list, down, MotionEvent.ACTION_UP, left))
                                    assertEquals(listOf(false), finishes)
                                    assertEquals(listOf(before.toMutableList().apply { add(position, removeAt(source)) }), saved)
                                    return@runCatching true
                                }
                            }
                            false
                        }
                        if (frame.getOrNull() == false) {
                            list.postOnAnimation(this)
                        } else {
                            if (frame.isFailure && finishes.isEmpty()) send(list, down, MotionEvent.ACTION_CANCEL, left)
                            result = frame.map { Unit }
                            finished.countDown()
                        }
                    }
                })
            }
            val completed = finished.await(16, TimeUnit.SECONDS)
            running.set(false)
            assertTrue("UI frame loop failed to finish the drag", completed)
            checkNotNull(result).getOrThrow()
        }
    }

    private fun sendTwoPointers(list: RecyclerView, down: Long, action: Int, primary: PointF,
        secondary: PointF): Boolean {
        val ids = Array(2) { index -> MotionEvent.PointerProperties().apply {
            id = if (index == 0) 0 else 2
            toolType = MotionEvent.TOOL_TYPE_FINGER
        } }
        val coords = arrayOf(primary, secondary).map { point -> MotionEvent.PointerCoords().apply {
            x = point.x
            y = point.y
            pressure = 1f
            size = 1f
        } }.toTypedArray()
        val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, ids.size, ids, coords,
            0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
        return try { list.dispatchTouchEvent(event) } finally { event.recycle() }
    }

    private fun send(list: RecyclerView, down: Long, action: Int, point: PointF): Boolean {
        val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, point.x, point.y, 0)
        event.source = InputDevice.SOURCE_TOUCHSCREEN
        return try { list.dispatchTouchEvent(event) } finally { event.recycle() }
    }

    private class Card(val label: TextView) : RecyclerView.ViewHolder(label)

    private class Cards(count: Int = 8, private val unevenHeights: Boolean = false) : RecyclerView.Adapter<Card>() {
        var ids = (1L..count.toLong()).toMutableList()
        init { setHasStableIds(true) }
        override fun getItemId(position: Int) = ids[position]
        override fun getItemCount() = ids.size
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Card(TextView(parent.context).apply {
            layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 96)
            // Like the production card, accept DOWN and hold the touch until RecyclerView intercepts it.
            isClickable = true
        })
        override fun onBindViewHolder(holder: Card, position: Int) {
            val id = ids[position]
            holder.label.text = id.toString()
            if (unevenHeights) holder.label.layoutParams = RecyclerView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, if (id % 2 == 0L) 112 else 88,
            ).apply { setMargins(0, 3, 0, 5) }
        }
        fun move(from: Int, to: Int): Boolean {
            if (!NodeCardOrder.move(ids, from, to)) return false
            notifyItemMoved(from, to)
            return true
        }
    }
}
