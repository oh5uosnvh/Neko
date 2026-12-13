package io.nekohasekai.sagernet.ui

import io.nekohasekai.sagernet.databinding.LayoutAppsItemBinding

internal fun LayoutAppsItemBinding.bindAppSelection(packageName: String, checked: Boolean) {
    // Packages sharing a UID share selection, but each package owns a distinct visual row.
    // Setting checkable in MaterialCardView XML also installs a spurious long-click action.
    root.isCheckable = true
    root.isChecked = checked
    itemcheck.bind(packageName) { itemcheck.isChecked = checked }
}
