package io.nekohasekai.sagernet.widget

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.view.View
import android.view.animation.LinearInterpolator
import android.widget.TextView
import kotlin.math.roundToInt

/** The address row owns its height, while RecyclerView lays out the affected visible rows. */
internal class NodeAddressMotion(private val row: View, private val label: TextView) {
    private val fullHeight = row.layoutParams.height
    private val accessibility = label.importantForAccessibility
    private var animator: ValueAnimator? = null
    private var address: String? = null

    fun bind(next: String?, animate: Boolean, keepMotion: Boolean = false) {
        if (next == address && (animate || keepMotion)) return
        val old = address
        address = next
        cancel()
        if (!animate || (row.parent as? View)?.canAnimateContent() != true || fullHeight <= 0) {
            settle()
            return
        }
        val fromHeight = if (row.visibility == View.VISIBLE) row.layoutParams.height else 0
        val fromAlpha = if (fromHeight == 0) 0f else label.alpha
        val opening = next != null
        if (!opening && old == null) {
            settle()
            return
        }
        label.importantForAccessibility = if (opening) accessibility else View.IMPORTANT_FOR_ACCESSIBILITY_NO
        if (opening) label.text = next
        row.visibility = View.VISIBLE
        setHeight(fromHeight)
        ContentMotion.apply(label, fromAlpha)
        val resize = 180L
        val fade = if (opening) ContentMotion.ENTER_MS else ContentMotion.EXIT_MS
        val durationMs = fade + resize
        val motion = ValueAnimator.ofFloat(0f, durationMs.toFloat()).apply {
            duration = durationMs
            interpolator = LinearInterpolator()
            addUpdateListener {
                val elapsed = it.animatedValue as Float
                val resizePhase = if (opening) elapsed / resize else (elapsed - fade) / resize
                val geometry = ContentMotion.easing.getInterpolation(resizePhase.coerceIn(0f, 1f))
                val target = if (opening) fullHeight else 0
                setHeight((fromHeight + (target - fromHeight) * geometry).roundToInt())
                val fadePhase = if (opening) (elapsed - resize) / fade else elapsed / fade
                val opacity = ContentMotion.easing.getInterpolation(fadePhase.coerceIn(0f, 1f))
                ContentMotion.apply(label, if (opening) fromAlpha + (1f - fromAlpha) * opacity
                    else fromAlpha * (1f - opacity))
            }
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

    fun finish() {
        if (animator == null) return
        cancel()
        settle()
    }

    private fun cancel() {
        val previous = animator
        animator = null
        previous?.cancel()
    }

    private fun settle() {
        label.text = address.orEmpty()
        label.importantForAccessibility = accessibility
        row.visibility = if (address != null) View.VISIBLE else View.GONE
        setHeight(fullHeight)
        ContentMotion.apply(label, 1f)
    }

    private fun setHeight(height: Int) {
        if (row.layoutParams.height != height) {
            row.layoutParams.height = height
            row.requestLayout()
        }
    }
}
