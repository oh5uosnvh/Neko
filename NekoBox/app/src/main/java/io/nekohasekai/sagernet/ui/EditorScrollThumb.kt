package io.nekohasekai.sagernet.ui

import android.graphics.Canvas
import android.graphics.Paint
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import com.google.android.material.color.MaterialColors
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.widget.ScrollThumbFade
import io.nekohasekai.sagernet.widget.ScrollThumbGesture
import kotlin.math.roundToInt

/** A right-edge thumb drawn in viewport coordinates, independent of the text widget's gestures. */
internal class EditorScrollThumb(
    private val host: View,
    private val trackTop: () -> Int,
    private val viewport: () -> Int,
    private val maxScroll: () -> Int,
    private val scrollOffset: () -> Int,
    private val scrollTo: (Int) -> Unit,
    edgeInsetDp: Int = 2,
    private val onGrab: () -> Unit = {},
    private val lineLabel: ((Float) -> String?)? = null,
) {
    private val context = host.context
    val accent = MaterialColors.getColor(host, R.attr.colorPrimary)
    private val edgeInset = context.editorDp(edgeInsetDp)
    private val thumbWidth = context.editorDp(8).toFloat()
    private val slop = context.editorDp(6)
    // Only the thumb and its touch margin need real space. The label floats over the text.
    val contentInset = edgeInset + thumbWidth.roundToInt() + slop
    private val minThumbHeight = context.editorDp(32)
    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accent }
    private val labelPaint = lineLabel?.let {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = context.editorColor(R.color.vpn_bar_text)
            textSize = TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_SP, 11f, context.resources.displayMetrics,
            )
        }
    }
    private val badgePaint = lineLabel?.let {
        Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.editorColor(R.color.vpn_bar_panel) }
    }
    private val badgeGap = context.editorDp(4)
    private val badgePaddingX = context.editorDp(6)
    private val badgePaddingY = context.editorDp(3)
    private val fade = ScrollThumbFade(host)
    private var hadTrack = false
    private var lastOffset = 0
    private val gesture = ScrollThumbGesture(host,
        grab = { x, y -> hitOffset(x, y) },
        move = { top ->
            val range = maxScroll()
            val height = viewport()
            if (range > 0 && height > 1) {
                val travel = height - thumbHeight(height, range)
                val fraction = (top - trackTop()) / travel
                scrollTo((fraction.coerceIn(0f, 1f) * range).roundToInt())
                host.invalidate()
            }
        },
        onGrab = {
            onGrab()
            fade.show(keepVisible = true)
            host.invalidate()
        },
        onRelease = {
            if (maxScroll() > 0 && viewport() > 1) fade.show() else fade.hide()
            host.invalidate()
        },
    )
    private val isDragging get() = gesture.isDragging
    private val left get() = host.width - edgeInset - thumbWidth

    private fun thumbHeight(viewport: Int, range: Int): Float =
        (viewport * viewport.toFloat() / (viewport + range.toFloat()))
            .coerceAtLeast(minThumbHeight.toFloat()).coerceAtMost(viewport - 1f)

    private fun scrollFraction(range: Int) = scrollOffset().coerceIn(0, range).toFloat() / range

    fun draw(canvas: Canvas, offsetX: Int = 0, offsetY: Int = 0) {
        val range = maxScroll()
        val height = viewport()
        if (range <= 0 || height <= 1) {
            if (hadTrack) fade.hide()
            hadTrack = false
            return
        }
        // Draw sees native text scroll, IME/layout changes, and Sora's rendered offset.
        val offset = scrollOffset().coerceIn(0, range)
        if (!hadTrack || offset != lastOffset) fade.show(keepVisible = isDragging)
        hadTrack = true
        lastOffset = offset
        if (fade.alpha == 0) return
        val fraction = scrollFraction(range)
        val size = thumbHeight(height, range)
        val x = left + offsetX
        val trackStart = trackTop() + offsetY
        val y = trackStart + (height - size) * fraction
        thumbPaint.alpha = fade.alpha
        canvas.drawRoundRect(x, y, x + thumbWidth, y + size, thumbWidth / 2, thumbWidth / 2, thumbPaint)
        if (!isDragging || !host.isEnabled) return
        val ink = labelPaint ?: return
        val fill = badgePaint ?: return
        val label = lineLabel?.invoke(fraction)?.takeIf { it.isNotEmpty() } ?: return
        val badgeRight = x - badgeGap
        val badgeLeft = badgeRight - ink.measureText(label) - 2 * badgePaddingX
        val badgeHeight = ink.descent() - ink.ascent() + 2 * badgePaddingY
        if (badgeLeft < offsetX || badgeHeight > height) return
        val badgeTop = (y + (size - badgeHeight) / 2f)
            .coerceIn(trackStart.toFloat(), trackStart + height - badgeHeight)
        val radius = badgeHeight / 2f
        canvas.drawRoundRect(badgeLeft, badgeTop, badgeRight, badgeTop + badgeHeight, radius, radius, fill)
        canvas.drawText(label, badgeLeft + badgePaddingX, badgeTop + badgePaddingY - ink.ascent(), ink)
    }

    fun hitTest(event: MotionEvent): Boolean = hitOffset(event.x, event.y) != null

    private fun hitOffset(x: Float, y: Float): Float? {
        if (fade.alpha == 0 || !host.isEnabled ||
            x !in (host.width - contentInset).toFloat()..host.width.toFloat()) return null
        val range = maxScroll()
        val height = viewport()
        if (range <= 0 || height <= 1) return null
        val size = thumbHeight(height, range)
        val top = trackTop() + (height - size) * scrollFraction(range)
        return (y - top).takeIf { y in (top - slop)..(top + size + slop) }
    }

    /** Returns true only for the stream that starts on the thumb. */
    fun onTouchEvent(event: MotionEvent): Boolean = gesture.onTouchEvent(event)

    fun reset() = gesture.reset()

    fun detach() {
        reset()
        hadTrack = false
        fade.hide()
    }

}
