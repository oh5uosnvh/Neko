package io.nekohasekai.sagernet.widget

import android.content.Context
import android.graphics.Canvas
import android.graphics.drawable.AnimatedVectorDrawable
import android.graphics.drawable.Drawable
import android.view.View
import androidx.annotation.DrawableRes

/** Platform AVDs rotate on RenderThread on hardware-accelerated windows from API 25. */
internal class LatencySpinnerView(
    context: Context,
    @DrawableRes private val animationRes: Int,
    @DrawableRes private val staticRes: Int = 0,
) : View(context) {
    private var animation: AnimatedVectorDrawable? = null
    private var still: Drawable? = null
    private var motionAllowed = true
    private var started = false
    private var tint = 0xff888888.toInt()
    private var active = false

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        visibility = INVISIBLE
    }

    internal val hasAnimationStarted: Boolean get() = started

    fun setTint(color: Int) {
        if (tint == color) return
        tint = color
        animation?.setTint(color)
        still?.setTint(color)
        if (!motionAllowed && active) invalidate()
    }

    fun setMotionAllowed(value: Boolean) {
        if (motionAllowed == value) return
        motionAllowed = value
        syncAnimation()
        if (active) invalidate()
    }

    fun setActive(value: Boolean) {
        if (active == value) return
        active = value
        visibility = if (value) VISIBLE else INVISIBLE
        syncAnimation()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        syncAnimation()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        syncAnimation()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        syncAnimation()
    }

    override fun onDetachedFromWindow() {
        stopAnimation()
        super.onDetachedFromWindow()
    }

    private fun syncAnimation() {
        if (!motionAllowed || !active || !isAttachedToWindow || !isShown || windowVisibility != VISIBLE) {
            stopAnimation()
        } else if (!started) {
            val drawable = animation ?: (context.getDrawable(animationRes)!!.mutate() as AnimatedVectorDrawable).also {
                animation = it
                it.callback = this
                it.setTint(tint)
                it.setBounds(0, 0, width, height)
            }
            started = true
            drawable.start()
            invalidate()
        }
    }

    private fun stopAnimation() {
        if (!started) return
        started = false
        animation?.stop()
    }

    override fun verifyDrawable(who: Drawable): Boolean = who === animation || super.verifyDrawable(who)

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        animation?.setBounds(0, 0, w, h)
        still?.setBounds(0, 0, w, h)
    }

    override fun onDraw(canvas: Canvas) {
        if (motionAllowed || staticRes == 0) {
            // Temporary RecyclerView detach/re-attach can make isShown false in
            // the attach callback. Reconcile once the pending indicator really draws.
            if (staticRes != 0 && motionAllowed && active && !started) syncAnimation()
            animation?.draw(canvas)
        } else if (active) {
            val drawable = still ?: context.getDrawable(staticRes)!!.mutate().also {
                still = it
                it.setTint(tint)
                it.setBounds(0, 0, width, height)
            }
            drawable.draw(canvas)
        }
    }
}
