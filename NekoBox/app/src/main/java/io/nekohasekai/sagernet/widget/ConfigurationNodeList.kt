package io.nekohasekai.sagernet.widget

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Rect
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import androidx.core.view.OneShotPreDrawListener
import androidx.recyclerview.widget.DefaultItemAnimator
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

/** The top inset still lays out the cards. This only clips their drawing. */
class ConfigurationNodeList @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = 0,
) : AccentScrollRecyclerView(context, attrs, defStyleAttr) {
    private val decoratedBounds = Rect()
    private var modePreDraw: OneShotPreDrawListener? = null
    private var modeAnimator: ValueAnimator? = null
    private var lastVerticalScroll = -LATENCY_QUIET_MS
    private var latencyIdleReported = false
    private var latencyIdlePosted = false
    private val reportLatencyIdle = Runnable {
        latencyIdlePosted = false
        updateLatencyIdle()
    }
    internal var onLatencyIdleChanged: ((Boolean) -> Unit)? = null
        set(value) {
            field = value
            latencyIdleReported = false
            updateLatencyIdle()
        }

    // Continuous scrollBy and the accent thumb may leave RecyclerView's state at IDLE.
    internal fun canAnimateLatencyCards(): Boolean = scrollState == SCROLL_STATE_IDLE &&
        !isScrollThumbHeld && android.os.SystemClock.uptimeMillis() - lastVerticalScroll >= LATENCY_QUIET_MS

    private fun updateLatencyIdle() {
        val listener = onLatencyIdleChanged
        val atRest = listener != null && isAttachedToWindow && scrollState == SCROLL_STATE_IDLE && !isScrollThumbHeld
        val quietIn = if (atRest) LATENCY_QUIET_MS - (android.os.SystemClock.uptimeMillis() - lastVerticalScroll) else 0L
        val idle = atRest && quietIn <= 0L
        if (!atRest || idle) {
            if (latencyIdlePosted) removeCallbacks(reportLatencyIdle)
            latencyIdlePosted = false
        } else if (!latencyIdlePosted) {
            // One outstanding callback even for continuous scrollBy; recheck on delivery.
            latencyIdlePosted = true
            postDelayed(reportLatencyIdle, quietIn)
        }
        if (idle != latencyIdleReported) {
            latencyIdleReported = idle
            listener?.invoke(idle)
        }
    }

    override fun onScrolled(dx: Int, dy: Int) {
        super.onScrolled(dx, dy)
        if (dy != 0) {
            lastVerticalScroll = android.os.SystemClock.uptimeMillis()
            updateLatencyIdle()
        }
    }

    override fun onScrollStateChanged(state: Int) {
        super.onScrollStateChanged(state)
        updateLatencyIdle()
    }

    override fun onScrollThumbHeldChanged() = updateLatencyIdle()

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        updateLatencyIdle()
    }

    private companion object {
        const val LATENCY_QUIET_MS = 100L
    }

    internal fun transitionLayout(animate: Boolean = true, change: () -> Unit) {
        finishLayoutChange()
        if (!animate || !canAnimateContent() || childCount == 0) {
            change()
            return
        }
        stopScroll()
        animateLayout(1f, 0f, 140L) {
            // Keep the outgoing layout mounted until its last frame. Keep the incoming
            // layout hidden from the moment of the swap through its first layout pass.
            modePreDraw = OneShotPreDrawListener.add(this) {
                modePreDraw = null
                if (canAnimateContent() && childCount > 0) animateLayout(0f, 1f, 200L) {}
                else ContentMotion.apply(this, 1f)
            }
            change()
        }
    }

    private fun animateLayout(from: Float, to: Float, durationMs: Long, complete: () -> Unit) {
        val animation = ValueAnimator.ofFloat(from, to).apply {
            duration = durationMs
            interpolator = ContentMotion.easing
            addUpdateListener { ContentMotion.apply(this@ConfigurationNodeList, it.animatedValue as Float) }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (modeAnimator !== animation) return
                    modeAnimator = null
                    complete()
                }
            })
        }
        modeAnimator = animation
        animation.start()
    }

    internal fun finishLayoutChange() {
        modePreDraw?.removeListener()
        modePreDraw = null
        val previous = modeAnimator
        modeAnimator = null
        previous?.cancel()
        ContentMotion.apply(this, 1f)
    }

    override fun onDetachedFromWindow() {
        finishLayoutChange()
        super.onDetachedFromWindow()
        removeCallbacks(reportLatencyIdle)
        latencyIdlePosted = false
        if (latencyIdleReported) {
            latencyIdleReported = false
            onLatencyIdleChanged?.invoke(false)
        }
    }
    private var groupCapsuleBottom = 0
    private var firstRowInset: Int? = null
    private var clipTop = 0
    internal val initialCardTop: Int get() = clipTop
    internal var isGridCardDragActive = false
    internal var isReleasingCardDrag = false
        private set

    // ItemTouchHelper's platform timeout may arrive after a quick press has closed
    // search and replaced every holder. Suppress drag for the original DOWN, not
    // merely for the current UI mode or the holder now underneath the finger.
    internal var suppressDragOnDown: (() -> Boolean)? = null
    internal var dragSuppressedForTouch = false
        private set
    private var consumeResultTouch = false

    internal fun consumeGlobalResultTouch() {
        if (dragSuppressedForTouch) consumeResultTouch = true
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        val action = event.actionMasked
        if (action == MotionEvent.ACTION_DOWN) {
            dragSuppressedForTouch = suppressDragOnDown?.invoke() == true
            consumeResultTouch = false
        }
        // ItemTouchHelper also enters IDLE if scrolling detaches the selected view.
        isReleasingCardDrag = !consumeResultTouch && action == MotionEvent.ACTION_UP
        return try {
            if (!consumeResultTouch) super.dispatchTouchEvent(event)
            else {
                // Navigation/rebinding can remove the holder's listener before UP. Finish
                // its native pressed state (and ItemTouchHelper's stream) with CANCEL only.
                if (action == MotionEvent.ACTION_CANCEL || action == MotionEvent.ACTION_UP) {
                    val cancel = MotionEvent.obtain(event)
                    cancel.action = MotionEvent.ACTION_CANCEL
                    try { super.dispatchTouchEvent(cancel) } finally { cancel.recycle() }
                }
                true
            }
        } finally {
            isReleasingCardDrag = false
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                dragSuppressedForTouch = false
                consumeResultTouch = false
            }
        }
    }

    internal fun setGroupCapsuleBottom(bottom: Int) {
        groupCapsuleBottom = bottom
        updateClipTop()
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        updateClipTop()
    }

    private fun updateClipTop() {
        val first = findViewHolderForAdapterPosition(0)?.itemView
        // The spacing policy is uniform within each layout mode. If the first row
        // is offscreen, read another attached card so mode changes still update the inset.
        val card = first ?: getChildAt(0)
        if (card != null) {
            getDecoratedBoundsWithMargins(card, decoratedBounds)
            firstRowInset = card.top - decoratedBounds.top
        }
        // Use the zero-offset card frame, not its current scrolled position.
        // Both spans use the same row spacing and therefore the same draw clip.
        val next = maxOf(groupCapsuleBottom, paddingTop + (firstRowInset ?:
            resources.getDimensionPixelSize(io.nekohasekai.sagernet.R.dimen.rule_card_vertical_margin)))
        if (next != clipTop) {
            clipTop = next
            invalidate()
        }
    }

    override fun dispatchDraw(canvas: Canvas) {
        if (clipTop == 0) {
            super.dispatchDraw(canvas)
            return
        }
        val save = canvas.save()
        // Clip the whole child pass, including both columns and card actions.
        canvas.clipRect(0, clipTop, width, height)
        super.dispatchDraw(canvas)
        canvas.restoreToCount(save)
    }
}

