package io.nekohasekai.sagernet.ui

import android.view.Menu
import io.nekohasekai.sagernet.GroupOrder
import io.nekohasekai.sagernet.R

internal object ConfigurationOrderMenu {
    fun apply(menu: Menu, order: Int) {
        val custom = NodeCardOrder.isCustom(order)
        menu.findItem(R.id.action_order_custom)?.isChecked = custom
        val sortMenu = menu.findItem(R.id.action_order)?.subMenu ?: return
        if (custom) {
            // Custom sorting is not one of the three standard sort modes.
            sortMenu.setGroupCheckable(R.id.group_order_items, true, false)
            for (i in 0 until sortMenu.size()) {
                val entry = sortMenu.getItem(i)
                if (entry.groupId == R.id.group_order_items) entry.isChecked = false
            }
            sortMenu.setGroupCheckable(R.id.group_order_items, true, true)
        } else {
            val selected = when (order) {
                GroupOrder.BY_NAME -> R.id.action_order_by_name
                GroupOrder.BY_DELAY -> R.id.action_order_by_delay
                else -> R.id.action_order_origin
            }
            sortMenu.findItem(selected)?.isChecked = true
        }
    }
}
