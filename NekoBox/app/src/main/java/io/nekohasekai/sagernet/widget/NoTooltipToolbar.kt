package io.nekohasekai.sagernet.widget

import android.annotation.SuppressLint
import android.content.Context
import android.util.AttributeSet
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.ImageButton
import androidx.appcompat.view.menu.MenuBuilder
import androidx.appcompat.widget.ActionMenuView
import androidx.appcompat.widget.TooltipCompat
import com.google.android.material.appbar.MaterialToolbar

/** Keep spoken button labels, but suppress the visual hints installed by Toolbar/AppCompat. */
class NoTooltipToolbar @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = androidx.appcompat.R.attr.toolbarStyle,
) : MaterialToolbar(context, attrs, defStyleAttr) {
    private var animatedOverflow = false
    internal var overflowPopup: FlMenuPopup? = null
        private set

    fun useAnimatedOverflow() {
        animatedOverflow = true
        requestLayout()
    }

    @SuppressLint("RestrictedApi")
    private fun showListOverflow(anchor: View) {
        if (overflowPopup?.isShowing == true || !anchor.isAttachedToWindow) return
        val toolbarMenu = menu as MenuBuilder
        val items = toolbarMenu.nonActionItems.toList()
        if (items.isEmpty()) return
        // Render only overflow rows. Dispatch still uses the original toolbar MenuItems and listener.
        val overflow = object : Menu by toolbarMenu {
            override fun size() = items.size
            override fun getItem(index: Int): MenuItem = items[index]
        }
        overflowPopup = FlMenuPopup(anchor, overflow, { false }, null, null,
            onDismissed = { overflowPopup = null }).also { it.show() }
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        for (index in 0 until childCount) {
            when (val child = getChildAt(index)) {
                // The toolbar's own navigation and collapse controls.
                is ImageButton -> clearVisualTooltip(child)
                is ActionMenuView -> for (itemIndex in 0 until child.childCount) {
                    val button = child.getChildAt(itemIndex)
                    if (animatedOverflow && (button.layoutParams as? ActionMenuView.LayoutParams)?.isOverflowButton == true) {
                        // AppCompat also installs a drag-to-open listener for its own popup.
                        button.setOnTouchListener(null)
                        button.setOnClickListener(::showListOverflow)
                    }
                    if (button.isClickable && (button is android.widget.ImageView || button is android.widget.TextView)) {
                        clearVisualTooltip(button)
                    }
                }
            }
        }
    }

    private fun clearVisualTooltip(view: View) {
        // Pre-26 TooltipCompat owns a long-click listener; limit this to standard framework
        // toolbar buttons, never custom action views or tabs with real long-press actions.
        TooltipCompat.setTooltipText(view, null)
    }
}
