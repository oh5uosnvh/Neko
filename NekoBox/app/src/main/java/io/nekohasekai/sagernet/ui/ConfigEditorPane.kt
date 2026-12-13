package io.nekohasekai.sagernet.ui

import android.content.Context
import android.graphics.Canvas
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.ViewTreeObserver
import android.widget.FrameLayout

/** Give Sora all but a narrow physical-right touch strip and draw the badge over its text. */
internal class ConfigEditorPane(context: Context, attrs: AttributeSet) : FrameLayout(context, attrs) {
    private lateinit var editor: ConfigCodeEditor
    private lateinit var thumb: EditorScrollThumb
    private var lastOffset = -1
    private var lastRange = -1
    // Sora can finish rewrapping asynchronously or advance a fling without another ScrollEvent.
    private val refresh = ViewTreeObserver.OnPreDrawListener {
        val offset = editor.offsetY
        val range = scrollRange()
        if (offset != lastOffset || range != lastRange) {
            lastOffset = offset
            lastRange = range
            invalidate()
        }
        true
    }

    override fun onFinishInflate() {
        super.onFinishInflate()
        editor = getChildAt(0) as ConfigCodeEditor
        editor.isVerticalScrollBarEnabled = false
        thumb = EditorScrollThumb(
            host = this,
            trackTop = { 0 },
            viewport = { height },
            maxScroll = ::scrollRange,
            scrollOffset = { editor.offsetY },
            scrollTo = { offset ->
                editor.eventHandler.scrollBy(0f, (offset - editor.offsetY).toFloat())
            },
            onGrab = { editor.scroller.forceFinished(true) },
            lineLabel = ::lineLabel,
        )
        setPadding(0, 0, thumb.contentInset, 0)
    }

    private fun scrollRange() = if (editor.isRebuildingLayout || editor.layout == null) 0 else editor.scrollMaxY

    private fun lineLabel(fraction: Float): String? {
        val layout = editor.layout ?: return null
        val rows = layout.rowCount
        val lines = editor.lineCount
        if (rows == 0 || lines == 0) return null
        // Map the entire thumb travel onto the document, collapsing wrapped rows to their logical line.
        val row = (fraction * rows).toInt().coerceIn(0, rows - 1)
        return "${(layout.getLineNumberForRow(row) + 1).coerceIn(1, lines)}/$lines"
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        thumb.draw(canvas)
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean =
        (event.actionMasked == MotionEvent.ACTION_DOWN && thumb.hitTest(event)) || super.onInterceptTouchEvent(event)

    override fun onTouchEvent(event: MotionEvent): Boolean = thumb.onTouchEvent(event) || super.onTouchEvent(event)

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        viewTreeObserver.addOnPreDrawListener(refresh)
    }

    override fun onDetachedFromWindow() {
        viewTreeObserver.removeOnPreDrawListener(refresh)
        thumb.detach()
        super.onDetachedFromWindow()
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (!hasWindowFocus) thumb.reset()
    }
}
