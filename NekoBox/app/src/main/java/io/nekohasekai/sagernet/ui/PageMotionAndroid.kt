package io.nekohasekai.sagernet.ui

import android.content.Context
import android.provider.Settings
import android.view.View
import androidx.interpolator.view.animation.FastOutSlowInInterpolator
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.widget.motionEnabled

/** Also gates programmatic pager scrolling, but not a drag that follows the user's finger. */
internal fun Context.pageMotionEnabled(): Boolean = motionEnabled() &&
    Settings.Global.getFloat(contentResolver, Settings.Global.TRANSITION_ANIMATION_SCALE, 1f) > 0f &&
    Settings.Global.getFloat(contentResolver, Settings.Global.WINDOW_ANIMATION_SCALE, 1f) > 0f

internal fun Context.pageTransitionDurationMs(): Int =
    PageTransitionTiming.enabledDurationMs(DataStore.pageTransitionDurationMs, pageMotionEnabled())

internal object UiPageMotion {
    const val MIN_SCALE = .982f
    const val INCOMING_FADE_FRACTION = .42f
    private val easing = FastOutSlowInInterpolator()

    fun progress(fraction: Float) = easing.getInterpolation(fraction.coerceIn(0f, 1f))

    // Let the incoming page become the backing early while the outgoing page fades on top.
    fun incomingAlpha(fraction: Float) = progress(fraction / INCOMING_FADE_FRACTION)
    fun scale(visibility: Float) = MIN_SCALE + (1f - MIN_SCALE) * visibility

    class ViewState(view: View) {
        private val alpha = view.alpha
        private val scaleX = view.scaleX
        private val scaleY = view.scaleY

        fun apply(view: View, enter: Boolean, fraction: Float) {
            val progress = progress(fraction)
            val size = scale(if (enter) progress else 1f - progress)
            view.alpha = alpha * if (enter) incomingAlpha(fraction) else 1f - progress
            view.scaleX = scaleX * size
            view.scaleY = scaleY * size
        }

        fun restore(view: View) {
            view.alpha = alpha
            view.scaleX = scaleX
            view.scaleY = scaleY
        }
    }
}

/** In-window page reveal. Never pass this alpha animation to WindowManager. */
internal class PageWindowMotion(context: Context, durationMs: Int) {
    val reveal: Int = if (durationMs == 0) {
        0
    } else {
        val array = context.resources.obtainTypedArray(R.array.ui_page_enter_animations)
        try {
            array.getResourceId(durationMs / PageTransitionTiming.STEP_MS - 1, 0)
        } finally {
            array.recycle()
        }
    }
}