/** Keep the lifted holder attached between an edge scroll and the next grid layout. */
internal class NodeCardGridLayoutManager(private val list: ConfigurationNodeList) :
    GridLayoutManager(list.context, 2) {
    override fun calculateExtraLayoutSpace(state: RecyclerView.State, extraLayoutSpace: IntArray) {
        super.calculateExtraLayoutSpace(state, extraLayoutSpace)
        if (!list.isGridCardDragActive) return
        val viewport = (height - paddingTop - paddingBottom).coerceAtLeast(0)
        extraLayoutSpace[0] = maxOf(extraLayoutSpace[0], viewport)
        extraLayoutSpace[1] = maxOf(extraLayoutSpace[1], viewport)
    }
}

/** RecyclerView moves the neighbours. ItemTouchHelper alone translates the lifted card. */
internal class NodeCardAnimator : DefaultItemAnimator() {
    private val touchOwned = mutableSetOf<RecyclerView.ViewHolder>()
    private val scales = mutableMapOf<RecyclerView.ViewHolder, ValueAnimator>()

    fun takeForDrag(holder: RecyclerView.ViewHolder) {
        endAnimation(holder)
        touchOwned.add(holder)
    }

    fun releaseFromDrag(holder: RecyclerView.ViewHolder) { touchOwned.remove(holder) }

