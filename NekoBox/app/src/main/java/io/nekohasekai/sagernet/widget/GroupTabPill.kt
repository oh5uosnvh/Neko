package io.nekohasekai.sagernet.widget

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Typeface
import android.os.Build
import android.text.Layout
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import android.text.TextUtils
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.view.animation.LinearInterpolator
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import androidx.appcompat.widget.AppCompatTextView
import com.google.android.material.tabs.TabLayout

internal object GroupPillText {
    private const val WIDTH_REFERENCE = "\u897f\u897f\u897f\u897f\u897f\u897f\u897f"

    fun limit(name: CharSequence, paint: TextPaint, available: Float = Float.MAX_VALUE): CharSequence =
        TextUtils.ellipsize(name, paint, minOf(kotlin.math.ceil(paint.measureText(WIDTH_REFERENCE)), available.coerceAtLeast(0f)),
            TextUtils.TruncateAt.END)
}

/** Text only. The scrolling strip draws the shared background and selection. */
class GroupTabPill(context: Context) : AppCompatTextView(context) {
    private val regular = Typeface.create(typeface, Typeface.NORMAL)
    private val bold = Typeface.create(typeface, Typeface.BOLD)
    private val measuringPaint = TextPaint()
    private var boldWidth = 0
    private var labelLines: LabelLines? = null
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val extraWidth = dp(GroupTabUpdateMotion.SLOT_DP)
    internal var subscriptionGroupId: Long? = null
        private set
    private var updating = false
    private var updateProgress = 0f
    private var angle = 0f
    private var updateMotion: ValueAnimator? = null
    private var rotation: ValueAnimator? = null
    private var updateStrip: GroupPillTabLayout? = null
    internal val hasUpdateDecoration get() = updating || updateProgress > 0f
    internal val updateExtensionFraction get() = GroupTabUpdateMotion.extension(updateProgress)
    internal val updateExtension get() = extraWidth * updateExtensionFraction
    private val addPaint = Paint().apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.ADD)
    }
    internal var selectionWeight = 0f
        private set

    private class LabelLines(
        val text: CharSequence,
        val available: Int,
        val textSize: Float,
        val color: Int,
        val normal: Layout,
        val bold: Layout,
    )

    init {
        val night = resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
        setTextColor(if (night) Color.WHITE else Color.BLACK)
        typeface = regular
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        setPadding(dp(14), dp(6), dp(14), dp(6))
        minHeight = dp(34)
        setSingleLine(true)
        // TextView otherwise lays out this centered line at VERY_WIDE and scrolls
        // to its center on pre-draw. Our custom line already fits the tab viewport.
        setHorizontallyScrolling(false)
        ellipsize = TextUtils.TruncateAt.END
        gravity = android.view.Gravity.CENTER
        isClickable = false; isFocusable = false
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // Reserve the larger text width in both states so switching weight cannot
        // move the surrounding names or change the horizontal scroll range.
        boldWidth = labelWidth(bold) + paddingLeft + paddingRight
        val width = maxOf(labelWidth(regular) + paddingLeft + paddingRight, boldWidth)
        val measured = resolveSize(width, widthMeasureSpec)
        super.onMeasure(View.MeasureSpec.makeMeasureSpec(measured, View.MeasureSpec.EXACTLY), heightMeasureSpec)
    }

    internal fun selectionWidth(): Int = minOf(width, boldWidth)

    private fun labelWidth(face: Typeface): Int {
        measuringPaint.set(paint)
        measuringPaint.typeface = face
        val displayText = transformationMethod?.getTransformation(text, this) ?: text
        return kotlin.math.ceil(Layout.getDesiredWidth(displayText ?: "", measuringPaint).toDouble()).toInt()
    }

    private fun linesForDrawing(): LabelLines? {
        val displayText = transformationMethod?.getTransformation(text, this) ?: text ?: ""
        val available = width - compoundPaddingLeft - compoundPaddingRight
        if (available <= 0 || displayText.isEmpty()) return null
        val color = currentTextColor
        val cached = labelLines
        if (cached != null && TextUtils.equals(displayText, cached.text) && available == cached.available &&
            textSize == cached.textSize && color == cached.color) return cached

        val normalPaint = TextPaint().apply { set(paint); typeface = regular; this.color = color }
        val boldPaint = TextPaint().apply { set(paint); typeface = bold; this.color = color }
        // Shape complete runs on the destination canvas (including font fallback and emoji).
        // Do not cache offscreen text bitmaps: their density and software rasterization can
        // differ from the hardware-accelerated window used by the tab strip.
        val normalText = TextUtils.ellipsize(displayText, normalPaint, available.toFloat(), TextUtils.TruncateAt.END)
        val boldText = TextUtils.ellipsize(displayText, boldPaint, available.toFloat(), TextUtils.TruncateAt.END)
        val visible = if (normalText.length <= boldText.length) normalText else boldText
        if (visible.isEmpty()) return null
        return LabelLines(displayText.toString(), available, textSize, color,
            textLine(visible, normalPaint, available), textLine(visible, boldPaint, available)
        ).also { labelLines = it }
    }

    @Suppress("DEPRECATION") // StaticLayout.Builder is API 23.
    private fun textLine(text: CharSequence, paint: TextPaint, width: Int): StaticLayout =
        if (Build.VERSION.SDK_INT >= 23) {
            StaticLayout.Builder.obtain(text, 0, text.length, paint, width)
                .setTextDirection(TextDirectionHeuristics.FIRSTSTRONG_LTR)
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .setIncludePad(includeFontPadding)
                .setMaxLines(1)
                .build()
        } else {
            StaticLayout(text, paint, width, Layout.Alignment.ALIGN_CENTER, 1f, 0f, includeFontPadding)
        }

    override fun onDraw(canvas: Canvas) {
        val lines = linesForDrawing()
        val base = baseline
        if (lines == null || base < 0) {
            super.onDraw(canvas)
            return
        }
        val opacity = Color.alpha(lines.color)
        val weight = selectionWeight.coerceIn(0f, 1f)
        when (weight) {
            0f -> drawLine(canvas, lines.normal, base, opacity)
            1f -> drawLine(canvas, lines.bold, base, opacity)
            else -> {
                // Blend the runs before compositing onto the moving capsule. Two SRC_OVER
                // passes would dim the overlapping strokes halfway through the transition.
                val bounds = canvas.saveLayer(0f, 0f, width.toFloat(), height.toFloat(), null)
                val boldAlpha = (opacity * weight).roundToInt()
                drawLine(canvas, lines.normal, base, opacity - boldAlpha)
                val additive = canvas.saveLayer(0f, 0f, width.toFloat(), height.toFloat(), addPaint)
                drawLine(canvas, lines.bold, base, boldAlpha)
                canvas.restoreToCount(additive)
                canvas.restoreToCount(bounds)
            }
        }
    }

    private fun drawLine(canvas: Canvas, line: Layout, base: Int, alpha: Int) {
        val save = canvas.save()
        val paint = line.paint
        val initialAlpha = paint.alpha
        try {
            paint.alpha = alpha
            canvas.translate(compoundPaddingLeft.toFloat(), (base - line.getLineBaseline(0)).toFloat())
            line.draw(canvas)
        } finally {
            paint.alpha = initialAlpha
            canvas.restoreToCount(save)
        }
    }

    internal fun bindSubscription(strip: GroupPillTabLayout, id: Long?) {
        if (updateStrip === strip && subscriptionGroupId == id) return
        updateStrip = strip
        subscriptionGroupId = id
        showSubscriptionUpdate(id != null && strip.isSubscriptionUpdating(id), animate = false)
    }

    internal fun showSubscriptionUpdate(active: Boolean, animate: Boolean) {
        val target = GroupTabUpdateMotion.target(active)
        if (animate && updating == active) return
        updating = active
        cancelUpdateMotion()
        if (active) updateStrip?.subscriptionDecorated = true
        if (!animate || !canAnimateContent() || updateProgress == target) {
            settleUpdate()
            return
        }
        val animation = ValueAnimator.ofFloat(updateProgress, target).apply {
            duration = GroupTabUpdateMotion.duration(updateProgress, active)
            interpolator = LinearInterpolator()
            addUpdateListener { renderUpdateProgress(it.animatedValue as Float) }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (updateMotion !== animation) return
                    updateMotion = null
                    settleUpdate()
                }
            })
        }
        updateMotion = animation
        animation.start()
    }

    private fun renderUpdateProgress(progress: Float) {
        updateProgress = progress
        syncRotation()
        invalidate()
        updateStrip?.invalidate()
    }

    private fun settleUpdate() {
        cancelUpdateMotion()
        renderUpdateProgress(GroupTabUpdateMotion.target(updating))
    }

    private fun syncRotation() {
        if (GroupTabUpdateMotion.ring(updateProgress) <= 0f || !isAttachedToWindow ||
            !isShown || windowVisibility != View.VISIBLE) {
            stopRotation()
        } else if (rotation == null && context.motionEnabled()) {
            val spin = ValueAnimator.ofFloat(angle, angle + 360f).apply {
                duration = 850L
                repeatCount = ValueAnimator.INFINITE
                interpolator = LinearInterpolator()
                addUpdateListener {
                    angle = (it.animatedValue as Float) % 360f
                    updateStrip?.invalidate()
                }
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        if (rotation === animation) rotation = null
                    }
                })
            }
            rotation = spin
            spin.start()
        }
    }

    private fun stopRotation() {
        val spin = rotation
        rotation = null
        spin?.cancel()
        angle = 0f
    }

    private fun cancelUpdateMotion() {
        val animation = updateMotion
        updateMotion = null
        animation?.cancel()
    }

    internal fun drawUpdateRing(canvas: Canvas, x: Float, y: Float) {
        val opacity = GroupTabUpdateMotion.ring(updateProgress)
        if (opacity <= 0f) return
        val radius = extraWidth * .29f
        val color = currentTextColor
        val save = canvas.save()
        val scale = .65f + .35f * opacity
        canvas.scale(scale, scale, x, y)
        canvas.rotate(angle, x, y)
        dotPaint.color = color
        for (index in DOT_X.indices) {
            dotPaint.alpha = (Color.alpha(color) * opacity * (.30f + .70f * index / DOT_X.lastIndex)).roundToInt()
            canvas.drawCircle(x + radius * DOT_X[index], y + radius * DOT_Y[index], extraWidth * .074f, dotPaint)
        }
        canvas.restoreToCount(save)
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (subscriptionGroupId == null) return
        if (isShown) syncRotation() else settleUpdate()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (subscriptionGroupId == null) return
        if (visibility == View.VISIBLE) syncRotation() else settleUpdate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (subscriptionGroupId != null) settleUpdate()
    }

    override fun onDetachedFromWindow() {
        cancelUpdateMotion()
        stopRotation()
        // TabLayout may recycle the TabView; the next binding supplies its own ID and state.
        super.onDetachedFromWindow()
    }

    internal fun renderSelectionWeight(weight: Float) {
        if (selectionWeight == weight) return
        selectionWeight = weight
        invalidate()
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density + .5f).toInt()
    companion object {
        private const val DOT_COUNT = 8
        private val DOT_X = FloatArray(DOT_COUNT) { cos(2 * PI * it / DOT_COUNT).toFloat() }
        private val DOT_Y = FloatArray(DOT_COUNT) { sin(2 * PI * it / DOT_COUNT).toFloat() }

        fun bindTab(tab: TabLayout.Tab, label: CharSequence?, limitGroupName: Boolean = false) {
            tab.text = label; tab.contentDescription = label
            val existing = tab.customView as? GroupTabPill
            val pill = existing ?: GroupTabPill(tab.view.context).also { tab.customView = it }
            pill.text = if (limitGroupName && label != null) {
                // Use the same visible text for both weights so selection does not shift the strip.
                val normal = GroupPillText.limit(label, TextPaint(pill.paint).apply { typeface = pill.regular })
                val selected = GroupPillText.limit(label, TextPaint(pill.paint).apply { typeface = pill.bold })
                if (normal.length <= selected.length) normal else selected
            } else label
            pill.minimumWidth = 0
            pill.layoutParams = (pill.layoutParams ?: ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )).apply { width = ViewGroup.LayoutParams.WRAP_CONTENT }
            pill.forceLayout()
            pill.requestLayout()
            // Material's TabView/indicator also cache measure specs. Invalidate the
            // existing chain, keeping the selected tab and scroll position intact.
            var parent: android.view.ViewParent? = pill.parent
            while (parent is View) {
                parent.forceLayout()
                parent.requestLayout()
                if (parent is TabLayout) break
                parent = (parent as View).parent
            }
        }
    }
}
