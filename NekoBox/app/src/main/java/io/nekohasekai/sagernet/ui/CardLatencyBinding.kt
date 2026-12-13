package io.nekohasekai.sagernet.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.widget.ContentMotion
import io.nekohasekai.sagernet.widget.ContentSwap
import io.nekohasekai.sagernet.widget.LatencySpinnerView
import io.nekohasekai.sagernet.widget.canAnimateContent
import kotlin.math.roundToInt

internal class CardLatencyBinding(private val label: TextView) : View.OnAttachStateChangeListener {
    private val spinner = createSpinner()
    private val swap = ContentSwap(label.parent as FrameLayout)
    private var retiringLabel: ValueAnimator? = null
    var isPending = false
        private set
    init { label.addOnAttachStateChangeListener(this) }

    fun showPending(tint: Int, animate: Boolean = true, spin: Boolean = animate) {
        spinner.setMotionAllowed(spin)
        if (isPending) return
        isPending = true
        spinner.setTint(tint)
        label.animate().cancel()
        // Use the real text for its exit, preserving partial opacity if the previous result
        // is still entering. A bitmap ghost could previously be dropped on interrupted swaps.
        val hasOldResult = label.text.isNotEmpty() && label.width > 0
        val oldAlpha = label.alpha
        swap.finish()
        if (!animate || !hasOldResult || !label.canAnimateContent()) {
            label.visibility = View.INVISIBLE
            swap.change(spinner, spinner, animate) { spinner.setActive(true) }
            return
        }
        label.isClickable = false
        ContentMotion.apply(label, oldAlpha)
        val exit = ValueAnimator.ofFloat(oldAlpha, 0f).apply {
            duration = ContentMotion.EXIT_MS
            interpolator = ContentMotion.easing
            addUpdateListener { ContentMotion.apply(label, it.animatedValue as Float) }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (retiringLabel !== animation) return
                    retiringLabel = null
                    label.visibility = View.INVISIBLE
                    ContentMotion.apply(label, 1f)
                    swap.change(spinner, spinner) { spinner.setActive(true) }
                }
            })
        }
        retiringLabel = exit
        exit.start()
    }

    fun settleMotion() {
        spinner.setMotionAllowed(false)
        if (retiringLabel != null || label.alpha != 1f || spinner.alpha != 1f) {
            finishMotion()
            if (isPending && spinner.visibility != View.VISIBLE) {
                label.visibility = View.INVISIBLE
                spinner.setActive(true)
            }
        }
    }

    fun showResult(animate: Boolean, update: () -> Unit) {
        finishMotion()
        restoreLabel()
        update()
        // Only animate the incoming label; do not snapshot a spinner or error string
        // into an overlay bitmap on main for each completed probe.
        if (animate && label.canAnimateContent()) {
            ContentMotion.apply(label, 0f)
            label.animate().alpha(1f).scaleX(1f).scaleY(1f)
                .setDuration(ContentMotion.ENTER_MS).setInterpolator(ContentMotion.easing).start()
        }
    }

    fun clearResult(animate: Boolean, clear: () -> Unit) {
        val wasPending = isPending
        finishMotion()
        restoreLabel()
        // The inactive spinner is an invisible destination: only the old label exits.
        // Clear the real text and its error action immediately, including for accessibility.
        swap.change(label, spinner, animate && !wasPending, update = clear)
    }

    fun reset() {
        finishMotion()
        restoreLabel()
    }

    private fun finishMotion() {
        stopRetiringLabel()
        swap.finish()
        label.animate().cancel()
        ContentMotion.apply(label, 1f)
    }

    private fun stopRetiringLabel() {
        val exit = retiringLabel
        retiringLabel = null
        exit?.cancel()
    }

    override fun onViewAttachedToWindow(v: View) = Unit
    override fun onViewDetachedFromWindow(v: View) {
        // A cached holder can reattach to the same ID. Settle any transient properties
        // without flipping label/spinner visibility on every detach/attach pair.
        finishMotion()
        if (isPending && spinner.visibility != View.VISIBLE) {
            label.visibility = View.INVISIBLE
            spinner.setActive(true)
        }
    }

    private fun restoreLabel() {
        if (!isPending) return
        isPending = false
        spinner.setActive(false)
        label.visibility = View.VISIBLE
    }

    private fun createSpinner(): LatencySpinnerView {
        val size = (14 * label.resources.displayMetrics.density).roundToInt().coerceAtLeast(1)
        return LatencySpinnerView(label.context, R.drawable.latency_spinner_card, R.drawable.latency_dots_card).also {
            (label.parent as FrameLayout).addView(it, FrameLayout.LayoutParams(size, size, Gravity.END or Gravity.CENTER_VERTICAL))
        }
    }
}
