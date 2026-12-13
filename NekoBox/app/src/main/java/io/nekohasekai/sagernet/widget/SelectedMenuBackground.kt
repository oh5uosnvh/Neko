package io.nekohasekai.sagernet.widget

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import io.nekohasekai.sagernet.R

/** Adds the theme's primary outline over the row's normal fill, if any. */
internal object SelectedMenuBackground {
    fun outline(context: Context, cornerRadius: Float, fill: Int = Color.TRANSPARENT): GradientDrawable {
        val attrs = context.obtainStyledAttributes(intArrayOf(R.attr.colorPrimary))
        val primary = try { attrs.getColor(0, Color.TRANSPARENT) } finally { attrs.recycle() }
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(fill)
            this.cornerRadius = cornerRadius
            setStroke(context.resources.getDimensionPixelSize(R.dimen.card_stroke_width_selected), primary)
        }
    }
}