    init { supportsChangeAnimations = false }

    override fun animateRemove(holder: RecyclerView.ViewHolder): Boolean {
        if (holder.itemView.context.motionEnabled()) return super.animateRemove(holder)
        dispatchRemoveFinished(holder)
        return false
    }

    override fun animateAdd(holder: RecyclerView.ViewHolder): Boolean {
        if (holder.itemView.context.motionEnabled()) {
            val queued = super.animateAdd(holder)
            if (queued) setScale(holder, ContentMotion.MIN_SCALE)
            return queued
        }
        dispatchAddFinished(holder)
        return false
    }

    override fun onRemoveStarting(item: RecyclerView.ViewHolder) {
        animateScale(item, 1f, ContentMotion.MIN_SCALE, removeDuration)
    }

    override fun onAddStarting(item: RecyclerView.ViewHolder) {
        animateScale(item, ContentMotion.MIN_SCALE, 1f, addDuration)
    }

    override fun onRemoveFinished(item: RecyclerView.ViewHolder) = resetScale(item)

    override fun onAddFinished(item: RecyclerView.ViewHolder) = resetScale(item)

    private fun animateScale(item: RecyclerView.ViewHolder, from: Float, to: Float, time: Long) {
        scales.remove(item)?.cancel()
        scales[item] = ValueAnimator.ofFloat(from, to).apply {
            duration = time
            interpolator = ContentMotion.easing
            addUpdateListener { setScale(item, it.animatedValue as Float) }
        }.also { it.start() }
    }

    private fun setScale(item: RecyclerView.ViewHolder, scale: Float) {
        item.itemView.scaleX = scale
        item.itemView.scaleY = scale
    }

    private fun resetScale(item: RecyclerView.ViewHolder) {
        scales.remove(item)?.cancel()
        setScale(item, 1f)
    }

    override fun animateMove(holder: RecyclerView.ViewHolder, fromX: Int, fromY: Int,
        toX: Int, toY: Int): Boolean {
        if (holder !in touchOwned && holder.itemView.context.motionEnabled()) {
            return super.animateMove(holder, fromX, fromY, toX, toY)
        }
        dispatchMoveFinished(holder)
        return false
    }
}

