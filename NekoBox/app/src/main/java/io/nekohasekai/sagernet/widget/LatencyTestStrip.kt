package io.nekohasekai.sagernet.widget

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.MarginLayoutParams
import android.view.animation.LinearInterpolator
import androidx.interpolator.view.animation.FastOutSlowInInterpolator
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import io.nekohasekai.sagernet.R
import kotlin.math.roundToInt

/** Fixed notification surface. The spinner remains a RenderThread-animated child. */
class LatencyTestStrip @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null,
) : FrameLayout(context, attrs) {
    enum class State { HIDDEN, PREPARING, RUNNING, RESULT, EMPTY }

    private data class Content(
        val state: State,
        val counter: String,
        val failed: String,
        val counterWidth: Float,
        val failedWidth: Float,
        val summary: List<Pair<String, Int>>,
        val summaryWidth: Float,
    )

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
    private val spinner = LatencySpinnerView(context, R.drawable.latency_spinner_strip)
    private val ink = TransientBarSurface.foreground(context)
    private val green = ContextCompat.getColor(context, R.color.vpn_bar_green)
    private val red = ContextCompat.getColor(context, R.color.vpn_bar_red)
    private var reference: View? = null
    private var textInset = dp(16)
    private var textGap = 0f
    private var cancelWidth = 0f
    private var counterWidth = 0f
    private var failedWidth = 0f
    private var counterText = "0/0"
    private var failedText = "0"
    private var resultText = emptyList<Pair<String, Int>>()
    private var resultWidth = 0f
    private var cancelPressed = false
    private var onCancel: (() -> Unit)? = null
    private var retire: Runnable? = null
    private var retirementHeld = false
    private var travelAnimator: ValueAnimator? = null
    private var contentAnimator: ValueAnimator? = null
    private var travel = 1f
    private var exiting = false
    private var entering = false
    private var contentProgress = 1f
    private var restingY = 0
    private var outgoing: Content? = null
    private var outgoingOpacity = 1f
    private val testingLabel = context.getString(R.string.connection_test_testing)

    private val State.isSummary get() = this == State.RESULT || this == State.EMPTY
    private val State.canCancel get() = this == State.RUNNING || this == State.PREPARING

    var state = State.HIDDEN
        private set
    var displayedDone = 0
        private set
    var displayedTotal = 0
        private set
    var displayedFailed = 0
        private set
    var displayedAvailable = 0
        private set
    var displayedMessage: CharSequence = ""
        private set

    init {
        id = R.id.latency_test_strip
        visibility = GONE
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        background = TransientBarSurface.background(context)
        clipToOutline = true
        textPaint.textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 14f, resources.displayMetrics)
        refreshTextMetrics()
        spinner.setTint(green)
        addView(spinner, LayoutParams(dp(18), dp(18), Gravity.LEFT or Gravity.CENTER_VERTICAL).apply {
            leftMargin = textInset
        })
    }

    internal fun setSizeReference(reference: View) {
        this.reference = reference
        elevation = reference.elevation
        val label = reference.findViewById<TextView>(com.google.android.material.R.id.snackbar_text)
        textPaint.textSize = label.textSize
        textPaint.typeface = label.typeface
        textInset = reference.paddingLeft + label.paddingLeft +
            (label.layoutParams as MarginLayoutParams).leftMargin
        (spinner.layoutParams as LayoutParams).leftMargin = textInset
        refreshTextMetrics()
    }

    fun setCancelListener(listener: (() -> Unit)?) { onCancel = listener }

    internal fun positionAtBaseline(offsetY: Int) {
        restingY = offsetY
        applyTravel()
        if (entering) {
            entering = false
            revealFromBaseline()
        }
    }

    // The menu dispatches after its exit animation. Pin only an existing summary while
    // that selection is pending; a dismissed popup gives the old summary its timer back.
    internal fun holdForRetest() {
        if (!state.isSummary || exiting) return
        retirementHeld = true
        clearRetire()
    }

    internal fun releaseRetestHold() {
        if (!retirementHeld) return
        retirementHeld = false
        scheduleRetire()
    }

    internal fun beginRetest(): Boolean {
        if (!state.isSummary || visibility != VISIBLE || exiting) return false
        val previous = visibleContent()
        displayedDone = 0
        displayedTotal = 0
        displayedAvailable = 0
        displayedFailed = 0
        displayedMessage = ""
        ViewCompat.setAccessibilityPaneTitle(this, testingLabel)
        contentDescription = "$testingLabel 可取消"
        changeContent(State.PREPARING, previous)
        return true
    }

    internal fun finishRetestPreparation(interrupted: Boolean, showSummary: Boolean) {
        if (state != State.PREPARING) return // An empty result may already have replaced preparation.
        if (showSummary) {
            showResult(0, 0, interrupted)
        } else {
            stopPendingWork()
            state = State.HIDDEN
            isClickable = false
            cancelPressed = false
            syncSpinner()
            retract()
        }
    }

    fun updateRunning(done: Int, total: Int, failed: Int) {
        val wasPreparing = state == State.PREPARING
        val starting = state != State.RUNNING
        val previous = if (state.isSummary && !exiting) visibleContent() else null
        if (!starting && displayedDone == done && displayedTotal == total && displayedFailed == failed) return
        if (starting || displayedTotal != total) {
            val digit = ('0'..'9').maxOf { textPaint.measureText(it.toString()) }
            failedWidth = digit * total.coerceAtLeast(0).toString().length
            counterWidth = 2 * failedWidth + textPaint.measureText("/")
        }
        displayedDone = done.coerceAtLeast(0)
        displayedTotal = total.coerceAtLeast(0)
        displayedFailed = failed.coerceAtLeast(0)
        displayedMessage = ""
        displayedAvailable = 0
        counterText = "$displayedDone/$displayedTotal"
        failedText = displayedFailed.toString()
        if (starting) ViewCompat.setAccessibilityPaneTitle(this, "延迟测试进行中")
        contentDescription = "延迟测试：$counterText，失败 $failedText，可取消"
        if (wasPreparing) {
            // Feed real counts into the incoming slot, without restarting the swap.
            state = State.RUNNING
        } else if (starting) {
            changeContent(State.RUNNING, previous, animateEntrance = previous != null)
        }
        invalidate()
    }

    fun showResult(available: Int, failed: Int, interrupted: Boolean = false) {
        displayedAvailable = available.coerceAtLeast(0)
        displayedFailed = failed.coerceAtLeast(0)
        displayedMessage = ""
        val title = if (interrupted) "测试中断" else "测试完成"
        val success = "可用:$displayedAvailable"
        val failures = resources.getString(R.string.connection_test_failed_count, displayedFailed)
        showSummary(State.RESULT, title, "$title，$success，$failures", listOf(title to ink, success to green, failures to red))
    }

    fun showEmpty(message: CharSequence) {
        displayedDone = 0
        displayedTotal = 0
        displayedAvailable = 0
        displayedFailed = 0
        displayedMessage = message
        showSummary(State.EMPTY, message, message, listOf(message.toString() to ink))
    }

    private fun showSummary(next: State, title: CharSequence, description: CharSequence,
                            text: List<Pair<String, Int>>) {
        val previous = if (state.canCancel && !exiting) visibleContent() else null
        resultText = text
        resultWidth = text.fold(0f) { width, (part, _) -> width + textPaint.measureText(part) } +
            textGap * (text.size - 1)
        ViewCompat.setAccessibilityPaneTitle(this, title)
        contentDescription = description
        changeContent(next, previous)
    }

    private fun snapshot() = Content(state, counterText, failedText, counterWidth, failedWidth, resultText, resultWidth)

    private fun visibleContent(): Pair<Content, Float> {
        val old = outgoing
        return if (old != null) old to exitOpacity() else snapshot() to enterOpacity()
    }

    private fun changeContent(next: State, previous: Pair<Content, Float>?, animateEntrance: Boolean = true) {
        stopPendingWork()
        state = next
        isClickable = next.canCancel
        cancelPressed = false
        outgoing = previous?.first?.takeIf { previous.second > 0f }
        outgoingOpacity = previous?.second ?: 1f
        contentProgress = when {
            outgoing != null -> 0f
            animateEntrance -> COLLAPSE_END
            else -> 1f
        }
        syncSpinner()
        showStrip()
        // When a test finishes during the initial travel, finish moving the shell before swapping pixels.
        startContentWhenSettled()
        invalidate()
    }

    private fun startContentWhenSettled() {
        if (entering || travelAnimator != null || contentAnimator != null) return
        if (contentProgress >= 1f || !canAnimateContent()) {
            settleContent()
            return
        }
        val motion = ValueAnimator.ofFloat(contentProgress, 1f).apply {
            duration = if (outgoing != null) ContentMotion.EXIT_MS + ContentMotion.ENTER_MS else ContentMotion.ENTER_MS
            interpolator = LinearInterpolator()
            addUpdateListener {
                if (contentAnimator === it) {
                    contentProgress = it.animatedValue as Float
                    if (outgoing != null && contentProgress >= COLLAPSE_END) {
                        outgoing = null
                        syncSpinner()
                    }
                    invalidate()
                }
            }
            onFinished {
                if (contentAnimator === this) {
                    contentAnimator = null
                    settleContent()
                }
            }
        }
        contentAnimator = motion
        motion.start()
    }

    private fun settleContent() {
        outgoing = null
        contentProgress = 1f
        syncSpinner()
        invalidate()
        scheduleRetire()
    }

    private fun syncSpinner() = spinner.setActive((outgoing?.state ?: state).canCancel)

    private fun scheduleRetire() {
        if (!state.isSummary || retirementHeld || exiting || entering || travelAnimator != null ||
            contentProgress < 1f || retire != null) return
        val task = object : Runnable {
            override fun run() {
                if (retire !== this || retirementHeld || !state.isSummary) return
                retire = null
                retract()
            }
        }
        retire = task
        postDelayed(task, 2000L)
    }

    private fun clearRetire() {
        retire?.let(::removeCallbacks)
        retire = null
    }

    private fun exitOpacity() = outgoingOpacity * (1f - ContentMotion.easing.getInterpolation(
        (contentProgress / COLLAPSE_END).coerceIn(0f, 1f),
    ))

    private fun enterOpacity() = ContentMotion.easing.getInterpolation(
        ((contentProgress - COLLAPSE_END) / (1f - COLLAPSE_END)).coerceIn(0f, 1f),
    )

    private fun showStrip() {
        if (visibility != VISIBLE) {
            travel = 0f
            visibility = VISIBLE
            entering = reference != null
        }
        if (!entering && (exiting || travel < 1f && travelAnimator == null)) revealFromBaseline()
    }

    private fun revealFromBaseline() = animateTravel(1f, 330L, ::startContentWhenSettled)

    private fun retract() {
        entering = false
        animateTravel(0f, 290L) {
            visibility = GONE
            state = State.HIDDEN
            exiting = false
        }
    }

    private fun animateTravel(target: Float, millis: Long, end: () -> Unit = {}) {
        val previousTravel = travelAnimator
        travelAnimator = null
        previousTravel?.cancel()
        exiting = target == 0f
        if (!context.motionEnabled()) {
            travel = target
            applyTravel()
            end()
            return
        }
        travelAnimator = ValueAnimator.ofFloat(travel, target).apply {
            duration = millis
            interpolator = FastOutSlowInInterpolator()
            addUpdateListener {
                if (travelAnimator === it) {
                    travel = it.animatedValue as Float
                    applyTravel()
                }
            }
            onFinished {
                if (travelAnimator === this) {
                    travelAnimator = null
                    end()
                }
            }
        }
        travelAnimator?.start()
    }

    private fun applyTravel() {
        // At zero the bottom edge meets the card clip line, not the top of the screen.
        translationY = restingY - height * (1f - travel)
    }

    private fun refreshTextMetrics() {
        textGap = textPaint.measureText("中").coerceAtLeast(1f)
        cancelWidth = textPaint.measureText("取消")
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val sizeReference = reference
        if (sizeReference != null) {
            sizeReference.measure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            super.onMeasure(
                MeasureSpec.makeMeasureSpec(sizeReference.measuredWidth, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(compactHeight(sizeReference.measuredHeight), MeasureSpec.EXACTLY),
            )
        } else {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }

    internal fun compactHeight(referenceHeight: Int): Int =
        (referenceHeight - dp(8)).coerceAtLeast(maxOf(dp(36),
            kotlin.math.ceil(textPaint.fontMetrics.descent - textPaint.fontMetrics.ascent).toInt() + dp(8)))

    override fun dispatchDraw(canvas: Canvas) {
        val old = outgoing
        val opacity = if (old != null) exitOpacity() else enterOpacity()
        val cy = height / 2f
        val save = if (opacity < 1f) {
            val layer = canvas.saveLayerAlpha(0f, 0f, width.toFloat(), height.toFloat(),
                (opacity * 255f).roundToInt())
            val scale = ContentMotion.scale(opacity)
            canvas.scale(scale, scale, width / 2f, cy)
            layer
        } else canvas.save()

        when (old?.state ?: state) {
            State.RUNNING -> drawRunning(canvas, cy, old)
            State.PREPARING -> drawRunning(canvas, cy, old, preparing = true)
            State.RESULT, State.EMPTY -> drawResult(canvas, cy, old)
            State.HIDDEN -> Unit
        }
        super.dispatchDraw(canvas)
        canvas.restoreToCount(save)
    }

    private fun drawRunning(canvas: Canvas, cy: Float, old: Content?, preparing: Boolean = false) {
        val start = textInset + spinner.measuredWidth + textGap
        val cancel = cancelPosition()
        val available = (cancel - textGap - start).coerceAtLeast(1f)
        val counter = old?.counter ?: counterText
        val failed = old?.failed ?: failedText
        val counterRoom = old?.counterWidth ?: counterWidth
        val failedRoom = old?.failedWidth ?: failedWidth
        val textWidth = if (preparing) textPaint.measureText(testingLabel) else counterRoom + textGap + failedRoom
        val save = canvas.save()
        canvas.scale((available / textWidth.coerceAtLeast(1f)).coerceAtMost(1f), 1f, start, cy)
        if (preparing) {
            paintText(canvas, testingLabel, start, cy, ink)
        } else {
            paintText(canvas, counter, start, cy, ink)
            paintText(canvas, failed, start + counterRoom + textGap, cy, red)
        }
        canvas.restoreToCount(save)
        paintText(canvas, "取消", cancel, cy, ink)
    }

    private fun drawResult(canvas: Canvas, cy: Float, old: Content?) {
        val room = (width - 2f * textInset).coerceAtLeast(1f)
        val summaryWidth = old?.summaryWidth ?: resultWidth
        canvas.scale((room / summaryWidth.coerceAtLeast(1f)).coerceAtMost(1f), 1f, textInset.toFloat(), cy)
        var x = textInset.toFloat()
        for ((text, color) in old?.summary ?: resultText) {
            paintText(canvas, text, x, cy, color)
            x += textPaint.measureText(text) + textGap
        }
    }

    private fun paintText(canvas: Canvas, text: String, x: Float, cy: Float, color: Int) {
        textPaint.color = color
        canvas.drawText(text, x, cy - (textPaint.ascent() + textPaint.descent()) / 2f, textPaint)
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()
    private fun cancelPosition() = width - textInset - cancelWidth

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!state.canCancel) return false
        val overCancel = event.x >= cancelPosition() - dp(8) && event.x <= width && event.y in 0f..height.toFloat()
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> cancelPressed = overCancel
            MotionEvent.ACTION_UP -> {
                val activate = cancelPressed && overCancel
                cancelPressed = false
                if (activate) performClick()
                return true
            }
            MotionEvent.ACTION_CANCEL -> cancelPressed = false
        }
        return cancelPressed
    }

    override fun performClick(): Boolean {
        if (!state.canCancel) return false
        super.performClick()
        onCancel?.invoke()
        return true
    }

    private fun stopPendingWork() {
        retirementHeld = false
        clearRetire()
        val previousContent = contentAnimator
        contentAnimator = null
        previousContent?.cancel()
        outgoing = null
        contentProgress = 1f
    }

    fun release() {
        stopPendingWork()
        entering = false
        val previousTravel = travelAnimator
        travelAnimator = null
        previousTravel?.cancel()
        exiting = false
        spinner.setActive(false)
        state = State.HIDDEN
        cancelPressed = false
        isClickable = false
        onCancel = null
        visibility = GONE
    }

    override fun onDetachedFromWindow() {
        release()
        super.onDetachedFromWindow()
    }

    private fun Animator.onFinished(action: () -> Unit) {
        addListener(object : AnimatorListenerAdapter() {
            private var cancelled = false
            override fun onAnimationCancel(animation: Animator) { cancelled = true }
            override fun onAnimationEnd(animation: Animator) { if (!cancelled) action() }
        })
    }

    private companion object {
        const val COLLAPSE_END = .375f
    }
}
