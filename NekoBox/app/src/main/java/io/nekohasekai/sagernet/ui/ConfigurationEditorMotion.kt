package io.nekohasekai.sagernet.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewTreeObserver
import android.view.animation.LinearInterpolator
import androidx.core.content.ContextCompat
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.ui.theme.NightThemeSnapshot
import java.lang.ref.WeakReference

/** Same-task handoff for full-screen editors. All state is main-thread, in memory. */
internal object ConfigurationEditorMotion {
    private const val EXTRA_TICKET = "io.nekohasekai.sagernet.extra.CONFIGURATION_EDITOR_MOTION"
    private const val HANDOFF_TIMEOUT_MS = 2500L
    private val handler = Handler(Looper.getMainLooper())
    private var nextTicket = 0L
    // One edge per launch: a nested JSON/chain editor must not replace its parent’s return ticket.
    private val sessions = mutableMapOf<Long, Session>()
    private var reveal: Reveal? = null

    private class Session(
        val ticket: Long,
        host: ThemedActivity,
        val targetClass: String?,
        var opening: Bitmap?,
    ) {
        val host = WeakReference(host)
        var editor: WeakReference<ThemedActivity>? = null
        var closing: Bitmap? = null
        var editorReady = false
        val timeout = Runnable { clear(this) }
    }

