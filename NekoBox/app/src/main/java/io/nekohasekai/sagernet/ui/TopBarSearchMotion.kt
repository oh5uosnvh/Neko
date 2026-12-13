package io.nekohasekai.sagernet.ui

import android.view.View
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator

/** The Configuration search's fade-and-slide, applied to the field (not its close button). */
internal object TopBarSearchMotion {
    private fun restingOffset(field: View): Float =
        -(24 * field.resources.displayMetrics.density).toInt().toFloat()

    fun enter(field: View) {
        field.animate().cancel()
        field.alpha = 0f
        field.translationX = restingOffset(field)
        field.animate().alpha(1f).translationX(0f).setDuration(240L)
            .setInterpolator(DecelerateInterpolator(1.5f)).start()
    }

    fun exit(field: View, onEnd: () -> Unit) {
        field.animate().cancel()
        if (!field.isAttachedToWindow) {
            onEnd()
            return
        }
        field.animate().alpha(0f).translationX(restingOffset(field)).setDuration(180L)
            .setInterpolator(AccelerateInterpolator()).withEndAction { onEnd() }.start()
    }
}
