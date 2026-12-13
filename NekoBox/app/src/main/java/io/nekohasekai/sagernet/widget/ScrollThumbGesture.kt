package io.nekohasekai.sagernet.widget

import android.view.MotionEvent
import android.view.View

/** Take ownership on DOWN, before the underlying scrollable view or its children. */
internal class ScrollThumbGesture(
    private val host: View,
    private val grab: (Float, Float) -> Float?,
    private val move: (Float) -> Unit,
    private val onGrab: () -> Unit,
    private val onRelease: () -> Unit,
) {
    private var ownsStream = false
    private var pointer = MotionEvent.INVALID_POINTER_ID
    private var grabOffset = 0f
    val isDragging get() = pointer != MotionEvent.INVALID_POINTER_ID

    fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            reset()
            grabOffset = grab(event.x, event.y) ?: return false
            ownsStream = true
            pointer = event.getPointerId(0)
            host.parent?.requestDisallowInterceptTouchEvent(true)
            onGrab()
        }
        if (!ownsStream) return false
        val index = event.findPointerIndex(pointer)
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> {
                if (index >= 0 && host.isEnabled) move(event.getY(index) - grabOffset)
                if (event.actionMasked == MotionEvent.ACTION_UP) reset()
            }
            MotionEvent.ACTION_POINTER_UP -> if (event.actionIndex == index) release()
            MotionEvent.ACTION_CANCEL -> reset()
        }
        return true
    }

    private fun release() {
        if (!isDragging) return
        pointer = MotionEvent.INVALID_POINTER_ID
        onRelease()
    }

    fun reset() {
        if (!ownsStream) return
        ownsStream = false
        host.parent?.requestDisallowInterceptTouchEvent(false)
        release()
    }
}
