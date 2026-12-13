package io.nekohasekai.sagernet.widget

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import androidx.appcompat.widget.AppCompatImageButton

class CircularImageButton(context: Context, attrs: AttributeSet) : AppCompatImageButton(context, attrs) {
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> if (!hitsCircle(event)) return false
            MotionEvent.ACTION_UP -> if (!hitsCircle(event)) {
                val cancel = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }
                return try { super.onTouchEvent(cancel) } finally { cancel.recycle() }
            }
        }
        return super.onTouchEvent(event)
    }

    private fun hitsCircle(event: MotionEvent): Boolean {
        val dx = event.x - width / 2f
        val dy = event.y - height / 2f
        val radius = minOf(width, height) / 2f
        return radius > 0f && dx * dx + dy * dy <= radius * radius
    }
}
