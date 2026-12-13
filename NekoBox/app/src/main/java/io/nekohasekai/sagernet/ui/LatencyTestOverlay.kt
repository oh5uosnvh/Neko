package io.nekohasekai.sagernet.ui

import android.view.Gravity
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup.MarginLayoutParams
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import com.google.android.material.snackbar.Snackbar
import io.nekohasekai.sagernet.widget.ConfigurationNodeList
import io.nekohasekai.sagernet.widget.LatencyTestStrip
import io.nekohasekai.sagernet.widget.useCardSurface

/** The anchor marks the top of the node area. Only the window overlay holds the strip. */
internal class LatencyTestOverlay(
    private val windowContent: FrameLayout,
    private val anchor: View,
    private val cardList: () -> ConfigurationNodeList? = { null },
    private val fallbackCardInset: Int = 0,
    onCancel: () -> Unit,
) {
    private val host = FrameLayout(windowContent.context).apply { visibility = View.INVISIBLE }
    // Use the same Material layout, theme, font scale and width constraints as a regular bar.
    // This view is only measured. It is never attached or queued with SnackbarManager.
    private val reference = Snackbar.make(anchor.context, windowContent, "0/0", Snackbar.LENGTH_SHORT).useCardSurface().view
    private val strip = LatencyTestStrip(windowContent.context).apply {
        setSizeReference(reference)
        setCancelListener(onCancel)
    }
    private val location = IntArray(2)
    private val visibleBand = Rect()
    private var lastBaseline = Int.MIN_VALUE
    private val preDraw = ViewTreeObserver.OnPreDrawListener {
        // MainActivity retains ConfigurationFragment's view when switching sections.
        val active = strip.visibility == View.VISIBLE
        host.visibility = if (active && anchor.isShown) View.VISIBLE else View.INVISIBLE
        if (active) {
            host.getLocationOnScreen(location)
            val stripBaseY = location[1] + strip.top
            val list = cardList()?.takeIf { it.isShown && it.isLaidOut }
            (list ?: anchor).getLocationOnScreen(location)
            val inset = list?.initialCardTop ?: fallbackCardInset
            val baseline = location[1] + inset - stripBaseY
            if (baseline != lastBaseline || visibleBand.right != host.width || visibleBand.bottom != host.height) {
                lastBaseline = baseline
                visibleBand.set(0, (baseline + strip.top).coerceIn(0, host.height), host.width, host.height)
                host.clipBounds = visibleBand
            }
            strip.positionAtBaseline(baseline)
        }
        true
    }

    init {
        val margins = reference.layoutParams as MarginLayoutParams
        host.addView(strip, FrameLayout.LayoutParams(margins.width, FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            leftMargin = margins.leftMargin
            rightMargin = margins.rightMargin
        })
        ViewCompat.setOnApplyWindowInsetsListener(host) { view, insets ->
            val safe = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            view.updatePadding(left = safe.left, right = safe.right)
            insets
        }
        windowContent.addView(host, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT))
        host.viewTreeObserver.addOnPreDrawListener(preDraw)
        ViewCompat.requestApplyInsets(host)
    }

    fun holdForRetest() = strip.holdForRetest()
    fun releaseRetestHold() = strip.releaseRetestHold()
    fun beginRetest() = strip.beginRetest()
    fun finishRetestPreparation(interrupted: Boolean, showSummary: Boolean) =
        strip.finishRetestPreparation(interrupted, showSummary)

    fun running(done: Int, total: Int, failed: Int) = strip.updateRunning(done, total, failed)
    fun completed(available: Int, failed: Int, interrupted: Boolean) =
        strip.showResult(available, failed, interrupted)
    fun empty(message: CharSequence) = strip.showEmpty(message)

    fun release() {
        host.viewTreeObserver.removeOnPreDrawListener(preDraw)
        strip.release()
        windowContent.removeView(host)
    }
}
