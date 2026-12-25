package io.nekohasekai.sagernet.widget

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.SpannableString
import android.text.Spanned
import android.text.TextPaint
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.widget.AppCompatTextView
import androidx.core.content.ContextCompat
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.bg.BaseService
import io.nekohasekai.sagernet.bg.proto.ControlProbeFailure
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.utils.Theme
import io.nekohasekai.sagernet.utils.ThemeColor
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

internal fun vpnLatencyBand(ms: Int?): Int = when {
    ms == null || ms < 0 -> 0
    ms <= 300 -> 1
    ms <= 800 -> 2
    else -> 3
}

class VpnControlBar @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null,
) : FrameLayout(context, attrs) {
    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()
    private fun color(id: Int) = ContextCompat.getColor(context, id)
    private fun shape(fill: Int, radius: Int) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(radius).toFloat()
    }

    private val statusDot = View(context).apply {
        id = R.id.vpn_bar_status_dot
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val status = label(14f, R.color.vpn_bar_text, Gravity.END, bold = true).apply { id = R.id.vpn_bar_status }
    private val latency = label(14f, R.color.vpn_bar_muted, Gravity.END, bold = true).apply { id = R.id.vpn_bar_delay }
    private val latencySpinner = DottedLatencyDrawable().apply { setTint(color(R.color.vpn_bar_muted)) }
    private val latencyIndicator = object : ImageView(context) {
        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (spinnerDrawnAt == null && alpha > 0f) {
                spinnerDrawnAt = SystemClock.uptimeMillis()
                scheduleLatencyResult()
            }
        }
    }.apply {
        id = R.id.vpn_bar_delay_indicator
        contentDescription = context.getString(R.string.vpn_bar_latency_checking)
        setImageDrawable(latencySpinner)
        visibility = INVISIBLE
    }
    private val latencySlot = FrameLayout(context).apply {
        addView(latency, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER_VERTICAL))
        addView(latencyIndicator, LayoutParams(dp(16), dp(16), Gravity.END or Gravity.CENTER_VERTICAL))
    }
    private val latencySwap = ContentSwap(latencySlot)
    private val down = RateRow("\u25bc", R.id.vpn_bar_down_arrow)
    private val up = RateRow("\u25b2", R.id.vpn_bar_up_arrow)
    private val toggle = VpnToggle(context)
    private val connection = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.START or Gravity.CENTER_VERTICAL
        addView(LinearLayout(context).apply {
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            addView(status, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            addView(statusDot, LinearLayout.LayoutParams(dp(8), dp(8)).apply { marginStart = dp(6) })
        }, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(latencySlot, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(4)
        })
    }
    private val statusSwap = ContentSwap(status.parent as LinearLayout)
    private val rates = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.START or Gravity.CENTER_VERTICAL
        addView(down, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        addView(up, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(5)
        })
    }
    private val panel = LinearLayout(context).apply {
        id = R.id.vpn_bar_readouts
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(76)
        setPaddingRelative(dp(14), dp(8), dp(14), dp(8))
        background = shape(color(R.color.vpn_bar_panel), 30)
        elevation = dp(4).toFloat()
        addView(rates, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        addView(toggle, LinearLayout.LayoutParams(dp(60), dp(60)))
        addView(connection, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
    }
    private var dotAnimator: ValueAnimator? = null
    private var breathe = false
    private var ready = false
    private var canTest = false
    private var layoutTextSize = 0f
    private val fitPaint = TextPaint()
    private val latencyHandler = Handler(Looper.getMainLooper())
    private var spinnerDrawnAt: Long? = null
    private var pendingLatency: LatencyResult? = null
    private val showLatencyResult = Runnable {
        pendingLatency?.let { result ->
            updateLatencyText(result.ms, result.failure)
        }
    }

    private data class LatencyResult(val ms: Int?, val failure: ControlProbeFailure?)

    init {
        clipChildren = false
        clipToPadding = false
        // The overlay owns its touch area even when the readouts cannot run a test.
        setOnTouchListener { _, _ -> true }
        setPaddingRelative(dp(14), dp(4), dp(14), dp(14))
        addView(panel, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL))
        ready = true
        renderState(BaseService.State.Idle)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val availableWidth = MeasureSpec.getSize(widthMeasureSpec)
        val panelWidth = (availableWidth - paddingStart - paddingEnd).coerceIn(0, dp(440))
        if (panel.layoutParams.width != panelWidth) panel.layoutParams.width = panelWidth
        val compact = availableWidth <= dp(320)
        val padding = (availableWidth * .05f).roundToInt().coerceIn(dp(12), dp(22))
        if (panel.paddingStart != padding) {
            panel.setPaddingRelative(padding, dp(8), padding, dp(8))
        }
        val statusSp = if (compact) 12f else 14f
        val rateSp = if (compact) 11 else 13
        val side = ((panelWidth - 2 * padding - dp(60)) / 2).coerceAtLeast(0)
        status.fit(statusSp, side - dp(8) - dp(6))
        fitPaint.set(latency.paint)
        fitPaint.textSize = android.util.TypedValue.applyDimension(
            android.util.TypedValue.COMPLEX_UNIT_SP, statusSp, resources.displayMetrics,
        )
        val metrics = fitPaint.fontMetricsInt
        val slotHeight = maxOf(dp(16), metrics.descent - metrics.ascent)
        if (latencySlot.minimumHeight != slotHeight) latencySlot.minimumHeight = slotHeight
        latency.fit(statusSp, side)
        if (layoutTextSize != statusSp || rateLayoutWidth != side) {
            layoutTextSize = statusSp
            rateLayoutWidth = side
            down.resize(rateSp, side)
            up.resize(rateSp, side)
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private var rateLayoutWidth = -1

    private fun TextView.fit(size: Float, width: Int, sample: String = text.toString()) {
        val nominal = android.util.TypedValue.applyDimension(
            android.util.TypedValue.COMPLEX_UNIT_SP, size, resources.displayMetrics,
        )
        if (width <= 2) return
        fitPaint.set(paint)
        fitPaint.textSize = nominal
        val budget = width - 1f
        // Hinted glyph widths do not scale linearly at small pixel sizes.
        while (fitPaint.measureText(sample) > budget && fitPaint.textSize > 1f) {
            fitPaint.textSize *= .97f
        }
        val fit = fitPaint.textSize
        if (kotlin.math.abs(textSize - fit) >= .05f) {
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, fit)
        }
    }

    private fun label(sp: Float, textColor: Int, gravity: Int, bold: Boolean = false) = AppCompatTextView(context).apply {
        textSize = sp
        setTextColor(color(textColor))
        this.gravity = gravity
        includeFontPadding = false
        fontFeatureSettings = "tnum"
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        if (bold) typeface = android.graphics.Typeface.DEFAULT_BOLD
    }

    fun onToggle(listener: () -> Unit) = toggle.setOnClickListener { listener() }
    fun onTest(listener: () -> Unit) {
        panel.setOnClickListener { listener() }
        panel.isClickable = canTest
        panel.isFocusable = canTest
    }

    fun renderState(next: BaseService.State, failed: Boolean = false, pendingStart: Boolean = false,
                    proxyOnly: Boolean = false, canStopService: Boolean = next.canStop, delayed: Boolean = false,
                    restartPending: Boolean = false) {
        val starting = next == BaseService.State.Connecting || pendingStart
        val stopping = next == BaseService.State.Stopping || restartPending
        val running = starting || canStopService  // a pending restart is not a running tunnel
        toggle.setRunning(running)
        toggle.isEnabled = !pendingStart && (!stopping || delayed || restartPending)
        toggle.contentDescription = context.getString(when {
            restartPending -> R.string.vpn_bar_cancel_restart
            next == BaseService.State.Idle || next == BaseService.State.Stopping -> R.string.vpn_bar_refresh
            pendingStart -> R.string.vpn_bar_connecting
            proxyOnly && running -> R.string.vpn_bar_proxy_stop
            proxyOnly -> R.string.vpn_bar_proxy_start
            running -> R.string.vpn_bar_stop
            else -> R.string.vpn_bar_start
        })
        val statusText = context.getString(when {
            failed -> R.string.vpn_bar_failed
            delayed && (next == BaseService.State.Stopping || restartPending) -> R.string.vpn_bar_stop_delayed
            delayed && starting -> R.string.vpn_bar_start_delayed
            starting -> R.string.vpn_bar_connecting
            next == BaseService.State.Idle -> R.string.vpn_bar_sync
            next.connected && proxyOnly -> R.string.service_mode_proxy
            next.connected -> R.string.vpn_bar_connected
            next == BaseService.State.Stopping -> R.string.vpn_bar_stopping
            else -> R.string.vpn_bar_idle
        })
        val statusColor = color(if (failed) R.color.vpn_bar_red else R.color.vpn_bar_text)
        if (status.text != statusText || status.currentTextColor != statusColor) {
            statusSwap.change(status, status, animate = status.text.isNotEmpty()) {
                status.text = statusText
                status.setTextColor(statusColor)
                requestLayout()
            }
        }
        statusDot.background = shape(color(when {
            failed -> R.color.vpn_bar_red
            next.connected -> R.color.vpn_bar_green
            else -> R.color.vpn_bar_idle_color
        }), 8)
        renderDotAnimation(starting)
        canTest = next.connected
        panel.isClickable = canTest && panel.hasOnClickListeners()
        panel.isFocusable = panel.isClickable
        if (!next.connected) {
            updateLatencyText(null, null)
            renderSpeed(null, null)
        }
    }

    internal fun renderLatency(ms: Int?, checking: Boolean = false, failure: ControlProbeFailure? = null) {
        if (checking) {
            // A replacement test supersedes any result still waiting for display.
            latencyHandler.removeCallbacks(showLatencyResult)
            pendingLatency = null
            if (latencyIndicator.visibility != VISIBLE) {
                latencySwap.change(latency, latencyIndicator) {
                    latency.visibility = INVISIBLE
                    latencyIndicator.visibility = VISIBLE
                    updateLatencyAnimation()
                }
            }
        } else if (latencyIndicator.visibility == VISIBLE) {
            pendingLatency = LatencyResult(ms, failure)
            scheduleLatencyResult()
        } else {
            updateLatencyText(ms, failure)
        }
    }

    private fun scheduleLatencyResult() {
        val drawnAt = spinnerDrawnAt ?: return
        if (pendingLatency == null) return
        latencyHandler.removeCallbacks(showLatencyResult)
        val deadline = drawnAt + 150L
        if (SystemClock.uptimeMillis() >= deadline) showLatencyResult.run()
        else latencyHandler.postAtTime(showLatencyResult, deadline)
    }

    private fun stopLatencyIndicator() {
        latencyHandler.removeCallbacks(showLatencyResult)
        pendingLatency = null
        spinnerDrawnAt = null
        latencySpinner.stop()
        latencyIndicator.visibility = INVISIBLE
        latency.visibility = VISIBLE
    }

    private fun updateLatencyAnimation() {
        if (latencyIndicator.visibility == VISIBLE && isAttachedToWindow && isShown && windowVisibility == VISIBLE) {
            if (context.motionEnabled()) latencySpinner.start()
        } else {
            latencySpinner.stop()
            latencyHandler.removeCallbacks(showLatencyResult)
            spinnerDrawnAt = null
        }
    }

    internal fun clearLatency() {
        // A retiring result must not survive a route change as pending text or an exit bitmap.
        latencySwap.finish()
        stopLatencyIndicator()
        updateLatencyText(null, null, animate = false)
    }

    private fun updateLatencyText(ms: Int?, failure: ControlProbeFailure?, animate: Boolean = true) {
        val band = vpnLatencyBand(ms)
        val readout = if (failure != null) context.getString(failure.label)
        else context.getString(R.string.vpn_bar_latency, if (band == 0) "--" else ms.toString())
        val readoutColor = color(when {
            failure != null || band == 3 -> R.color.vpn_bar_red
            band == 1 -> R.color.vpn_bar_green
            band == 2 -> R.color.vpn_bar_yellow
            else -> R.color.vpn_bar_muted
        })
        val checking = latencyIndicator.visibility == VISIBLE
        if (!checking && latency.text == readout && latency.currentTextColor == readoutColor) return
        latencySwap.change(if (checking) latencyIndicator else latency, latency, animate = animate && latency.text.isNotEmpty()) {
            stopLatencyIndicator()
            if (latency.text != readout) {
                latency.text = readout
                requestLayout()
            }
            latency.setTextColor(readoutColor)
        }
    }

    fun renderSpeed(tx: Long?, rx: Long?, direct: Boolean = false) {
        down.update(rx, if (direct) R.string.vpn_bar_direct_download else R.string.vpn_bar_download)
        up.update(tx, if (direct) R.string.vpn_bar_direct_upload else R.string.vpn_bar_upload)
    }

    private inner class RateRow(symbol: String, arrowId: Int) : LinearLayout(this@VpnControlBar.context) {
        private val arrow = label(13f, R.color.vpn_bar_text, Gravity.CENTER).apply { id = arrowId; text = symbol }
        private val readout = label(13f, R.color.vpn_bar_text, Gravity.START).apply {
            textDirection = TEXT_DIRECTION_LTR
        }
        private val unitColor = color(R.color.vpn_bar_muted)
        private var displayedRate: VpnRate? = null

        init {
            layoutDirection = LAYOUT_DIRECTION_LTR
            addView(arrow, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT))
            addView(readout, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(8)
            })
            arrow.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            readout.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        fun resize(size: Int, width: Int) {
            val rateSp = size.toFloat()
            arrow.setTextSize(rateSp)
            val widestArrow = maxOf(arrow.paint.measureText("▼"), arrow.paint.measureText("▲"))
            val arrowWidth = ceil(widestArrow.toDouble()).toInt()
            arrow.layoutParams.width = arrowWidth
            // Fit the widest reading once so both rows keep the same type size during live updates.
            readout.fit(rateSp, width - arrowWidth - dp(8), "${formatVpnRate(9_990L).value} MB/s")
        }

        fun update(bytes: Long?, description: Int) {
            val rate = formatVpnRate(bytes)
            if (displayedRate != rate) {
                displayedRate = rate
                readout.text = SpannableString(rate.toString()).apply {
                    setSpan(ForegroundColorSpan(unitColor), rate.value.length + 1, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
            val descriptionText = context.getString(description, rate)
            if (contentDescription != descriptionText) contentDescription = descriptionText
        }
    }

    private fun renderDotAnimation(starting: Boolean) {
        breathe = starting
        val animate = starting && isAttachedToWindow && isShown && windowVisibility == VISIBLE && context.motionEnabled()
        if (animate && dotAnimator != null) return
        dotAnimator?.cancel()
        dotAnimator = null
        statusDot.scaleX = 1f
        statusDot.scaleY = 1f
        statusDot.backgroundTintList = null
        if (animate) dotAnimator = ValueAnimator.ofArgb(color(R.color.vpn_bar_idle_color), color(R.color.vpn_bar_yellow)).apply {
            duration = 550
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener {
                statusDot.backgroundTintList = ColorStateList.valueOf(it.animatedValue as Int)
                val scale = .85f + .33f * it.animatedFraction
                statusDot.scaleX = scale
                statusDot.scaleY = scale
            }
            start()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        renderDotAnimation(breathe)
        updateLatencyAnimation()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (ready) {
            renderDotAnimation(breathe)
            updateLatencyAnimation()
        }
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (ready) {
            renderDotAnimation(breathe)
            updateLatencyAnimation()
        }
    }

    override fun onDetachedFromWindow() {
        dotAnimator?.cancel()
        dotAnimator = null
        latencySpinner.stop()
        latencyHandler.removeCallbacks(showLatencyResult)
        spinnerDrawnAt = null
        super.onDetachedFromWindow()
    }
}

internal class VpnToggle(context: Context, private val preview: Boolean = false) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shape = Path()
    private var fill = Theme.selectedColor(context, DataStore.appTheme)
    private var ink = ThemeColor.contrastingInk(fill)

    fun setPreviewColor(color: Int, glyphColor: Int) {
        fill = color
        ink = glyphColor
        invalidate()
    }
    private val play = floatArrayOf(8.3f, 5.6f, 18.8f, 12f, 18.8f, 12f, 8.3f, 12f,
        8.3f, 12f, 18.8f, 12f, 18.8f, 12f, 8.3f, 18.4f)
    private val pause = floatArrayOf(5.9f, 6.9f, 18.1f, 6.9f, 18.1f, 9.1f, 5.9f, 9.1f,
        5.9f, 14.9f, 18.1f, 14.9f, 18.1f, 17.1f, 5.9f, 17.1f)
    private val density = resources.displayMetrics.density
    private val circleX = DoubleArray(180) { cos(it * PI / 90) }
    private val circleY = DoubleArray(180) { sin(it * PI / 90) }
    private var running = false
    private var progress = 0f
    private var spin = 0f
    private var transition: ValueAnimator? = null
    private var rotation: ValueAnimator? = null
    private var startedAt = 0L
    private var ready = false

    init {
        if (preview) {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            setRunning(true)
        } else {
            id = R.id.vpn_bar_toggle
            isFocusable = true
            if (Build.VERSION.SDK_INT >= 26) defaultFocusHighlightEnabled = false
        }
        ready = true
    }

    fun setRunning(next: Boolean) {
        if (running == next) return
        running = next
        isSelected = next
        if (next) startedAt = SystemClock.uptimeMillis()
        transition?.cancel()
        transition = null
        val target = if (next) 1f else 0f
        if (isShown && isAttachedToWindow && windowVisibility == VISIBLE) {
            transition = ValueAnimator.ofFloat(progress, target).apply {
                duration = 450
                interpolator = DecelerateInterpolator(1.5f)
                addUpdateListener { progress = it.animatedValue as Float; invalidate() }
                start()
            }
        } else {
            progress = target
            invalidate()
        }
        updateRotation()
    }

    private fun updateRotation() {
        if (!running || !isAttachedToWindow || !isShown || windowVisibility != VISIBLE) {
            rotation?.cancel()
            rotation = null
        } else if (rotation == null) {
            rotation = ValueAnimator.ofFloat(spin, spin + 360f).apply {
                duration = 15000
                interpolator = LinearInterpolator()
                repeatCount = ValueAnimator.INFINITE
                addUpdateListener { spin = (it.animatedValue as Float) % 360f; invalidate() }
                start()
            }
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        updateRotation()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (ready) updateRotation()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (ready) updateRotation()
    }

    override fun onDetachedFromWindow() {
        transition?.cancel()
        transition = null
        rotation?.cancel()
        rotation = null
        progress = if (running) 1f else 0f
        super.onDetachedFromWindow()
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = "android.widget.ToggleButton"
        info.isCheckable = true
        info.isChecked = running
    }

    override fun drawableStateChanged() {
        super.drawableStateChanged()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.save()
        canvas.translate(width / 2f, height / 2f)
        if (isFocused && !isPressed) {
            paint.color = fill
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = density
            canvas.drawCircle(0f, 0f, minOf(width, height) / 2f - density / 2f, paint)
        }
        val pressScale = if (isPressed) .94f else 1f
        canvas.scale(pressScale, pressScale)
        // The HTML canvas maps a 130-unit drawing to 58dp × 1.3.
        val canvasUnit = 58f * density / 100f * if (!Theme.usingNightMode()) .97f else 1f
        val phase = (spin + 40f * progress) * PI / 180
        shape.rewind()
        for (i in circleX.indices) {
            val angle = 9 * (i * PI / 90 - phase + PI / 2)
            val wave = cos(angle) - .14 * cos(2 * angle)
            val radius = (50 + progress * (2 * wave - 2)) * canvasUnit
            val x = (radius * circleX[i]).toFloat()
            val y = (radius * circleY[i]).toFloat()
            if (i == 0) shape.moveTo(x, y) else shape.lineTo(x, y)
        }
        shape.close()
        paint.color = fill
        paint.style = Paint.Style.FILL
        canvas.drawPath(shape, paint)

        val elapsed = (SystemClock.uptimeMillis() - startedAt) % 2600L
        val blink = if (running && rotation?.isRunning == true && elapsed in 2440L..2599L) {
            val t = (elapsed - 2440f) / 160f
            1f - .94f * (if (t < .4f) t / .4f else (1f - t) / .6f)
        } else 1f
        val glyphUnit = 36f / 24f * canvasUnit
        canvas.scale(glyphUnit, glyphUnit * blink)
        canvas.rotate(progress * 90f)
        canvas.translate(-12f, -12f)
        paint.color = ink
        paint.style = Paint.Style.FILL_AND_STROKE
        paint.strokeWidth = 1.6f
        paint.strokeJoin = Paint.Join.ROUND
        if (progress == 0f) {
            shape.rewind()
            shape.moveTo(play[0], play[1])
            shape.lineTo(play[2], play[3])
            shape.lineTo(play[14], play[15])
            shape.close()
            canvas.drawPath(shape, paint)
        } else for (start in 0..8 step 8) {
            shape.rewind()
            for (vertex in start until start + 8 step 2) {
                val x = play[vertex] + (pause[vertex] - play[vertex]) * progress
                val y = play[vertex + 1] + (pause[vertex + 1] - play[vertex + 1]) * progress
                if (vertex == start) shape.moveTo(x, y) else shape.lineTo(x, y)
            }
            shape.close()
            canvas.drawPath(shape, paint)
        }
        canvas.restore()
    }
}
