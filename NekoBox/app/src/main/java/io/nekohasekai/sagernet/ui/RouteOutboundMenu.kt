package io.nekohasekai.sagernet.ui

import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.View
import android.widget.PopupWindow
import androidx.appcompat.widget.PopupMenu
import androidx.core.content.ContextCompat
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.widget.FlMenu

/** Route-only color policy; animation/theme/geometry remain owned by shared FlMenu. */
internal object RouteOutboundMenu {
    fun color(outbound: Long): Int = when (outbound) {
        -1L -> R.color.color_route_direct
        -2L -> R.color.color_route_block
        0L -> R.color.color_route_proxy
        else -> R.color.color_route_config
    }

    fun show(anchor: View, outbound: Long, onChoice: (Int) -> Unit): PopupWindow {
        val menu = PopupMenu(anchor.context, anchor).menu
        val current = when (outbound) { 0L -> 0; -1L -> 1; -2L -> 2; else -> 3 }
        val values = listOf(0L, -1L, -2L, 1L)
        anchor.resources.getStringArray(R.array.outbound_entry).forEachIndexed { index, label ->
            val title = SpannableString(label).apply {
                setSpan(ForegroundColorSpan(ContextCompat.getColor(anchor.context, color(values[index]))),
                    0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            menu.add(0, index + 1, index, title).apply {
                isCheckable = true
                isChecked = current == index
            }
        }
        return FlMenu.show(anchor, menu) { item -> onChoice(item.itemId - 1); true }
    }
}
