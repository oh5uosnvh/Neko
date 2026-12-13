package io.nekohasekai.sagernet.ui

import android.os.SystemClock
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.TextView
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
import io.nekohasekai.sagernet.widget.ContentSwap

/** The actual click target never scales; only its two equally reserved labels do. */
internal class GroupSubscriptionAction(
    private val target: ViewGroup,
    private val update: TextView,
    private val cancel: TextView,
) {
    enum class Mode { UPDATE, CANCEL, CANCEL_DISABLED, UPDATE_DISABLED }

    private val swap = ContentSwap(target)
    private var mode: Mode? = null
    private var tapGate = GroupSubscriptionTapGate()

    init {
        target.accessibilityDelegate = object : android.view.View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: android.view.View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = Button::class.java.name
            }
        }
    }

    fun bind(next: Mode?, animate: Boolean) {
        val previous = mode
        if (previous == next) return
        mode = next
        val wasCancel = previous == Mode.CANCEL || previous == Mode.CANCEL_DISABLED
        val isCancel = next == Mode.CANCEL || next == Mode.CANCEL_DISABLED
        val shown = if (isCancel) cancel else update
        val hidden = if (isCancel) update else cancel
        target.isEnabled = next == Mode.UPDATE || next == Mode.CANCEL
        target.isVisible = next != null
        target.contentDescription = if (next == null) null else shown.text
        // CANCELLING disables the same action, without replaying a label animation.
        if (next != null && previous != null && wasCancel != isCancel) {
            swap.change(hidden, shown, animate) {
                hidden.isInvisible = true
                shown.isVisible = true
            }
        } else if (next == null || previous == null) {
            swap.finish()
            hidden.isInvisible = true
            shown.isVisible = true
        }
    }

    fun takeClick(now: Long = SystemClock.uptimeMillis()): Mode? = when (val current = mode) {
        Mode.UPDATE, Mode.CANCEL -> current.takeIf { tapGate.accept(now) }
        else -> null
    }

    fun finishMotion() = swap.finish()

    fun reset() {
        swap.finish()
        bind(null, animate = false)
        tapGate = GroupSubscriptionTapGate()
    }
}

/** Suppress the second tap of a double-tap, even if its first tap changed the visible action. */
internal class GroupSubscriptionTapGate {
    private var lastAccepted: Long? = null

    fun accept(now: Long): Boolean {
        if (lastAccepted?.let { now - it < TAP_GUARD_MS } == true) return false
        lastAccepted = now
        return true
    }

    companion object {
        // The outgoing 90 ms + incoming 150 ms label swap completes before the next action.
        const val TAP_GUARD_MS = 300L
    }
}
