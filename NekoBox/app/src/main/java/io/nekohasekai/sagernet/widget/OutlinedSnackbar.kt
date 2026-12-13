package io.nekohasekai.sagernet.widget

import android.content.Context
import android.graphics.drawable.GradientDrawable
import androidx.core.content.ContextCompat
import com.google.android.material.snackbar.Snackbar
import io.nekohasekai.sagernet.R

internal object TransientBarSurface {
    fun background(context: Context) = GradientDrawable().apply {
        cornerRadius = context.resources.getDimension(R.dimen.ui_unified_snackbar_radius)
        setColor(ContextCompat.getColor(context, R.color.vpn_bar_panel))
    }

    fun foreground(context: Context): Int = ContextCompat.getColor(context, R.color.vpn_bar_text)
}

internal fun Snackbar.useCardSurface(): Snackbar = apply {
    behavior = com.google.android.material.snackbar.BaseTransientBottomBar.Behavior().apply {
        setSwipeDirection(com.google.android.material.behavior.SwipeDismissBehavior.SWIPE_DIRECTION_ANY)
    }
    val ink = TransientBarSurface.foreground(view.context)
    setBackgroundTintList(null)
    view.background = TransientBarSurface.background(view.context)
    setTextColor(ink)
    setActionTextColor(ink)
}
