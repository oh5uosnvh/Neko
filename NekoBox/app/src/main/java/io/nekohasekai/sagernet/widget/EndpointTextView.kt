package io.nekohasekai.sagernet.widget

import android.content.Context
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Build
import android.text.Layout
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import android.util.AttributeSet
import android.view.Gravity
import androidx.appcompat.widget.AppCompatTextView
import io.nekohasekai.sagernet.R

/**
 * Read-only endpoint label. Text remains the full source (including accessibility),
 * while onDraw fits only the host against the FINAL content width.
 *
 * Do not replace TextView.text during measure/layout: same-size RecyclerView binds
 * can skip both callbacks, and replacing text makes the framework layout stale.
 */
class EndpointTextView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null,
    defStyleAttr: Int = android.R.attr.textViewStyle,
) : AppCompatTextView(context, attrs, defStyleAttr) {
    private var cachedKey: List<Any?>? = null
    private var fittedLayout: StaticLayout? = null
    private var drawingScale = 1f
    private var leftInkInset = 0f
    private var horizontalExtent = 0f
    private var verticalExtent = 0f
    private var topInkInset = 0f
    private val inkBounds = Rect()
    internal var renderedX = 0f
        private set
    internal var renderedY = 0f
        private set
    internal var renderedScale = 1f
        private set

    init {
        isSingleLine = true
        setHorizontallyScrolling(false)
        ellipsize = null
        textDirection = TEXT_DIRECTION_LTR
    }

    internal fun fitForWidth(value: String, width: Int): String =
        EndpointLabelFormatter.fit(value, width.toFloat()) { Layout.getDesiredWidth(it, paint) }

    private fun singleLineLayout(value: String, metrics: TextPaint): StaticLayout {
        // This is a SHAPING canvas, not the available display width. Android 15
        // can shape a line wider than getDesiredWidth() (notably punctuation and
        // five-digit ports). Building at ceil(getDesiredWidth()) then wraps the
        // final digit to line two. Never use a tight width for shaping.
        val shapingWidth = 1 shl 24
        return if (Build.VERSION.SDK_INT >= 23) {
            StaticLayout.Builder.obtain(value, 0, value.length, metrics, shapingWidth)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setTextDirection(TextDirectionHeuristics.LTR)
                .setIncludePad(includeFontPadding)
                .setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE)
                .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE)
                .build()
        } else {
            @Suppress("DEPRECATION")
            StaticLayout(value, metrics, shapingWidth, Layout.Alignment.ALIGN_NORMAL,
                1f, 0f, includeFontPadding)
        }
    }

    override fun onDraw(canvas: Canvas) {
        val available = width - compoundPaddingLeft - compoundPaddingRight
        if (available <= 0 || text.isNullOrEmpty()) {
            cachedKey = null
            fittedLayout = null
            return
        }
        // Preserve the source but normalize controls in this one-line label.
        val rawSource = text.toString()
        val source = if (rawSource.any { it.isISOControl() || it == '\u2028' || it == '\u2029' }) {
            rawSource.map { if (it.isISOControl() || it == '\u2028' || it == '\u2029') ' ' else it }.joinToString("")
        } else rawSource
        // Use the live Paint for cache comparison; allocate a snapshot only on
        // misses. TextPaint.set() also copies TextPaint-specific properties.
        val live = paint
        val key = listOf(source, available, live.textSize, live.textScaleX,
            live.textSkewX, live.typeface, live.flags, live.letterSpacing,
            live.fontFeatureSettings, live.textLocale, includeFontPadding,
            live.isElegantTextHeight, live.hinting,
            if (Build.VERSION.SDK_INT >= 24) live.textLocales else null,
            if (Build.VERSION.SDK_INT >= 26) live.fontVariationSettings else null)
        if (key != cachedKey) {
            val metrics = TextPaint().apply { set(live) }
            val budget = (available - 1).coerceAtLeast(1).toFloat()
            var lastValue = ""
            var lastLayout: StaticLayout? = null
            fun shapedExtent(value: String): Float {
                val shaped = singleLineLayout(value, metrics)
                check(shaped.lineCount == 1) { "Endpoint shaping must remain one line" }
                metrics.getTextBounds(value, 0, value.length, inkBounds)
                lastValue = value
                lastLayout = shaped
                return maxOf(shaped.getLineWidth(0), inkBounds.right.toFloat()) - minOf(0, inkBounds.left)
            }
            // Fit using the ACTUAL shaped line, not another width approximation.
            val display = EndpointLabelFormatter.fit(source, budget, ::shapedExtent)
            val label = if (lastValue == display) requireNotNull(lastLayout) else singleLineLayout(display, metrics)
            fittedLayout = label
            metrics.getTextBounds(display, 0, display.length, inkBounds)
            leftInkInset = -minOf(0, inkBounds.left).toFloat()
            horizontalExtent = maxOf(label.getLineWidth(0), inkBounds.right.toFloat()) + leftInkInset
            drawingScale = minOf(1f, budget / horizontalExtent.coerceAtLeast(1f))
            // Only a port specification wider than the ENTIRE row is compressed.
            // Normal addresses never wrap or shrink to compensate for two lines.
            val baseline = label.getLineBaseline(0)
            topInkInset = -minOf(0, baseline + inkBounds.top).toFloat()
            verticalExtent = maxOf(label.height, baseline + inkBounds.bottom).toFloat() + topInkInset
            cachedKey = key
        }
        val label = fittedLayout ?: return
        label.paint.color = currentTextColor
        label.paint.drawableState = drawableState
        val verticalPadding = compoundPaddingTop + compoundPaddingBottom
        val visibleHeight = height - verticalPadding
        if (visibleHeight <= 0) return
        // The row animates its height. Keep the label laid out against its
        // full height and clip to the current frame without squeezing glyphs.
        val rowHeight = resources.getDimensionPixelSize(R.dimen.profile_card_address_row_height)
        val contentHeight = maxOf(height, rowHeight) - verticalPadding
        val scale = minOf(drawingScale, (contentHeight - 1).coerceAtLeast(1) / verticalExtent)
        val drawnHeight = verticalExtent * scale
        val top = when (gravity and Gravity.VERTICAL_GRAVITY_MASK) {
            Gravity.CENTER_VERTICAL -> compoundPaddingTop + (contentHeight - drawnHeight).coerceAtLeast(0f) / 2f
            Gravity.BOTTOM -> compoundPaddingTop + (contentHeight - drawnHeight).coerceAtLeast(0f)
            else -> compoundPaddingTop.toFloat()
        }
        renderedX = compoundPaddingLeft + leftInkInset * scale
        renderedY = top + topInkInset * scale
        renderedScale = scale
        val checkpoint = canvas.save()
        try {
            canvas.clipRect(compoundPaddingLeft, compoundPaddingTop,
                width - compoundPaddingRight, compoundPaddingTop + visibleHeight)
            canvas.translate(compoundPaddingLeft.toFloat(), top)
            canvas.scale(scale, scale)
            canvas.translate(leftInkInset, topInkInset)
            label.draw(canvas)
        } finally {
            canvas.restoreToCount(checkpoint)
        }
    }

    /** Actual last rendered layout, for pixel-boundary regression assertions. */
    internal val renderedLayout: Layout? get() = fittedLayout
}