internal class NodeCardDragCallback(
    private val list: ConfigurationNodeList,
    private val animator: NodeCardAnimator,
    private val canStart: (RecyclerView.ViewHolder) -> Boolean,
    private val start: () -> Unit,
    private val move: (from: Int, to: Int) -> Boolean,
    private val finish: (cancelled: Boolean) -> Unit,
    private val scroll: (RecyclerView, Int) -> Int,
) : ItemTouchHelper.SimpleCallback(ItemTouchHelper.UP or ItemTouchHelper.DOWN or
    ItemTouchHelper.START or ItemTouchHelper.END, 0) {
    private val dropBounds = Rect()
    private var selected: RecyclerView.ViewHolder? = null
    private var cancelled = false

    fun cancelGesture() { cancelled = true }

    override fun getDragDirs(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder): Int {
        if (list.dragSuppressedForTouch || !canStart(viewHolder)) return 0
        val horizontal = if ((recyclerView.layoutManager as? GridLayoutManager)
                ?.spanCount == 2) ItemTouchHelper.START or ItemTouchHelper.END else 0
        return ItemTouchHelper.UP or ItemTouchHelper.DOWN or horizontal
    }

    override fun isItemViewSwipeEnabled() = false

    // Grid target selection already has a midpoint test. A second half-card threshold
    // can stop the lifted slot following the finger when resetting X on a column change.
    override fun getMoveThreshold(viewHolder: RecyclerView.ViewHolder): Float =
        if (list.isGridCardDragActive) 0f else super.getMoveThreshold(viewHolder)

    override fun onSelectedChanged(viewHolder: RecyclerView.ViewHolder?, actionState: Int) {
        if (actionState == ItemTouchHelper.ACTION_STATE_DRAG && viewHolder != null) {
            selected = viewHolder
            list.isGridCardDragActive = list.layoutManager is GridLayoutManager
            animator.takeForDrag(viewHolder)
            cancelled = false
            start()
        } else if (actionState == ItemTouchHelper.ACTION_STATE_IDLE && selected != null) {
            selected = null
            list.isGridCardDragActive = false
            // clearView can belong to a prior recovery and can run after another drag starts.
            val rollback = cancelled || !list.isReleasingCardDrag
            // A detach callback can happen inside layout, where notifyItemMoved is illegal.
            if (list.isComputingLayout) list.post { finish(rollback) }
            else finish(rollback)
        }
        super.onSelectedChanged(viewHolder, actionState)
    }

    override fun onMove(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder,
        target: RecyclerView.ViewHolder): Boolean = selected === viewHolder && !cancelled &&
        move(viewHolder.bindingAdapterPosition, target.bindingAdapterPosition)

    override fun onMoved(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder, fromPos: Int,
        target: RecyclerView.ViewHolder, toPos: Int, x: Int, y: Int) {
        val layout = recyclerView.layoutManager as? LinearLayoutManager ?: return
        if (layout is GridLayoutManager) {
            // Both same-row and cross-row moves can change which holder anchors span zero.
            // Keep the destination row at its current pixel position on the next layout.
            val rowStart = toPos - toPos % layout.spanCount
            layout.getDecoratedBoundsWithMargins(target.itemView, dropBounds)
            layout.scrollToPositionWithOffset(rowStart, dropBounds.top - recyclerView.paddingTop)
            return
        }

        // A moved holder can be LinearLayoutManager's anchor. Its adapter position already
        // points to the destination while its bounds still describe the source. Keep the
        // affected rows in place by pinning the moved holder to its new decorated bounds.
        layout.getDecoratedBoundsWithMargins(target.itemView, dropBounds)
        val targetTop = dropBounds.top
        val targetBottom = dropBounds.bottom
        layout.getDecoratedBoundsWithMargins(viewHolder.itemView, dropBounds)
        // Moving down preserves the bottom of the affected rows, even with uneven heights.
        val sourceHeight = dropBounds.height()
        val top = if (fromPos < toPos) targetBottom - sourceHeight else targetTop
        layout.scrollToPositionWithOffset(toPos, top - recyclerView.paddingTop)
    }

    override fun clearView(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder) {
        super.clearView(recyclerView, viewHolder)
        animator.releaseFromDrag(viewHolder)
    }

    override fun chooseDropTarget(selected: RecyclerView.ViewHolder, dropTargets: List<RecyclerView.ViewHolder>,
        curX: Int, curY: Int): RecyclerView.ViewHolder? {
        // Compare layout centres, independent of temporary neighbour translations. The grid
        // must be able to pick the cell diagonally across a row without visiting an extra cell.
        val source = selected.itemView
        val x = curX + source.width / 2f
        val y = curY + source.height / 2f
        fun distance(view: View): Float {
            val dx = x - view.left - view.width / 2f
            val dy = y - view.top - view.height / 2f
            return dx * dx + dy * dy
        }
        return dropTargets.minByOrNull { distance(it.itemView) }
            ?.takeIf { distance(it.itemView) < distance(source) }
    }

    override fun interpolateOutOfBoundsScroll(recyclerView: RecyclerView, viewSize: Int,
        viewSizeOutOfBounds: Int, totalSize: Int, msSinceStartScroll: Long): Int =
        scroll(recyclerView, viewSizeOutOfBounds)

    override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) = Unit
}
