package io.nekohasekai.sagernet.widget

import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ListView
import android.widget.PopupWindow
import android.widget.TextView
import io.nekohasekai.sagernet.R

/** Anchored preference menu. The host page stays clear throughout the popup motion.
 * Own the *visible* exit, then remove the window before delivering a choice.
 * PopupWindow.OnDismissListener alone is too early when platform exit transitions are enabled.
 */
internal class ChoiceMenuPopup(
    private val anchor: View,
    private val title: TextView?,
    private val adapter: ThemedChoiceAdapter,
    private val selected: Int,
    private var onClosed: ((Int?) -> Unit)?,
) : PopupWindow(anchor.context), View.OnAttachStateChangeListener {
    private val surface = FrameLayout(anchor.context).apply {
        background = MenuAppearance.popupBackground(context)
        setPadding(0, ThemedChoiceStyle.dp(context, 6), 0, ThemedChoiceStyle.dp(context, 6))
        clipToOutline = true
        layoutDirection = anchor.layoutDirection
    }
    val listView = ListView(anchor.context).apply {
        adapter = this@ChoiceMenuPopup.adapter
        layoutDirection = anchor.layoutDirection
        ThemedChoiceStyle.clipMenu(this)
    }
    private var pending: Int? = null
    private var exiting = false
    private var finished = false

    init {
        surface.addView(listView, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        contentView = surface
        isFocusable = true
        isOutsideTouchable = true
        inputMethodMode = INPUT_METHOD_NOT_NEEDED
        setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        elevation = ThemedChoiceStyle.dp(anchor.context, 8).toFloat()
        // No second WindowManager/Transition exit after our animator. dismiss() is now synchronous.
        animationStyle = 0
        if (android.os.Build.VERSION.SDK_INT >= 23) {
            enterTransition = null
            exitTransition = null
        }
        setOnDismissListener {
            if (!finished) {
                finished = true
                PopupEntrance.cancel(surface)
                anchor.removeOnAttachStateChangeListener(this)
                listView.onItemClickListener = null
                listView.adapter = null
                val callback = onClosed
                onClosed = null
                val choice = pending
                pending = null
                callback?.invoke(choice)
            }
        }
        listView.setOnItemClickListener { _, _, position, _ ->
            performItemClick(position)
        }
    }

    private fun measureMenu(visible: Rect, anchorTop: Int): Int {
        val windowWidth = visible.width()
        val windowMaximum = (windowWidth - ThemedChoiceStyle.dp(anchor.context, 16))
            .takeIf { it > 0 } ?: windowWidth
        val maximum = minOf(ThemedChoiceStyle.maximumPopupWidth(anchor.context), windowMaximum)
        val horizontalPadding = surface.paddingLeft + surface.paddingRight +
            listView.paddingLeft + listView.paddingRight
        val contentMaximum = (maximum - horizontalPadding).coerceAtLeast(1)
        val rows = (0 until adapter.count).map {
            adapter.getView(it, null, listView).apply { layoutDirection = anchor.layoutDirection }
        }
        val contentWidth = rows.maxOfOrNull {
            it.measure(View.MeasureSpec.makeMeasureSpec(contentMaximum, View.MeasureSpec.AT_MOST),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            it.measuredWidth
        } ?: 0
        width = (contentWidth.coerceAtLeast(ThemedChoiceStyle.dp(anchor.context, 144)) +
            horizontalPadding).coerceAtMost(maximum)
        val contentHeight = rows.sumOf {
            it.measure(View.MeasureSpec.makeMeasureSpec((width - horizontalPadding).coerceAtLeast(1),
                View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            it.measuredHeight
        }
        val preferredHeight = contentHeight + surface.paddingTop + surface.paddingBottom +
            listView.paddingTop + listView.paddingBottom
        height = choiceMenuHeight(preferredHeight, visible.top, visible.bottom,
            anchorTop, anchorTop + anchor.height)
        listView.setSelection(selected)
        // Read the actual row insets so changes to the menu item layout keep alignment.
        val firstRow = rows.firstOrNull()
        val label = firstRow?.findViewById<TextView>(R.id.choice_menu_label)
        return surface.paddingStart + listView.paddingStart +
            (firstRow?.paddingStart ?: 0) + (label?.compoundPaddingStart ?: 0)
    }

    private fun horizontalOffset(visible: Rect, anchorLeft: Int, textInset: Int): Int {
        val rtl = anchor.layoutDirection == View.LAYOUT_DIRECTION_RTL
        val titleView = title?.takeIf { it.visibility == View.VISIBLE && it.width > 0 }
        val textStart = if (titleView != null) {
            val location = IntArray(2).also(titleView::getLocationOnScreen)
            if (rtl) location[0] + titleView.width - titleView.compoundPaddingStart
            else location[0] + titleView.compoundPaddingStart
        } else if (rtl) {
            anchorLeft + anchor.width - anchor.paddingStart
        } else {
            anchorLeft + anchor.paddingStart
        }
        return choiceMenuLeft(visible.left, visible.right, width, textStart, textInset, rtl) - anchorLeft
    }

    /** Test/driver hook with the exact user-click semantics: stage the choice, own the exit. */
    fun performItemClick(position: Int): Boolean {
        if (exiting || finished) return false
        if (position !in 0 until (listView.adapter?.count ?: 0)) return false
        pending = position
        beginDismiss()
        return true
    }


    fun show() {
        if (!anchor.isAttachedToWindow || anchor.windowToken == null) {
            cancelImmediately()
            return
        }
        val visible = Rect().also(anchor::getWindowVisibleDisplayFrame)
        if (visible.isEmpty) {
            cancelImmediately()
            return
        }
        val location = IntArray(2).also(anchor::getLocationOnScreen)
        val textInset = measureMenu(visible, location[1])
        anchor.addOnAttachStateChangeListener(this)
        try {
            // Keep the row as the vertical anchor. Android places the capped list below
            // it when it fits or flips it above, and keeps tracking the anchor on scroll.
            showAsDropDown(anchor, horizontalOffset(visible, location[0], textInset), 0, Gravity.LEFT)
            PopupEntrance.animate(surface, isAboveAnchor, anchor)
        } catch (_: WindowManager.BadTokenException) {
            cancelImmediately()
        }
    }

    override fun dismiss() {
        pending = null // Back/outside during exit cancels a staged choice.
        beginDismiss()
    }

    private fun beginDismiss() {
        if (finished || exiting) return
        if (!isShowing) {
            cancelImmediately()
            return
        }
        exiting = true
        listView.isEnabled = false
        // PopupEntrance owns both the spring and the close session.  Starting a second
        // animator here races the entrance and can commit a stale selection on cancel.
        PopupEntrance.exit(surface, isAboveAnchor, anchor) { removeWindow() }
    }

    /** Rebind/detach is cancellation, including a selection still in its exit animation. */
    fun cancelImmediately() {
        pending = null
        PopupEntrance.cancel(surface)
        if (isShowing) removeWindow() else if (!finished) {
            finished = true
            anchor.removeOnAttachStateChangeListener(this)
            listView.onItemClickListener = null
            listView.adapter = null
            val callback = onClosed
            onClosed = null
            callback?.invoke(null)
        }
    }

    private fun removeWindow() = super.dismiss()

    override fun onViewAttachedToWindow(view: View) = Unit
    override fun onViewDetachedFromWindow(view: View) = cancelImmediately()
}
