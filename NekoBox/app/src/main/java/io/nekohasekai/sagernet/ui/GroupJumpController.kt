package io.nekohasekai.sagernet.ui

import android.view.MotionEvent
import android.view.View
import android.view.ViewTreeObserver
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

/** A single stable-ID request; no retry loop, database work or synthetic click events. */
internal class GroupJumpController(
    private val list: RecyclerView,
    private val manager: LinearLayoutManager,
    private val ids: () -> List<Long>,
    private val isReady: () -> Boolean,
    private val highlight: (Long) -> Unit,
    private val clearHighlight: () -> Unit,
) : AutoCloseable {
    private var target = -1L
    private var preDraw: ViewTreeObserver.OnPreDrawListener? = null
    private var active = false
    private val touch = object : RecyclerView.SimpleOnItemTouchListener() {
        override fun onInterceptTouchEvent(rv: RecyclerView, event: MotionEvent): Boolean {
            if (event.actionMasked == MotionEvent.ACTION_DOWN) cancel()
            return false // Do not consume real clicks, drags, swipes or ripple feedback.
        }
    }
    private val observer = object : RecyclerView.AdapterDataObserver() {
        override fun onChanged() = dataChanged()
        override fun onItemRangeRemoved(start: Int, count: Int) = dataChanged()
        override fun onItemRangeInserted(start: Int, count: Int) = dataChanged()
        override fun onItemRangeMoved(from: Int, to: Int, count: Int) = dataChanged()
        override fun onItemRangeChanged(start: Int, count: Int) = dataChanged()
        override fun onItemRangeChanged(start: Int, count: Int, payload: Any?) = dataChanged()
    }
    private var snapshot = emptyList<Long>()
    private val observedAdapter = list.adapter
    private val attachment = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) = onReady()
        override fun onViewDetachedFromWindow(view: View) = cancel()
    }

    init {
        list.addOnItemTouchListener(touch)
        list.addOnAttachStateChangeListener(attachment)
        observedAdapter?.registerAdapterDataObserver(observer)
    }

    /** Called before layout so the first visible frame already contains the requested card. */
    fun prepare(id: Long) {
        cancel()
        if (id <= 0L || id !in ids()) return
        target = id
        snapshot = ids().toList()
        list.stopScroll()
        manager.scrollToPositionWithOffset(snapshot.indexOf(id), 0)
    }

    fun start() {
        if (target <= 0L || active) return
        active = true
        preDraw = ViewTreeObserver.OnPreDrawListener {
            if (target <= 0L) return@OnPreDrawListener true
            val id = target
            if (isReady() && list.isShown && !list.isComputingLayout &&
                list.findViewHolderForItemId(id)?.itemId == id) {
                removePreDraw()
                target = -1L
                active = false
                highlight(id)
            }
            true
        }.also { list.viewTreeObserver.addOnPreDrawListener(it) }
        list.invalidate()
    }

    /** The host calls this after RESUMED/slide completion; no self-posting readiness loop. */
    fun onReady() {
        if (active && preDraw != null) list.postInvalidateOnAnimation()
    }

    private fun dataChanged() {
        if (target > 0 && ids() != snapshot) cancel() // Deletion/reorder cannot highlight a recycled card.
    }
    private fun removePreDraw() {
        preDraw?.let { if (list.viewTreeObserver.isAlive) list.viewTreeObserver.removeOnPreDrawListener(it) }
        preDraw = null
    }
    fun cancel() {
        target = -1L
        active = false
        removePreDraw()
        clearHighlight()
    }
    override fun close() {
        cancel()
        list.removeOnItemTouchListener(touch)
        list.removeOnAttachStateChangeListener(attachment)
        observedAdapter?.unregisterAdapterDataObserver(observer)
    }
}
