package io.nekohasekai.sagernet.widget

import android.view.View
import android.view.ViewTreeObserver
import androidx.core.view.OnApplyWindowInsetsListener
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.core.view.ViewCompat

import io.nekohasekai.sagernet.R

object ListListener : OnApplyWindowInsetsListener {
    override fun onApplyWindowInsets(view: View, insets: WindowInsetsCompat) = insets.apply {
        view.updatePadding(bottom = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom)
    }
}

/** Keeps the management list clear of the optional overlay control bar. */
fun View.applyManagementListInsets(controlBar: View?) {
    val list = findViewById<View>(io.nekohasekai.sagernet.R.id.route_list)
        ?: findViewById(io.nekohasekai.sagernet.R.id.group_list)
        ?: return
    val normalBottom = resources.getDimensionPixelSize(R.dimen.route_group_list_bottom_padding)
    var navigationBottom = 0

    fun update() {
        val barBottom = controlBar?.takeIf { it.isShown }?.height ?: 0
        val bottom = normalBottom + maxOf(navigationBottom, barBottom)
        if (list.paddingBottom == bottom) return
        list.setPaddingRelative(
            list.paddingStart,
            list.paddingTop,
            list.paddingEnd,
            bottom,
        )
    }

    ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets ->
        navigationBottom = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
        update()
        insets
    }
    val listener = ViewTreeObserver.OnGlobalLayoutListener { update() }
    addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) {
            view.viewTreeObserver.addOnGlobalLayoutListener(listener)
            view.requestApplyInsets()
        }

        override fun onViewDetachedFromWindow(view: View) {
            view.viewTreeObserver.removeOnGlobalLayoutListener(listener)
        }
    })
    if (isAttachedToWindow) viewTreeObserver.addOnGlobalLayoutListener(listener)
    requestApplyInsets()
}
