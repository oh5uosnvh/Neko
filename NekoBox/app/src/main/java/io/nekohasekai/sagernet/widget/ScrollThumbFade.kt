package io.nekohasekai.sagernet.widget

import android.animation.ValueAnimator
import android.view.View
import kotlin.math.roundToInt

/** A fully faded thumb is neither painted nor a touch target. */
internal class ScrollThumbFade(private val host: View) {
    var alpha = 0
        private set
    private var animator: ValueAnimator? = null
    private val fade = Runnable {
        if (!host.context.motionEnabled()) {
            setAlpha(0)
        } else {
            animator = ValueAnimator.ofFloat(alpha.toFloat(), 0f).apply {
                duration = 160L
                addUpdateListener { setAlpha((it.animatedValue as Float).roundToInt()) }
                start()
            }
        }
    }

    fun show(keepVisible: Boolean = false) {
        cancelFade()
        setAlpha(255)
        if (!keepVisible && host.isAttachedToWindow) host.postDelayed(fade, 850L)
    }

    fun hide() {
        cancelFade()
        setAlpha(0)
    }

    private fun cancelFade() {
        host.removeCallbacks(fade)
        animator?.cancel()
        animator = null
    }

    private fun setAlpha(value: Int) {
        if (alpha == value) return
        alpha = value
        host.invalidate()
    }
}
