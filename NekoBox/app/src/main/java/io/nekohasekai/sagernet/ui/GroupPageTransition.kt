package io.nekohasekai.sagernet.ui

import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.drawable.BitmapDrawable
import android.os.Trace
import android.view.MotionEvent
import android.view.View
import android.view.animation.LinearInterpolator
import androidx.core.animation.doOnEnd
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.widget.GroupPillTabLayout
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Finger drags stay live in ViewPager2; explicit selections animate only its card viewport. */
internal class GroupPageTransition(
    private val pager: ViewPager2,
    private val tabs: GroupPillTabLayout,
    private val ids: () -> List<Long>,
    private val onSettled: (Int) -> Unit,
    private val ignoreAutomaticCallbacks: () -> Boolean,
    private val onDragStarted: () -> Unit = {},
    private val preparePage: (Long, Boolean) -> Unit,
    private val onPageJumped: (Long) -> Unit = {},
    private val isPageReady: (Long) -> Boolean,
    private val pageStatus: (Long) -> String = { "" },
    private val releaseColdTail: (Long) -> Unit,
    private val onThumbVisibilityChanged: () -> Unit = {},
    private val durationMs: () -> Int = { pager.context.pageTransitionDurationMs() },
) : ViewPager2.OnPageChangeCallback() {
    private class Visit(val id: Long, val from: Int, val to: Int) {
        var blocksTouches = false
    }

    private class Request(val id: Long, val replaceContent: (() -> Unit)? = null)

    private val pages = pager.getChildAt(0) as RecyclerView
    private var desired: Request? = null
    private var visit: Visit? = null
    private var animator: ValueAnimator? = null
    private var frameGate: NavigationFrameGate? = null
    private var visualState: UiPageMotion.ViewState? = null
    private var outgoing: OutgoingViewport? = null
    private var restoreAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
    private val blockCoveredPageTouches = object : RecyclerView.SimpleOnItemTouchListener() {
        override fun onInterceptTouchEvent(rv: RecyclerView, e: MotionEvent) = true
    }

    internal val outgoingAlpha get() = outgoing?.alpha ?: 0
    internal val outgoingScale get() = outgoing?.scale ?: 1f
    private var closed = false
    private var settledPosition = -1
    internal val isActive get() = visit != null

    // Coalesce requests from the same frame and hold only the last stable ID during a visit.
    private val dispatchRequest = Runnable {
        val request = desired
        if (request != null && !closed && visit == null && !ignoreAutomaticCallbacks() &&
            pager.scrollState == ViewPager2.SCROLL_STATE_IDLE) beginClick(request)
    }

    fun request(groupId: Long) = enqueue(Request(groupId))

    /** Snapshot the old rows before replacing them, including when the destination is this page. */
    fun requestReplacingContent(groupId: Long, replaceContent: () -> Unit) =
        enqueue(Request(groupId, replaceContent))

    private fun enqueue(request: Request) {
        if (closed || ignoreAutomaticCallbacks()) return
        desired = request
        postRequest()
    }

    fun requestAfterPageSlide(groupId: Long) = request(groupId)

    private fun postRequest() {
        pager.removeCallbacks(dispatchRequest)
        pager.postOnAnimation(dispatchRequest)
    }

    private fun beginClick(request: Request) {
        desired = null
        val id = request.id
        val groups = ids()
        val target = groups.indexOf(id)
        if (target < 0) return
        val origin = pager.currentItem
        val originId = groups.getOrNull(origin) ?: return
        val stripOrigin = tabs.selectedTabPosition.takeIf { it in groups.indices } ?: origin
        if (request.replaceContent == null && target == origin && target == stripOrigin) {
            settle(target)
            return
        }
        val next = Visit(id, stripOrigin, target)
        visit = next
        tabs.manualCentering = true
        onThumbVisibilityChanged() // Also suppress the thumb in the outgoing snapshot.
        if (visit !== next) return
        if (!ownsPage(next, originId, origin) || ids().getOrNull(target) != id) {
            finishVisit()
            return
        }
        // A pending layout doesn't invalidate the currently displayed search rows: capture
        // what is on screen before replaceContent can clear those rows or request another layout.
        val cover = if (request.replaceContent != null || isAligned(origin)) {
            traced("NekoPro.groupTap.capture") { OutgoingViewport.capture(pager, pages) }
        } else null
        if (visit !== next) {
            cover?.remove()
            return
        }
        outgoing = cover
        if (cover != null) {
            next.blocksTouches = true
            restoreAccessibility = pages.importantForAccessibility
            pages.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            pages.addOnItemTouchListener(blockCoveredPageTouches)
        }
        request.replaceContent?.invoke()
        if (visit !== next) return
        preparePage(id, abs(target - origin) > 1)
        if (visit !== next) return
        if (!ownsPage(next, originId, origin) || ids().getOrNull(target) != id) {
            finishVisit()
            return
        }
        jump(next, durationMs().toLong())
    }

    private fun jump(next: Visit, duration: Long) {
        // No smooth scroll (including ViewPager2's distant pre-positioning) for a tap.
        traced("NekoPro.groupTap.jump") { pager.setCurrentItem(next.to, false) }
        if (visit !== next) return
        onPageJumped(next.id)
        if (visit !== next) return
        if (outgoing == null) {
            // Let the live RecyclerView bind normally. Don't hold selection or input until
            // a DB result arrives, and never roll back an uncovered jump.
            finishVisit()
            return
        }
        awaitPage(next, next.id, next.to, { isPageReady(next.id) }, onReady = {
            val cover = outgoing
            if (duration > 0L && cover != null) {
                animateSelection(next, cover, duration)
            } else finishVisit()
        }, onAborted = {
            // The cover gates visual motion, not navigation. If the requested page is still
            // valid, keep it selected and let its asynchronous list render as data arrives.
            // Rolling back here turns a slow bind into a lost click and a second blocked visit.
            if (ownsPage(next, next.id, next.to)) onPageJumped(next.id)
            if (visit === next) finishVisit()
        })
    }

    private fun animateSelection(
        pending: Visit, cover: OutgoingViewport, duration: Long,
    ) {
        val state = UiPageMotion.ViewState(pages)
        visualState = state
        state.apply(pages, enter = true, fraction = 0f)
        val start = tabs.scrollX
        val distance = tabs.selectionScrollX(pending.to) - start
        val moveTabs = pending.from != pending.to
        if (moveTabs) tabs.beginPageSelection(pending.from, pending.to)
        // Replacing rows in place animates only the viewport, not the selected label.
        val motion = ValueAnimator.ofFloat(0f, 1f)
        animator = motion
        motion.duration = duration
        motion.interpolator = LinearInterpolator()
        motion.addUpdateListener {
            if (visit !== pending || animator !== motion) return@addUpdateListener
            traced("NekoPro.groupTap.animate") {
                val fraction = it.animatedFraction
                val progress = UiPageMotion.progress(fraction)
                state.apply(pages, enter = true, fraction = fraction)
                cover.render(1f - progress)
                if (moveTabs) {
                    tabs.scrollTo(start + (distance * progress).roundToInt(), 0)
                    tabs.renderPageSelection(progress)
                }
            }
        }
        motion.doOnEnd {
            if (visit === pending && animator === motion) {
                animator = null
                finishVisit()
            }
        }
        motion.start()
    }

    private fun ownsPage(pending: Visit, id: Long, position: Int): Boolean =
        visit === pending && pager.isAttachedToWindow && pager.isShown && !ignoreAutomaticCallbacks() &&
            pager.currentItem == position && ids().getOrNull(position) == id

    private fun awaitPage(
        pending: Visit, id: Long, position: Int, ready: () -> Boolean,
        onReady: () -> Unit, onAborted: () -> Unit,
    ) {
        var lastAligned = false
        var lastReady = false
        val gate = NavigationFrameGate(pager,
            isValid = { ownsPage(pending, id, position) },
            isReady = {
                lastAligned = isAligned(position)
                lastReady = lastAligned && ready()
                lastReady
            },
            onReady = {
                frameGate = null
                onReady()
            },
            onAborted = {
                frameGate = null
                if (visit === pending) {
                    android.util.Log.w("GroupPageTransition", "Draw gate aborted: position=$position " +
                        "current=${pager.currentItem} owned=${ownsPage(pending, id, position)} " +
                        "aligned=$lastAligned ready=$lastReady ${pageStatus(id)}")
                    onAborted()
                }
            },
        )
        frameGate = gate
        gate.await()
    }

    private fun isAligned(position: Int): Boolean {
        if (!pager.isLaidOut || pages.isComputingLayout || pager.isLayoutRequested ||
            pages.isLayoutRequested || pages.hasPendingAdapterUpdates() ||
            pager.scrollState != ViewPager2.SCROLL_STATE_IDLE) return false
        val layout = pages.layoutManager ?: return false
        val page = layout.findViewByPosition(position) ?: return false
        // currentItem/onPageSelected are updated *before* ViewPager2 lays out the new page.
        val aligned = if (pages.layoutDirection == View.LAYOUT_DIRECTION_RTL) {
            layout.getDecoratedRight(page) == pages.width - pages.paddingRight
        } else layout.getDecoratedLeft(page) == pages.paddingLeft
        return page.isLaidOut && !page.isLayoutRequested && page.width > 0 && page.height > 0 && aligned
    }

    private fun finishVisit() {
        clearVisit()
        if (!closed && !ignoreAutomaticCallbacks()) settle(pager.currentItem)
        onThumbVisibilityChanged()
        if (desired != null) postRequest()
    }

    private fun clearVisit() {
        val previous = visit ?: return
        visit = null
        frameGate?.cancel()
        frameGate = null
        animator?.cancel()
        animator = null
        visualState?.restore(pages)
        visualState = null
        uncover(previous)
        tabs.manualCentering = false
        if (closed || ignoreAutomaticCallbacks()) tabs.settleSelection(pager.currentItem)
        releaseColdTail(previous.id)
    }

    private fun uncover(previous: Visit) {
        outgoing?.remove()
        outgoing = null
        if (previous.blocksTouches) {
            previous.blocksTouches = false
            pages.removeOnItemTouchListener(blockCoveredPageTouches)
            pages.importantForAccessibility = restoreAccessibility
        }
    }

    private fun settle(position: Int) {
        val tab = tabs.getTabAt(position) ?: return
        if (!tab.isSelected) tabs.selectTab(tab, false)
        tabs.scrollTo(tabs.selectionScrollX(position), 0)
        for (index in 0 until tabs.tabCount) tabs.getTabAt(index)?.view?.isSelected = index == position
        tabs.settleSelection(position)
        if (settledPosition != position) {
            settledPosition = position
            onSettled(position)
        }
    }

    override fun onPageScrolled(position: Int, offset: Float, pixels: Int) {
        if (closed || visit != null || ignoreAutomaticCallbacks()) return
        val start = tabs.selectionScrollX(position)
        val end = tabs.selectionScrollX(position + 1)
        tabs.scrollTo((start + (end - start) * offset).roundToInt(), 0)
        tabs.followSwipe(position, offset, stretch = true)
    }

    override fun onPageSelected(position: Int) {
        if (!closed && visit == null && !ignoreAutomaticCallbacks() && position == pager.currentItem &&
            pager.scrollState == ViewPager2.SCROLL_STATE_IDLE
        ) {
            settle(position)
            onThumbVisibilityChanged()
        }
    }

    override fun onPageScrollStateChanged(state: Int) {
        if (closed) return
        // The uncovered list remains interactive while just the header moves.
        if (state == ViewPager2.SCROLL_STATE_DRAGGING && outgoing == null) clearVisit()
        if (visit != null) return
        if (state != ViewPager2.SCROLL_STATE_IDLE) onThumbVisibilityChanged()
        if (state == ViewPager2.SCROLL_STATE_DRAGGING) onDragStarted()
        if (state == ViewPager2.SCROLL_STATE_IDLE) finishVisit()
    }

    fun close() {
        closed = true
        pager.removeCallbacks(dispatchRequest)
        desired = null
        clearVisit()
        onThumbVisibilityChanged()
    }

    // .57 used a software bitmap ghost. Capture only the pager viewport (not the whole screen),
    // and cap pixel work before it competes with the first target bind.
    private class OutgoingViewport(
        private val host: View,
        private val drawable: BitmapDrawable,
        private val bounds: Rect,
    ) {
        val alpha get() = drawable.alpha
        var scale = 1f
            private set

        fun render(remaining: Float) {
            scale = UiPageMotion.scale(remaining)
            val dx = (bounds.width() * (1f - scale) / 2f).roundToInt()
            val dy = (bounds.height() * (1f - scale) / 2f).roundToInt()
            drawable.setBounds(bounds.left + dx, bounds.top + dy, bounds.right - dx, bounds.bottom - dy)
            drawable.alpha = (255 * remaining).roundToInt()
        }

        fun remove() {
            // RenderThread can still reference the last frame; do not recycle the bitmap here.
            host.overlay.remove(drawable)
        }

        companion object {
            private const val MAX_PIXELS = 1_000_000.0

            fun capture(host: View, pages: RecyclerView): OutgoingViewport? {
                val width = pages.width
                val height = pages.height
                if (width <= 0 || height <= 0 || !pages.isShown) return null
                val sample = sqrt(MAX_PIXELS / (width.toDouble() * height)).coerceAtMost(1.0)
                val bitmap = try {
                    Bitmap.createBitmap((width * sample).toInt().coerceAtLeast(1),
                        (height * sample).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
                } catch (_: OutOfMemoryError) {
                    // Still allow navigation under memory pressure; never fade to a missing cover.
                    return null
                }
                bitmap.eraseColor(ContextCompat.getColor(host.context, R.color.surge_canvas))
                pages.draw(Canvas(bitmap).apply { scale(bitmap.width.toFloat() / width, bitmap.height.toFloat() / height) })
                val bounds = Rect(pages.left, pages.top, pages.right, pages.bottom)
                val drawable = BitmapDrawable(host.resources, bitmap).apply {
                    isFilterBitmap = true
                    gravity = android.view.Gravity.FILL
                    setBounds(bounds)
                }
                host.overlay.add(drawable)
                return OutgoingViewport(host, drawable, bounds)
            }
        }
    }

    private inline fun <T> traced(section: String, block: () -> T): T {
        Trace.beginSection(section)
        return try { block() } finally { Trace.endSection() }
    }
}
