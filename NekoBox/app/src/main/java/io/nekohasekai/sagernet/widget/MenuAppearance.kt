package io.nekohasekai.sagernet.widget

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import androidx.core.content.ContextCompat
import io.nekohasekai.sagernet.R

/** Resolve on each popup creation, never cache colors across a day/night change. */
object MenuAppearance {
    fun surfaceColor(context: Context): Int {
        val a = context.obtainStyledAttributes(intArrayOf(R.attr.colorSurface))
        return try { a.getColor(0, Color.GRAY) } finally { a.recycle() }
    }

    fun popupSurfaceColor(context: Context): Int =
        ContextCompat.getColor(context, R.color.pre26_card_surface)

    fun popupBackground(context: Context): GradientDrawable = background(context, popupSurfaceColor(context))

    fun background(context: Context, fill: Int): GradientDrawable = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = context.resources.getDimension(R.dimen.ui_unified_popup_radius)
        setStroke(context.resources.getDimensionPixelSize(R.dimen.card_stroke_width),
            ContextCompat.getColor(context, R.color.card_stroke))
    }
}
