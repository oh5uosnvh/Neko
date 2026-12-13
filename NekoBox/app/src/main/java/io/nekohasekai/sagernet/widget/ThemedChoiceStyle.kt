package io.nekohasekai.sagernet.widget

import android.content.Context
import android.graphics.Color
import android.graphics.Outline
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.ListView
import android.widget.TextView
import io.nekohasekai.sagernet.R

/** Theme-derived styling shared by preference choices and the group picker. */
object ThemedChoiceStyle {
    private fun color(context: Context, attr: Int): Int {
        val values = context.obtainStyledAttributes(intArrayOf(attr))
        return try { values.getColor(0, Color.GRAY) } finally { values.recycle() }
    }

    fun itemCard(context: Context, selected: Boolean): GradientDrawable {
        val radius = context.resources.getDimension(R.dimen.choice_corner_radius)
        if (selected) return SelectedMenuBackground.outline(context, radius)

        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radius
            setColor(Color.TRANSPARENT)
        }
    }

    /** Choice labels share the panel's fill and draw only the selection outline. */
    fun bind(row: View, label: TextView, selected: Boolean) {
        row.isSelected = selected
        label.isSelected = selected
        label.background = itemCard(label.context, selected)
        label.setTextColor(color(label.context, android.R.attr.textColorPrimary))
        label.maxWidth = (maximumPopupWidth(label.context) - dp(label.context, 20)).coerceAtLeast(1)
    }

    fun maximumPopupWidth(context: Context): Int =
        (context.resources.displayMetrics.widthPixels - dp(context, 16)).coerceAtLeast(1)

    internal fun dp(context: Context, value: Int) =
        (value * context.resources.displayMetrics.density).toInt()

    private object MenuOutline : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) {
            outline.setRoundRect(0, 0, view.width, view.height,
                view.resources.getDimension(R.dimen.ui_unified_popup_radius))
        }
    }

    fun clipMenu(list: ListView) {
        if (list.outlineProvider === MenuOutline && list.clipToOutline) return
        list.setSelector(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
        list.divider = null
        list.dividerHeight = 0
        list.clipToPadding = true
        list.clipToOutline = true
        list.outlineProvider = MenuOutline
    }
}
