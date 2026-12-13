package io.nekohasekai.sagernet.ui

import android.content.Context
import android.graphics.Canvas
import android.util.AttributeSet
import android.view.MotionEvent
import android.widget.ScrollView

/** Use the editor thumb while keeping ordinary scrolling and text selection native. */
class AccentScrollView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = android.R.attr.scrollViewStyle,
) : ScrollView(context, attrs, defStyleAttr) {
    private val thumb = EditorScrollThumb(
        host = this,
        trackTop = { paddingTop },
        viewport = { height - paddingTop - paddingBottom },
        maxScroll = { (getChildAt(0)?.height ?: 0) - (height - paddingTop - paddingBottom) },
        scrollOffset = { scrollY },
        scrollTo = { scrollTo(0, it) },
        edgeInsetDp = 4,
    )

    init {
        isVerticalScrollBarEnabled = false
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        thumb.draw(canvas, scrollX, scrollY)
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean =
        thumb.onTouchEvent(event) || super.dispatchTouchEvent(event)

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (!hasWindowFocus) thumb.reset()
    }

    override fun onDetachedFromWindow() {
        thumb.detach()
        super.onDetachedFromWindow()
    }
}
