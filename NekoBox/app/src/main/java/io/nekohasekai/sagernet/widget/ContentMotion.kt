package io.nekohasekai.sagernet.widget

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.os.Build
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import androidx.interpolator.view.animation.FastOutSlowInInterpolator
import kotlin.math.roundToInt

internal fun Context.motionEnabled(): Boolean = if (Build.VERSION.SDK_INT >= 26) {
    ValueAnimator.areAnimatorsEnabled()
} else {
    Settings.Global.getFloat(contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f
}

internal fun View.canAnimateContent(): Boolean =
    isLaidOut && isAttachedToWindow && isShown && windowVisibility == View.VISIBLE && context.motionEnabled()

internal object ContentMotion {
    const val EXIT_MS = 90L
    const val ENTER_MS = 150L
    const val MIN_SCALE = .78f
    val easing = FastOutSlowInInterpolator()

    fun scale(alpha: Float): Float = MIN_SCALE + (1f - MIN_SCALE) * alpha

    fun apply(view: View, alpha: Float) {
        view.alpha = alpha
        val scale = scale(alpha)
        view.scaleX = scale
        view.scaleY = scale
    }
}

/** Keeps the real view state and accessibility current. Only the outgoing pixels linger. */
internal class ContentSwap(private val host: ViewGroup) : View.OnAttachStateChangeListener {
    private var animator: ValueAnimator? = null
    private var ghost: BitmapDrawable? = null
    private var entering: View? = null

    init { host.addOnAttachStateChangeListener(this) }

    fun change(from: View, to: View, animate: Boolean = true, paintOutgoing: (Canvas) -> Unit = from::draw,
               update: () -> Unit) {
        val eligible = animate && host.canAnimateContent()
        val interrupted = animator != null
        finish()
        // Bound transient image memory and avoid an old-state flash when writes arrive in a burst.
        val outgoing = if (eligible && !interrupted && from.parent === host && from.visibility == View.VISIBLE &&
            from.width > 0 && from.height > 0 && from.width.toLong() * from.height <= 64 * 1024
        ) {
            val bitmap = Bitmap.createBitmap(from.width, from.height, Bitmap.Config.ARGB_8888)
            paintOutgoing(Canvas(bitmap))
            BitmapDrawable(host.resources, bitmap)
        } else null
        update()
        val enter = eligible && to.visibility == View.VISIBLE
        if (!enter && outgoing == null) return

        val exit = if (outgoing != null) ContentMotion.EXIT_MS else 0L
        val fullDuration = exit + if (enter) ContentMotion.ENTER_MS else 0L
        val halfWidth = from.width / 2f
        val halfHeight = from.height / 2f
        val centerX = from.left + halfWidth
        val centerY = from.top + halfHeight
        if (outgoing != null) {
            outgoing.setBounds(from.left, from.top, from.right, from.bottom)
            host.overlay.add(outgoing)
            ghost = outgoing
        }
        if (enter) {
            entering = to
            ContentMotion.apply(to, 0f)
        }
        val motion = ValueAnimator.ofFloat(0f, fullDuration.toFloat()).apply {
            duration = fullDuration
            interpolator = android.view.animation.LinearInterpolator()
            addUpdateListener {
                val elapsed = it.animatedValue as Float
                if (outgoing != null && elapsed < exit) {
                    val remaining = 1f - ContentMotion.easing.getInterpolation(elapsed / exit)
                    val scale = ContentMotion.scale(remaining)
                    outgoing.alpha = (255 * remaining).roundToInt()
                    outgoing.setBounds(
                        (centerX - halfWidth * scale).roundToInt(), (centerY - halfHeight * scale).roundToInt(),
                        (centerX + halfWidth * scale).roundToInt(), (centerY + halfHeight * scale).roundToInt(),
                    )
                } else {
                    clearGhost()
                    val fraction = ((elapsed - exit) / ContentMotion.ENTER_MS).coerceIn(0f, 1f)
                    if (enter) ContentMotion.apply(to, ContentMotion.easing.getInterpolation(fraction))
                }
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    if (animator === animation) finish()
                }
            })
        }
        animator = motion
        motion.start()
    }

    private fun clearGhost() {
        ghost?.let(host.overlay::remove)
        ghost = null
    }

    fun finish() {
        val motion = animator
        animator = null
        motion?.cancel()
        clearGhost()
        entering?.let { ContentMotion.apply(it, 1f) }
        entering = null
    }

    override fun onViewAttachedToWindow(v: View) = Unit
    override fun onViewDetachedFromWindow(v: View) = finish()
}
