package io.nekohasekai.sagernet.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.view.View
import android.widget.TextView
import io.nekohasekai.sagernet.widget.ContentMotion
import io.nekohasekai.sagernet.widget.canAnimateContent

/** Animate the real label: no full-row bitmap for wide cards or live counter updates. */
internal class CardTrafficBinding(private val label: TextView) {
    private var animator: ValueAnimator? = null
    private val accessibility = label.importantForAccessibility
    private var present = false

    fun bind(text: String?, animate: Boolean) {
        val show = text != null
        if (show && label.text.toString() != text) label.text = text
        if (show == present) {
            if (!animate && animator != null) finish()
            return
        }
        present = show
        label.importantForAccessibility = if (show) accessibility else View.IMPORTANT_FOR_ACCESSIBILITY_NO
        if (show) label.visibility = View.VISIBLE
        val from = if (animator != null || !show) label.alpha else 0f
        cancel()
        if (!animate || (label.parent as? View)?.canAnimateContent() != true) {
            settle()
            return
        }
        ContentMotion.apply(label, from)
        val motion = ValueAnimator.ofFloat(from, if (show) 1f else 0f).apply {
            duration = if (show) ContentMotion.ENTER_MS else ContentMotion.EXIT_MS
            interpolator = ContentMotion.easing
            addUpdateListener { ContentMotion.apply(label, it.animatedValue as Float) }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (animator !== animation) return
                    animator = null
                    settle()
                }
            })
        }
        animator = motion
        motion.start()
    }

    private fun cancel() {
        val old = animator
        animator = null
        old?.cancel()
    }

    private fun settle() {
        if (!present) {
            label.text = ""
            label.visibility = View.GONE
        }
        ContentMotion.apply(label, 1f)
    }

    fun finish() {
        if (animator == null) return
        cancel()
        settle()
    }

    fun reset() {
        present = false
        cancel()
        settle()
    }
}
