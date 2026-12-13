package io.nekohasekai.sagernet.ui

/** Page and route mode are two independent selections, even across XML groups. */
internal object CompactNavigationSelection {
    fun isChecked(itemId: Int, pageId: Int, routeMode: Int, ruleId: Int, globalId: Int): Boolean =
        when (itemId) {
            ruleId -> routeMode != 1
            globalId -> routeMode == 1
            else -> itemId == pageId
        }
}
