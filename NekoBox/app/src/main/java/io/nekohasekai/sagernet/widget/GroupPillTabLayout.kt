package io.nekohasekai.sagernet.widget

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.interpolator.view.animation.FastOutSlowInInterpolator
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.tabs.TabLayout
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.bg.SubscriptionUpdateMonitor
import io.nekohasekai.sagernet.group.GroupUpdater
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** One scrolling track with one indicator painted behind the tab labels. */
class GroupPillTabLayout @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = R.attr.tabStyle,
) : TabLayout(context, attrs, defStyleAttr) {
    var manualCentering = false
    internal var fillShortGroupRow = false
    internal var onGroupTap: ((Int) -> Unit)? = null
    internal var drawLeavingPills: ((Canvas) -> Unit)? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val surface = ContextCompat.getColor(context, R.color.pre26_card_surface)
    private val accent = context.obtainStyledAttributes(intArrayOf(R.attr.colorMaterial300)).let {
        try { it.getColor(0, android.graphics.Color.BLACK) } finally { it.recycle() }
    }
    private val track = RectF()
    private val updatingPill = RectF()
    private var subscriptionUpdates = emptySet<Long>()
    internal var subscriptionDecorated = false

    internal fun observeSubscriptionUpdates(owner: LifecycleOwner) {
        owner.lifecycleScope.launch {
            owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                var animate = false
                try {
                    combine(GroupUpdater.updateStates, SubscriptionUpdateMonitor.activeGroups(context).onStart { emit(emptySet()) }) { local, remote ->
                        local.keys + remote
                    }.collect { active ->
                        renderSubscriptionUpdates(active, animate)
                        animate = true
                    }
                } finally {
                    renderSubscriptionUpdates(emptySet(), animate = false)
                }
            }
        }
    }

    internal fun isSubscriptionUpdating(id: Long): Boolean = id in subscriptionUpdates

    internal fun renderSubscriptionUpdates(active: Set<Long>, animate: Boolean) {
        if (subscriptionUpdates == active && animate) return
        subscriptionUpdates = active
        for (index in 0 until tabCount) {
            val pill = label(getTabAt(index)) ?: continue
            val id = pill.subscriptionGroupId ?: continue
            pill.showSubscriptionUpdate(id in active, animate)
        }
    }
    private val path = Path()
    private val indicator = RectF()
    private val swipeEnd = RectF()
    private val animationStart = RectF()
    private var clipWidth = 0
    private var clipTop = 0
    private var clipBottom = 0
    private var activeTab: Tab? = null
    private var swipeTab: Tab? = null
    private var swipeFraction = 0f
    private var stretchSwipe = false
    private var motionFraction = 1f
    private var selectionAnimator: ValueAnimator? = null
    private var weightedFrom: GroupTabPill? = null
    private var weightedTo: GroupTabPill? = null
    private var localWeights: List<Pair<GroupTabPill, Float>>? = null

    internal fun settleSelection(position: Int) {
        stopSelectionAnimation()
        activeTab = getTabAt(position)
        swipeTab = null
        renderWeights(label(activeTab), null, 0f)
        invalidate()
    }

    internal fun followSwipe(position: Int, offset: Float, stretch: Boolean = false) {
        stopSelectionAnimation()
        activeTab = getTabAt(position)
        swipeTab = if (offset > 0f) getTabAt(position + 1) else null
        stretchSwipe = stretch
        renderPageSelection(offset)
    }

    /** The pager supplies one eased fraction for scroll, indicator and label weights. */
    internal fun beginPageSelection(from: Int, to: Int) {
        stopSelectionAnimation()
        activeTab = getTabAt(from)
        swipeTab = getTabAt(to)
        stretchSwipe = true
        renderPageSelection(0f)
    }

    internal fun renderPageSelection(progress: Float) {
        swipeFraction = progress.coerceIn(0f, 1f)
        renderWeights(label(activeTab), label(swipeTab), swipeFraction)
        invalidate()
    }

    internal fun selectionScrollX(position: Int): Int {
        val view = getTabAt(position)?.view ?: return scrollX
        val row = getChildAt(0)
        val range = scrollRange()
        if (fillShortGroupRow && range > 0) {
            // End tabs align with the physical edge; only interior tabs try to center.
            val rtl = row.layoutDirection == LAYOUT_DIRECTION_RTL
            if (position == 0) return if (rtl) range else 0
            if (position == tabCount - 1) return if (rtl) 0 else range
        }
        val viewport = width - paddingLeft - paddingRight
        return (row.left - paddingLeft + view.left + (view.width - viewport) / 2f)
            .roundToInt().coerceIn(0, range)
    }

    internal fun scrollRange(): Int =
        (getChildAt(0).width - (width - paddingLeft - paddingRight)).coerceAtLeast(0)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val row = getChildAt(0) as? LinearLayout
        if (!fillShortGroupRow || row == null) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            return
        }
        // Keep Material from equalizing widths after we assign the real slots.
        if (tabGravity != GRAVITY_START) tabGravity = GRAVITY_START
        if (row.paddingLeft != 0 || row.paddingRight != 0) row.setPadding(0, row.paddingTop, 0, row.paddingBottom)
        val gravity = (if (row.childCount == 1) Gravity.CENTER_HORIZONTAL else Gravity.START) or Gravity.CENTER_VERTICAL
        row.gravity = gravity
        for (index in 0 until row.childCount) {
            val child = row.getChildAt(index)
            val params = child.layoutParams as LinearLayout.LayoutParams
            if (params.width == WRAP_CONTENT && params.weight == 0f) continue
            params.width = WRAP_CONTENT
            params.weight = 0f
            child.forceLayout()
            row.forceLayout()
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        val viewport = measuredWidth - paddingLeft - paddingRight
        val used = (0 until row.childCount).sumOf { row.getChildAt(it).measuredWidth }
        if (row.childCount > 1 && used < viewport) {
            val spare = viewport - used
            for (index in 0 until row.childCount) {
                val child = row.getChildAt(index)
                (child.layoutParams as LinearLayout.LayoutParams).width = child.measuredWidth +
                    spare / row.childCount + if (index < spare % row.childCount) 1 else 0
                child.forceLayout()
            }
            row.forceLayout()
            row.measure(MeasureSpec.makeMeasureSpec(viewport, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(row.measuredHeight, MeasureSpec.EXACTLY))
        }
    }

    internal fun animateSelection(position: Int, duration: Long) {
        val target = getTabAt(position) ?: return
        if (target === activeTab && swipeTab == null) return
        if (!indicatorBounds()) {
            settleSelection(position)
            return
        }
        // Tools/Private DNS own a local clock. Start from the actually painted indicator
        // and label weights in case another selection interrupted their transition.
        animationStart.set(indicator)
        val targetLabel = label(target)
        val starts = ArrayList<Pair<GroupTabPill, Float>>(3)
        for (index in 0 until tabCount) {
            val pill = label(getTabAt(index)) ?: continue
            if (pill === targetLabel || pill.selectionWeight > 0f) starts.add(pill to pill.selectionWeight)
        }
        stopSelectionAnimation()
        localWeights = starts
        activeTab = target
        swipeTab = null
        motionFraction = 0f
        val motion = ValueAnimator.ofFloat(0f, 1f)
        selectionAnimator = motion
        motion.duration = duration
        motion.interpolator = FastOutSlowInInterpolator()
        motion.addUpdateListener {
            val progress = it.animatedFraction
            motionFraction = progress
            for (index in starts.indices) {
                val (pill, weight) = starts[index]
                val end = if (pill === targetLabel) 1f else 0f
                pill.renderSelectionWeight(weight + (end - weight) * progress)
            }
            invalidate()
        }
        motion.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                if (selectionAnimator !== motion) return
                selectionAnimator = null
                settleSelection(position)
            }
        })
        motion.start()
    }

    private fun stopSelectionAnimation() {
        val motion = selectionAnimator
        selectionAnimator = null
        motion?.cancel()
        motionFraction = 1f
    }

    private fun label(tab: Tab?) = tab?.customView as? GroupTabPill

    private fun renderWeights(from: GroupTabPill?, to: GroupTabPill?, fraction: Float) {
        localWeights?.let { starts ->
            for (index in starts.indices) {
                val pill = starts[index].first
                if (pill !== from && pill !== to) pill.renderSelectionWeight(0f)
            }
        }
        localWeights = null
        val oldFrom = weightedFrom
        val oldTo = weightedTo
        if (oldFrom !== from && oldFrom !== to) oldFrom?.renderSelectionWeight(0f)
        if (oldTo !== from && oldTo !== to) oldTo?.renderSelectionWeight(0f)
        from?.renderSelectionWeight(if (to == null || from === to) 1f else 1f - fraction)
        if (from !== to) to?.renderSelectionWeight(fraction)
        weightedFrom = from
        weightedTo = to
    }

    // The physical rightmost tab has no scrollable space beyond its outer edge.
    private fun extendsLeft(tab: Tab): Boolean = tab.position ==
        (if (getChildAt(0).layoutDirection == LAYOUT_DIRECTION_RTL) 0 else tabCount - 1)

    private fun bounds(tab: Tab?, out: RectF): Boolean {
        if (tab == null) return false
        val label = label(tab) ?: return false
        val view = tab.view
        val row = getChildAt(0)
        if (view.parent !== row || label.width <= 0 || label.height <= 0) return false
        val center = row.left + view.x + label.left + label.width / 2f
        val y = row.top + view.top + label.top + label.height / 2f
        val halfWidth = label.selectionWidth() / 2f
        // Fit the selected corners inside the outer capsule even at either end.
        val halfHeight = label.height / 2f
        val extension = label.updateExtension
        // Extend only the painted capsule; the label, hit target and scroll range stay put.
        out.set(center - halfWidth, y - halfHeight, center + halfWidth, y + halfHeight)
        if (extendsLeft(tab)) out.left -= extension else out.right += extension
        return true
    }

    // A selected-tab removal owns the reveal independently of taps and pager scrolling.
    internal var mutationSelectionProgress = 1f
        private set

    internal fun renderMutationSelection(progress: Float) {
        mutationSelectionProgress = progress
        label(activeTab)?.renderSelectionWeight(progress)
        invalidate()
    }

    /** Copy the painted accent into the selected pill's local snapshot before recycling its tab. */
    internal fun drawMutationSelectionSnapshot(canvas: Canvas, tab: Tab) {
        if (tab !== activeTab || !indicatorBounds()) return
        val pill = label(tab) ?: return
        val row = getChildAt(0)
        val local = RectF(indicator).apply {
            offset(-(row.left + tab.view.x + pill.left), -(row.top + tab.view.top + pill.top).toFloat())
        }
        drawSelection(canvas, local)
    }

    private fun drawSelection(canvas: Canvas, bounds: RectF) {
        val progress = mutationSelectionProgress
        if (progress <= 0f) return
        paint.color = accent
        val radius = bounds.height() / 2f
        if (progress >= 1f) {
            canvas.drawRoundRect(bounds, radius, radius, paint)
        } else {
            paint.alpha = (paint.alpha * progress).roundToInt()
            val save = canvas.save()
            canvas.scale(progress, progress, bounds.centerX(), bounds.centerY())
            canvas.drawRoundRect(bounds, radius, radius, paint)
            canvas.restoreToCount(save)
        }
    }

    private fun indicatorBounds(): Boolean {
        // Use the current row geometry. These are plain coordinate reads, not text
        // measurements; a real relayout (e.g. resize or rename) cannot leave stale endpoints.
        if (!bounds(activeTab, indicator)) return false
        if (bounds(swipeTab, swipeEnd)) {
            interpolate(indicator, swipeEnd, swipeFraction, indicator, stretchSwipe)
        } else if (motionFraction < 1f) {
            interpolate(animationStart, indicator, motionFraction, indicator)
        }
        return true
    }

    private fun interpolate(start: RectF, end: RectF, fraction: Float, out: RectF, stretch: Boolean = false) {
        val rightward = end.centerX() > start.centerX()
        // The leading edge grows first and the trailing edge catches up. Cap the
        // extra width: distant taps should not fill the entire scrolling track.
        val envelope = if (stretch) 4f * fraction * (1f - fraction) else 0f
        val extra = minOf(start.height() * .40f, kotlin.math.abs(end.centerX() - start.centerX()) * .15f) * envelope
        fun mix(a: Float, b: Float) = a + (b - a) * fraction
        out.set(mix(start.left, end.left) - extra * if (rightward) .35f else .65f,
            mix(start.top, end.top), mix(start.right, end.right) + extra * if (rightward) .65f else .35f,
            mix(start.bottom, end.bottom))
    }

    private fun drawUpdatingPillBackgrounds(canvas: Canvas) {
        if (!subscriptionDecorated) return
        var hasDecoration = false
        for (index in 0 until tabCount) {
            val tab = getTabAt(index) ?: continue
            val pill = label(tab) ?: continue
            if (!pill.hasUpdateDecoration) continue
            hasDecoration = true
            if (pill.alpha <= 0f || pill.updateExtension == 0f) continue
            if (tab === activeTab && swipeTab == null && motionFraction == 1f) continue
            if (!bounds(tab, updatingPill) || updatingPill.right <= track.left || updatingPill.left >= track.right) continue
            paint.color = ColorUtils.blendARGB(surface, accent, .24f * pill.updateExtensionFraction * pill.alpha)
            val radius = updatingPill.height() / 2f
            canvas.drawRoundRect(updatingPill, radius, radius, paint)
        }
        subscriptionDecorated = hasDecoration
    }

    override fun dispatchDraw(canvas: Canvas) {
        val row = getChildAt(0)
        if (tabCount == 0 || row.height <= 0 || width <= paddingLeft + paddingRight) {
            super.dispatchDraw(canvas)
            return
        }
        // The shell stays fixed while the real tabs scroll behind it.
        track.set((scrollX + paddingLeft).toFloat(), row.top.toFloat(),
            (scrollX + width - paddingRight).toFloat(), row.bottom.toFloat())
        val radius = track.height() / 2f
        paint.color = surface
        canvas.drawRoundRect(track, radius, radius, paint)

        if (clipWidth != track.width().toInt() || clipTop != row.top || clipBottom != row.bottom) {
            clipWidth = track.width().toInt()
            clipTop = row.top
            clipBottom = row.bottom
            path.rewind()
            path.addRoundRect(0f, track.top, clipWidth.toFloat(), track.bottom, radius, radius, Path.Direction.CW)
        }
        val stripSave = canvas.save()
        // Reuse the same rounded path as the viewport scrolls. A clip retains the
        // current transform, so restore content coordinates before drawing the children.
        canvas.translate(track.left, 0f)
        canvas.clipPath(path)
        canvas.translate(-track.left, 0f)
        drawUpdatingPillBackgrounds(canvas)
        if (indicatorBounds()) drawSelection(canvas, indicator)
        super.dispatchDraw(canvas)
        if (subscriptionDecorated) {
            for (index in 0 until tabCount) {
                val tab = getTabAt(index) ?: continue
                val pill = label(tab) ?: continue
                if (!pill.hasUpdateDecoration || pill.alpha <= 0f || pill.updateExtension == 0f) continue
                if (!bounds(tab, updatingPill) || updatingPill.right <= track.left || updatingPill.left >= track.right) continue
                // Keep the ring on the same side as the extension. Don't pin a badge
                // to the viewport after its label has scrolled entirely out of sight.
                val slot = pill.updateExtension
                val x = if (extendsLeft(tab)) {
                    if (updatingPill.left + slot >= track.right) continue
                    maxOf(updatingPill.left, track.left) + slot * .53f
                } else {
                    if (updatingPill.right - slot >= track.right) continue
                    minOf(updatingPill.right, track.right) - slot * .53f
                }
                pill.drawUpdateRing(canvas, x, updatingPill.centerY())
            }
        }
        // Departing labels use viewport coordinates but share the shell's clip.
        drawLeavingPills?.let { draw ->
            val labelsSave = canvas.save()
            canvas.translate(scrollX.toFloat(), 0f)
            draw(canvas)
            canvas.restoreToCount(labelsSave)
        }
        canvas.restoreToCount(stripSave)
    }
    override fun onDetachedFromWindow() {
        stopSelectionAnimation()
        super.onDetachedFromWindow()
    }

    // Separate from click centering: a tab rebuild must also reject animator/property
    // writes and HorizontalScrollView's computeScroll (which bypasses scrollTo).
    private var lockedScrollX: Int? = null
    internal val isViewportLocked get() = lockedScrollX != null

    internal fun lockViewport(scrollX: Int, position: Int) {
        lockedScrollX = scrollX
        stopScrollAnimations(position)
        restoreViewport()
    }

    internal fun restoreViewport() {
        lockedScrollX?.let { super.scrollTo(it, 0) }
    }

    /** Retarget after measuring the new strip, without starting another scroller. */
    internal fun updateLockedViewport(scrollX: Int) {
        lockedScrollX = scrollX
        restoreViewport()
    }

    internal fun unlockViewport() {
        if (lockedScrollX == null) return
        // Cancel again before releasing: callbacks during layout may have tried to
        // start a smooth scroll even though its frames were held by computeScroll.
        stopScrollAnimations(selectedTabPosition)
        restoreViewport()
        lockedScrollX = null
    }

    private fun stopScrollAnimations(position: Int) {
        if (position in 0 until tabCount) {
            // Reach Material directly even when a click owns manualCentering. Our
            // scrollTo override holds the snapshot while this cancels its animator.
            super.setScrollPosition(position, 0f, false, false)
        }
        // HorizontalScrollView's smoothScrollBy is final and its scroller private.
        // Two consecutive zero-distance calls enter its public abortAnimation path
        // (the second is inside ANIMATED_SCROLL_GAP), without reflection or a fling
        // that could transfer focus. The viewport lock also guards the first call.
        super.smoothScrollBy(0, 0)
        super.smoothScrollBy(0, 0)
    }

    override fun scrollTo(x: Int, y: Int) {
        if (lockedScrollX == null) super.scrollTo(x, y)
    }

    override fun computeScroll() {
        if (lockedScrollX == null) super.computeScroll()
    }

    override fun setScrollPosition(position: Int, offset: Float, updateSelectedText: Boolean) {
        if (!manualCentering && !isViewportLocked) super.setScrollPosition(position, offset, updateSelectedText)
    }
    override fun setScrollPosition(position: Int, offset: Float, updateSelectedText: Boolean,
                                   updateIndicator: Boolean) {
        if (!manualCentering && !isViewportLocked) super.setScrollPosition(position, offset, updateSelectedText, updateIndicator)
    }
    override fun selectTab(tab: Tab?, updateIndicator: Boolean) {
        // TabView.performClick selects itself after any OnClickListener. The pager,
        // not Material's private animator, must commit selection after the card slide.
        val request = onGroupTap
        if (updateIndicator && tab != null && request != null) {
            request(tab.position)
            return
        }
        // Preserve selected Tab metadata/callbacks, but do not launch a competing scroll animator.
        if (isViewportLocked && tab != null && tab.position == selectedTabPosition) return
        super.selectTab(tab, updateIndicator && !manualCentering && !isViewportLocked)
    }
}
