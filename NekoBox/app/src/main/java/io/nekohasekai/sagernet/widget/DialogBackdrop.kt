package io.nekohasekai.sagernet.widget

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import androidx.appcompat.app.AlertDialog
import io.nekohasekai.sagernet.R
import kotlin.math.roundToInt

/** Install before show(). This leaves the dialog's show, cancel and dismiss listeners intact. */
internal fun <T : Dialog> T.withDialogBackdrop(): T = apply {
    val dialogWindow = window ?: return@apply
    val host = dialogWindow.context.backdropActivity() ?: return@apply
    val decor = dialogWindow.decorView
    if (decor.getTag(R.id.dialog_backdrop) != null) return@apply
    // Material builders may obtain the decor while building the dialog. Clear only our window's
    // native scrim so the shared animated scrim does not stack with it.
    dialogWindow.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
    val observer = object : View.OnAttachStateChangeListener,
        ViewTreeObserver.OnGlobalLayoutListener {
        private var lease: DialogBackdrop.Lease? = null
        private var tree: ViewTreeObserver? = null

        override fun onViewAttachedToWindow(view: View) {
            tree = view.viewTreeObserver.also { it.addOnGlobalLayoutListener(this) }
            onGlobalLayout()
        }

        override fun onGlobalLayout() {
            // DialogFragment uses hide() during stop, which does not detach the decor.
            if (decor.isShown && decor.windowVisibility == View.VISIBLE) {
                if (lease == null) lease = DialogBackdrop.acquire(host.window.decorView)
            } else {
                release()
            }
        }

        override fun onViewDetachedFromWindow(view: View) {
            tree?.takeIf { it.isAlive }?.removeOnGlobalLayoutListener(this)
            tree = null
            release()
        }

        private fun release() {
            lease?.close()
            lease = null
        }
    }
    decor.setTag(R.id.dialog_backdrop, observer)
    decor.addOnAttachStateChangeListener(observer)
    if (decor.isAttachedToWindow) observer.onViewAttachedToWindow(decor)
}

internal fun AlertDialog.Builder.showWithDialogBackdrop(): AlertDialog =
    create().withDialogBackdrop().apply { show() }

private tailrec fun Context.backdropActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> if (baseContext !== this) baseContext.backdropActivity() else null
    else -> null
}

/** One non-interactive dimming scrim per activity; never change the host content's rendering. */
private object DialogBackdrop {
    fun acquire(anchor: View): Lease? {
        val root = anchor.context.backdropActivity()?.window?.decorView ?: anchor.rootView
        if (!root.isAttachedToWindow) return null
        val controller = (root.getTag(R.id.dialog_backdrop) as? Controller)
            ?: Controller(root).also { root.setTag(R.id.dialog_backdrop, it) }
        return controller.acquire()
    }

    class Lease(private var release: (() -> Unit)?) {
        /** Release once when the window begins closing or is removed. */
        fun close() {
            val callback = release ?: return
            release = null
            callback()
        }
    }

    private class Controller(private val root: View) : View.OnAttachStateChangeListener {
        private val scrim = ColorDrawable(Color.BLACK).apply { alpha = 0 }
        private val maxAlpha = (255 * root.resources.getInteger(R.integer.dialog_backdrop_dim_percent) / 100f)
            .roundToInt()
        private val layoutListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> resize() }
        private var users = 0
        private var progress = 0f
        private var animator: ValueAnimator? = null
        private var disposed = false

        init {
            resize()
            root.overlay.add(scrim)
            root.addOnAttachStateChangeListener(this)
            root.addOnLayoutChangeListener(layoutListener)
        }

        fun acquire(): Lease {
            if (++users == 1) animateTo(1f, R.integer.dialog_backdrop_enter_ms)
            return Lease {
                if (!disposed && --users == 0) animateTo(0f, R.integer.dialog_backdrop_exit_ms)
            }
        }

        private fun resize() = scrim.setBounds(0, 0, root.width, root.height)

        private fun animateTo(target: Float, durationRes: Int) {
            cancelAnimation()
            if (progress == target) {
                if (users == 0) dispose()
                return
            }
            animator = ValueAnimator.ofFloat(progress, target).apply {
                duration = root.resources.getInteger(durationRes).toLong()
                interpolator = DecelerateInterpolator()
                addUpdateListener { draw(it.animatedValue as Float) }
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        animator = null
                        if (users == 0) dispose()
                    }
                })
            }
            animator?.start()
        }

        private fun draw(fraction: Float) {
            progress = fraction
            scrim.alpha = (maxAlpha * fraction).roundToInt()
        }

        private fun cancelAnimation() {
            animator?.apply {
                removeAllListeners()
                removeAllUpdateListeners()
                cancel()
            }
            animator = null
        }

        private fun dispose() {
            disposed = true
            cancelAnimation()
            draw(0f)
            root.overlay.remove(scrim)
            root.removeOnLayoutChangeListener(layoutListener)
            root.removeOnAttachStateChangeListener(this)
            root.setTag(R.id.dialog_backdrop, null)
        }

        override fun onViewAttachedToWindow(view: View) = Unit
        override fun onViewDetachedFromWindow(view: View) = dispose()
    }
}