    fun launch(host: ThemedActivity, intent: Intent, start: (Intent) -> Unit) {
        if (host.isFinishing || host.isDestroyed || sessions.values.any {
                it.host.get() === host && (it.editor == null || it.closing != null)
            }) return
        val pending = capture(host)?.let { Session(++nextTicket, host, intent.component?.className, it) }
        if (pending != null) {
            sessions[pending.ticket] = pending
            handler.postDelayed(pending.timeout, HANDOFF_TIMEOUT_MS)
        }
        try {
            start(Intent(intent).putExtra(EXTRA_TICKET, pending?.ticket ?: 0L)
                .addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION))
            suppressLegacyWindowMotion(host)
        } catch (failure: RuntimeException) {
            pending?.let(::clear)
            throw failure
        }
    }

    fun isEntry(activity: Activity): Boolean = activity.intent?.hasExtra(EXTRA_TICKET) == true

    fun created(activity: ThemedActivity, savedState: Bundle?) {
        if (!isEntry(activity)) return
        if (Build.VERSION.SDK_INT >= 34) {
            activity.overrideActivityTransition(Activity.OVERRIDE_TRANSITION_OPEN, 0, 0)
            activity.overrideActivityTransition(Activity.OVERRIDE_TRANSITION_CLOSE, 0, 0)
        }
        val current = sessions[activity.intent.getLongExtra(EXTRA_TICKET, 0L)] ?: return
        if (savedState != null ||
            activity.javaClass.name != current.targetClass || activity.taskId != current.host.get()?.taskId ||
            current.editor != null) return
        val bitmap = current.opening ?: return
        current.opening = null
        handler.removeCallbacks(current.timeout)
        current.editor = WeakReference(activity)
        show(activity, bitmap)
    }

    fun contentReady(activity: ThemedActivity) {
        sessions.values.firstOrNull { it.editor?.get() === activity }?.editorReady = true
        reveal?.takeIf { it.activity === activity }?.ready()
    }

    fun resumed(activity: ThemedActivity) {
        val current = sessions.values.firstOrNull { it.host.get() === activity && it.closing != null } ?: return
        val bitmap = current.closing ?: return
        clear(current)
        // onResume may run without onStop and well before the first returning frame.
        // Install the cover now, then wait for the real hierarchy's pre-draw.
        show(activity, bitmap)
        reveal?.takeIf { it.activity === activity }?.ready()
    }

    fun paused(activity: ThemedActivity) {
        reveal?.takeIf { it.activity === activity }?.dispose()
    }

    fun destroyed(activity: ThemedActivity) {
        paused(activity)
        sessions.values.filter { it.host.get() === activity || (it.editor?.get() === activity && it.closing == null) }
            .forEach(::clear)
    }

    fun blocksTouch(activity: ThemedActivity): Boolean = reveal?.activity === activity

    /** Called before the real finish(): the editor's last pixels are still available here. */
    fun finishing(activity: ThemedActivity) {
        val current = sessions[activity.intent?.getLongExtra(EXTRA_TICKET, 0L)] ?: return
        if (current.editor?.get() !== activity || activity.isFinishing || current.closing != null) return
        val host = current.host.get()
        if (host == null || host.isFinishing || host.isDestroyed) return
        reveal?.takeIf { it.activity === activity }?.dispose()
        // Returning before content loaded should not animate a blank editor or the old host image.
        val bitmap = if (current.editorReady) capture(activity) else null
        if (bitmap == null) clear(current) else {
            current.closing = bitmap
            handler.postDelayed(current.timeout, HANDOFF_TIMEOUT_MS)
        }
    }

    @Suppress("DEPRECATION")
    fun suppressLegacyWindowMotion(activity: Activity) {
        if (Build.VERSION.SDK_INT < 34) activity.overridePendingTransition(0, 0)
    }

    private fun capture(activity: ThemedActivity): Bitmap? {
        if (activity.pageTransitionDurationMs() == 0) return null
        val root = activity.window.decorView
        if (!root.isAttachedToWindow || root.windowVisibility != View.VISIBLE) return null
        return NightThemeSnapshot.capture(root)
    }

    private fun clear(current: Session) {
        handler.removeCallbacks(current.timeout)
        current.opening = null
        current.closing = null
        sessions.remove(current.ticket)
    }

    private fun show(activity: ThemedActivity, bitmap: Bitmap) {
        val duration = activity.pageTransitionDurationMs()
        if (duration == 0) return
        reveal?.dispose()
        reveal = Reveal(activity, bitmap, duration.toLong())
    }

    /**
     * Same layering and progress as ☰ navigation: old pixels shrink/fade on top of
     * the growing incoming page. The window itself remains opaque.
     */
    internal data class Frame(val oldScale: Float, val oldAlpha: Int, val canvasAlpha: Int, val newScale: Float) {
        companion object {
            fun at(fraction: Float): Frame {
                val progress = UiPageMotion.progress(fraction)
                return Frame(UiPageMotion.scale(1f - progress), ((1f - progress) * 255).toInt(),
                    ((1f - UiPageMotion.incomingAlpha(fraction)) * 255).toInt(), UiPageMotion.scale(progress))
            }
        }
    }

    /** Values actually drawn by the opaque cover, used by the real navigation regression. */
    internal fun lastDrawnFrame(activity: ThemedActivity): Frame? =
        reveal?.takeIf { it.activity === activity }?.lastDrawnFrame

    private class Reveal(val activity: ThemedActivity, bitmap: Bitmap, private val durationMs: Long) {
        private val root = activity.window.decorView
        private val cover = Cover(bitmap, ContextCompat.getColor(activity, R.color.surge_canvas))
        private val timeout = Runnable { dispose() }
        private val startTask = Runnable {
            startPosted = false
            if (!start()) scheduleStart()
        }
        private val focus = ViewTreeObserver.OnWindowFocusChangeListener { focused ->
            if (focused && contentIsReady) {
                root.invalidate()
                scheduleStart()
            }
        }
        private val preDraw = ViewTreeObserver.OnPreDrawListener {
            if (root.width > 0 && root.height > 0 &&
                (root.width != cover.bounds.width() || root.height != cover.bounds.height())) {
                if (animator == null) cover.setBounds(0, 0, root.width, root.height) else dispose()
            }
            if (reveal !== this) return@OnPreDrawListener true
            if (contentIsReady) {
                // Activity focus and decor sizing can lag one frame on return. Keep retrying
                // after aligning the captured cover to the host window's actual bounds.
                scheduleStart()
            }
            true
        }
        private var startPosted = false
        private var animator: ValueAnimator? = null
        private var content: View? = null
        private var scaleX = 1f
        private var scaleY = 1f
        private var contentIsReady = false
        val lastDrawnFrame get() = cover.lastDrawnFrame

        init {
            cover.setBounds(0, 0, bitmap.width, bitmap.height)
            root.overlay.add(cover)
            root.viewTreeObserver.apply {
                addOnPreDrawListener(preDraw)
                addOnWindowFocusChangeListener(focus)
            }
            handler.postDelayed(timeout, HANDOFF_TIMEOUT_MS)
        }

        fun ready() {
            contentIsReady = true
            root.invalidate()
            scheduleStart()
        }

        private fun scheduleStart() {
            if (!contentIsReady || animator != null || startPosted || !root.isAttachedToWindow) return
            startPosted = true
            root.postOnAnimation(startTask)
        }

        private fun start(): Boolean {
            if (!root.isAttachedToWindow || root.windowVisibility != View.VISIBLE ||
                root.width != cover.bounds.width() || root.height != cover.bounds.height() ||
                !activity.pageMotionEnabled()) return false
            val page = activity.findViewById<View>(android.R.id.content) ?: return false
            if (page.width == 0 || page.height == 0) return false
            handler.removeCallbacks(timeout)
            content = page
            scaleX = page.scaleX
            scaleY = page.scaleY
            animator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = durationMs
                interpolator = LinearInterpolator()
                addUpdateListener {
                    if (root.width > 0 && root.height > 0 &&
                (root.width != cover.bounds.width() || root.height != cover.bounds.height())) {
                        dispose()
                    } else {
                        val frame = Frame.at(it.animatedFraction)
                        cover.applyFrame(frame)
                        page.scaleX = scaleX * frame.newScale
                        page.scaleY = scaleY * frame.newScale
                    }
                }
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) { dispose() }
                })
                start()
            }
            return true
        }

        private fun removeListeners() {
            // A pre-attach observer is merged into the live observer on attach.
            root.viewTreeObserver.apply {
                removeOnPreDrawListener(preDraw)
                removeOnWindowFocusChangeListener(focus)
            }
        }

        fun dispose() {
            handler.removeCallbacks(timeout)
            root.removeCallbacks(startTask)
            removeListeners()
            animator?.apply { removeAllUpdateListeners(); removeAllListeners(); cancel() }
            animator = null
            content?.apply { this.scaleX = this@Reveal.scaleX; this.scaleY = this@Reveal.scaleY }
            content = null
            root.overlay.remove(cover)
            if (reveal === this) reveal = null
            // RenderThread can still have a reference to the bitmap. Do not recycle it here.
        }
    }

    private class Cover(private val bitmap: Bitmap, private val color: Int) : Drawable() {
        private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        private var frame = Frame.at(0f)
        var lastDrawnFrame: Frame? = null
            private set

        fun applyFrame(frame: Frame) {
            this.frame = frame
            invalidateSelf()
        }

        override fun draw(canvas: Canvas) {
            lastDrawnFrame = frame
            paint.color = color
            paint.alpha = frame.canvasAlpha
            canvas.drawRect(bounds, paint)
            if (frame.oldAlpha == 0) return
            paint.alpha = frame.oldAlpha
            val save = canvas.save()
            canvas.scale(frame.oldScale, frame.oldScale, bounds.exactCenterX(), bounds.exactCenterY())
            canvas.drawBitmap(bitmap, null, bounds, paint)
            canvas.restoreToCount(save)
        }

        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(colorFilter: ColorFilter?) = Unit
        @Deprecated("Deprecated in Android")
        override fun getOpacity() = PixelFormat.TRANSLUCENT
    }
}
