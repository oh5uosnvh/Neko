package io.nekohasekai.sagernet.widget

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import androidx.core.view.OneShotPreDrawListener
import androidx.core.view.doOnPreDraw
import androidx.interpolator.view.animation.FastOutSlowInInterpolator
import com.google.android.material.tabs.TabLayout
import kotlin.math.abs
import kotlin.math.roundToInt

/** Animates stable pills between their old and new viewport bounds after one layout. */
internal class GroupPillMotion(private val strip: GroupPillTabLayout) {
    private data class Frame(val center: Float, val top: Float, val width: Int, val height: Int,
                             val scale: Float, val alpha: Float) {
        val left get() = center - width / 2f
        val right get() = center + width / 2f
    }

    private class Ghost(val bitmap: Bitmap, var frame: Frame)

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private var ghosts = emptyMap<Long, Ghost>()
    private var pending: OneShotPreDrawListener? = null
    private var animator: ValueAnimator? = null
    private var bound = emptyMap<Long, TabLayout.Tab>()
    private var selected: Long? = null
    // A second mutation before layout must start from the last drawable geometry,
    // rather than reading zero or recycled bounds from the new TabViews.
    private var pendingFrames: Map<Long, Frame>? = null

    fun change(
        before: Map<Long, TabLayout.Tab>,
        afterIds: List<Long>,
        selectedId: Long?,
        revealSelection: Boolean,
        update: () -> Map<Long, TabLayout.Tab>,
        alignSelection: () -> Unit,
    ) {
        val scroll = strip.scrollX
        // Preserve a manually browsed viewport, or follow the selection after the tabs change.
        val wasCentered = before[selectedId]?.let { abs(scroll - strip.selectionScrollX(it.position)) <= 1 } == true
        val frames = pendingFrames ?: before.mapNotNull { (id, tab) ->
            frame(tab)?.let { id to it }
        }.toMap()
        val afterSet = afterIds.toHashSet()
        val selectionStart = when {
            revealSelection -> 0f
            selectedId == selected -> strip.mutationSelectionProgress
            else -> 1f
        }
        val departing = ghosts.filterKeys { it !in afterSet }.toMutableMap()
        val returning = ghosts.filterKeys { it in afterSet }.mapValues { it.value.frame }
        for ((id, oldFrame) in frames) {
            if (id in afterSet || id in departing || oldFrame.alpha <= 0f ||
                oldFrame.right <= 0f || oldFrame.left >= strip.width) continue
            val tab = before[id] ?: continue
            val pill = tab.customView as? GroupTabPill ?: continue
            if (pill.width == 0 || pill.height == 0) continue
            val bitmap = Bitmap.createBitmap(pill.width, pill.height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            strip.drawMutationSelectionSnapshot(canvas, tab)
            pill.draw(canvas)
            departing[id] = Ghost(bitmap, oldFrame)
        }

        finish()
        selected = selectedId
        strip.lockViewport(scroll, strip.selectedTabPosition)
        bound = update()
        alignSelection()
        strip.settleSelection(bound[selectedId]?.position ?: -1)
        strip.renderMutationSelection(selectionStart)
        pendingFrames = frames
        ghosts = departing
        val oldOrder = before.keys.toList()
        pending = strip.doOnPreDraw {
            pending = null
            pendingFrames = null
            alignSelection()
            val selectedTab = bound[selectedId]
            strip.settleSelection(selectedTab?.position ?: -1)
            val endScroll = if ((revealSelection || wasCentered) && selectedTab != null) {
                strip.selectionScrollX(selectedTab.position)
            } else scroll.coerceIn(0, strip.scrollRange())

            strip.updateLockedViewport(endScroll)
            val target = bound.mapNotNull { (id, tab) -> frame(tab)?.let { id to it } }.toMap()
            val rtl = strip.layoutDirection == View.LAYOUT_DIRECTION_RTL
            val starts = target.mapValues { (id, end) ->
                frames[id] ?: returning[id] ?: end.copy(
                    center = gapCenter(id, afterIds, frames, end.center, rtl), scale = 0f, alpha = 0f,
                )
            }
            val leaving = ghosts.mapValues { (id, ghost) ->
                val start = ghost.frame
                start to gapCenter(id, oldOrder, target, start.center, rtl)
            }
            strip.drawLeavingPills = { canvas ->
                for (ghost in ghosts.values) {
                    val frame = ghost.frame
                    val save = canvas.save()
                    canvas.translate(frame.left, frame.top)
                    canvas.scale(frame.scale, frame.scale, frame.width / 2f, frame.height / 2f)
                    paint.alpha = (255 * frame.alpha).roundToInt()
                    canvas.drawBitmap(ghost.bitmap, 0f, 0f, paint)
                    canvas.restoreToCount(save)
                }
            }
            fun render(progress: Float) {
                for ((id, end) in target) {
                    val tab = bound.getValue(id)
                    val pill = tab.customView as? GroupTabPill ?: continue
                    val start = starts.getValue(id)
                    tab.view.translationX = mix(start.center, end.center, progress) - end.center
                    pill.scaleX = mix(start.scale, 1f, progress)
                    pill.scaleY = pill.scaleX
                    pill.alpha = mix(start.alpha, 1f, progress)
                }
                // Keep one accent at a time: the old pill shrinks into the gap as
                // neighbors start moving; the replacement grows during their last stretch.
                val exit = if (revealSelection) (progress / .5f).coerceIn(0f, 1f) else progress
                val enter = if (revealSelection) ((progress - .5f) / .5f).coerceIn(0f, 1f) else progress
                for ((id, pair) in leaving) {
                    val (start, center) = pair
                    ghosts.getValue(id).frame = start.copy(center = mix(start.center, center, exit),
                        scale = start.scale * (1f - exit), alpha = start.alpha * (1f - exit))
                }
                strip.renderMutationSelection(mix(selectionStart, 1f, enter))
            }
            // Install the start transforms in this pre-draw, before the new layout can be seen.
            render(0f)
            animator = ValueAnimator.ofFloat(0f, 1f).also { motion ->
                motion.duration = 280L
                motion.interpolator = FastOutSlowInInterpolator()
                motion.addUpdateListener { render(it.animatedValue as Float) }
                motion.addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) = finish()
                })
            }
            animator?.start()
        }
        strip.invalidate()
    }

    private fun frame(tab: TabLayout.Tab): Frame? {
        val pill = tab.customView as? GroupTabPill ?: return null
        val view = tab.view
        if (pill.width == 0 || pill.height == 0) return null
        val parent = strip.getChildAt(0)
        return Frame(parent.left + view.x + pill.left + pill.width / 2f - strip.scrollX,
            (parent.top + view.top + pill.top).toFloat(), pill.width, pill.height,
            pill.scaleX, pill.alpha)
    }

    private fun gapCenter(id: Long, order: List<Long>, frames: Map<Long, Frame>, fallback: Float, rtl: Boolean): Float {
        val index = order.indexOf(id)
        if (index < 0) return fallback
        val before = (index - 1 downTo 0).firstNotNullOfOrNull { frames[order[it]] }
        val after = (index + 1 until order.size).firstNotNullOfOrNull { frames[order[it]] }
        val start = if (rtl) before?.left else before?.right
        val end = if (rtl) after?.right else after?.left
        return when {
            start != null && end != null -> (start + end) / 2f
            start != null -> start
            end != null -> end
            else -> fallback
        }
    }

    fun finish() {
        if (pending == null && animator == null && !strip.isViewportLocked) return
        pending?.removeListener()
        pending = null
        pendingFrames = null
        animator?.let { it.removeAllListeners(); it.removeAllUpdateListeners(); it.cancel() }
        animator = null
        strip.drawLeavingPills = null
        ghosts = emptyMap()
        for (tab in bound.values) {
            tab.view.translationX = 0f
            (tab.customView as? GroupTabPill)?.apply {
                scaleX = 1f
                scaleY = 1f
                alpha = 1f
            }
        }
        strip.settleSelection(bound[selected]?.position ?: -1)
        strip.renderMutationSelection(1f)
        bound = emptyMap()
        strip.unlockViewport()
        strip.invalidate()
    }

    private fun mix(from: Float, to: Float, progress: Float) = from + (to - from) * progress
}
