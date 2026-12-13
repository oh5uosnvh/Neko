package io.nekohasekai.sagernet.ipinfo

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.Gravity
import android.view.View
import android.view.animation.Animation
import android.view.animation.LinearInterpolator
import android.view.animation.RotateAnimation
import android.widget.FrameLayout
import io.nekohasekai.sagernet.ui.*
import io.nekohasekai.sagernet.widget.ContentSwap
import io.nekohasekai.sagernet.widget.motionEnabled

/** Separate the 48dp touch target from the smaller painted capsule. */
internal class QueryAction(ctx: Context, private val accent: Int) : FrameLayout(ctx) {
    private val swap = ContentSwap(this)
    private var key: String? = null

    init { isFocusable = true; minimumWidth = ctx.editorDp(58); minimumHeight = ctx.editorDp(48) }

    fun display(label: String, busy: Boolean = false) {
        val nextKey = if (busy) "检测中" else label
        if (key == nextKey) return
        key = nextKey
        isEnabled = !busy
        contentDescription = nextKey
        val child = if (busy) DottedRing(context, accent) else context.queryText(label, 14f).apply {
            gravity = Gravity.CENTER
            background = editorShape(accent, context.editorDp(20).toFloat())
            setTextColor(Color.WHITE)
            setPadding(context.editorDp(10), 0, context.editorDp(10), 0)
        }
        child.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        val old = getChildAt(0)
        fun update() {
            old?.clearAnimation()
            removeAllViews()
            addView(child, LayoutParams(if (busy) context.editorDp(28) else -2, context.editorDp(if (busy) 28 else 34), Gravity.CENTER))
        }
        if (old != null) swap.change(old, child, update = ::update) else update()
    }
}

private class DottedRing(context: Context, accent: Int) : View(context) {
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accent }
    override fun onDraw(canvas: Canvas) {
        val mid = width.coerceAtMost(height) / 2f
        canvas.save(); canvas.translate(width / 2f, height / 2f)
        repeat(10) { i ->
            ink.alpha = 45 + i * 23
            canvas.drawCircle(0f, -mid * .72f, mid * .12f, ink)
            canvas.rotate(36f)
        }
        canvas.restore()
    }
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (context.motionEnabled()) startAnimation(RotateAnimation(0f, 360f, Animation.RELATIVE_TO_SELF, .5f, Animation.RELATIVE_TO_SELF, .5f).apply {
            duration = 860; repeatCount = Animation.INFINITE; interpolator = LinearInterpolator()
        })
    }
    override fun onDetachedFromWindow() { clearAnimation(); super.onDetachedFromWindow() }
}
