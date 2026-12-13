package io.nekohasekai.sagernet.ui

import androidx.preference.PreferenceDataStore
import io.nekohasekai.sagernet.GroupOrder
import io.nekohasekai.sagernet.database.DataStore

internal enum class TemplateScope(val key: String) {
    ORDER("templateOrderGlobalScope"), FILTER("templateFilterGlobalScope")
}

internal val templateGroups by lazy { TemplateGroupScope(DataStore.configurationStore) }

/** Presentation preferences only. No subscription/group records are materialized for an override. */
internal class TemplateGroupScope(private val store: PreferenceDataStore) {
    private companion object {
        const val GLOBAL_CUSTOM = "templateOrderGlobalCustom"
        const val GLOBAL_FILTER = "templateFilterGlobalEnabled"
        const val FILTER_EXCEPTIONS = "templateFilterLocalExceptions"
        const val LEGACY_FILTER = "customNodeFilterEnabled"
    }

    fun global(scope: TemplateScope) = store.getBoolean(scope.key, false)
    @Synchronized fun setScope(scope: TemplateScope, enabled: Boolean) {
        if (global(scope) != enabled) store.putBoolean(scope.key, enabled)
    }

    // null means local. Global off masks local custom/manual, but keeps ordinary local sorts.
    fun orderOverride(): Boolean? = if (global(TemplateScope.ORDER)) store.getBoolean(GLOBAL_CUSTOM, false) else null

    fun order(local: Int, override: Boolean? = orderOverride()): Int = when {
        override == true -> GroupOrder.CUSTOM
        override == false && NodeCardOrder.isCustom(local) -> GroupOrder.ORIGIN
        else -> local
    }

    // Capture scope and apply the click together: an editor save may arrive on IO.
    @Synchronized fun toggleGlobalCustom(): Boolean {
        val selected = orderOverride() ?: return false
        store.putBoolean(GLOBAL_CUSTOM, !selected)
        return true
    }

    @Synchronized fun deselectGlobalCustom() {
        if (orderOverride() == true) store.putBoolean(GLOBAL_CUSTOM, false)
    }

    data class Filters(val defaultEnabled: Boolean, val exceptions: Set<String> = emptySet()) {
        fun enabled(groupId: Long) = defaultEnabled xor (groupId.toString() in exceptions)
        fun anyEnabled() = defaultEnabled || exceptions.isNotEmpty()
    }

    // The old application-wide filter is the inherited local default for upgrades.
    @Synchronized fun filters(): Filters = if (global(TemplateScope.FILTER)) {
        Filters(store.getBoolean(GLOBAL_FILTER, store.getBoolean(LEGACY_FILTER, false)))
    } else Filters(store.getBoolean(LEGACY_FILTER, false), store.getStringSet(FILTER_EXCEPTIONS, emptySet()).orEmpty())

    @Synchronized fun toggleFilter(groupId: Long, keywords: () -> List<String>): Boolean? {
        val selected = NodeFilterPolicy.toggledState(filters().enabled(groupId), keywords) ?: return null
        setFilter(groupId, selected)
        return selected
    }

    @Synchronized fun setFilter(groupId: Long, selected: Boolean) {
        if (global(TemplateScope.FILTER)) store.putBoolean(GLOBAL_FILTER, selected) else {
            val exceptions = store.getStringSet(FILTER_EXCEPTIONS, emptySet()).orEmpty()
            val id = groupId.toString()
            store.putStringSet(FILTER_EXCEPTIONS,
                if (selected != store.getBoolean(LEGACY_FILTER, false)) exceptions + id else exceptions - id)
        }
    }

    @Synchronized fun clearFilters() {
        store.putBoolean(LEGACY_FILTER, false)
        store.putStringSet(FILTER_EXCEPTIONS, emptySet())
        store.putBoolean(GLOBAL_FILTER, false)
    }

    fun affects(key: String) = key == TemplateScope.ORDER.key || key == TemplateScope.FILTER.key ||
        key == GLOBAL_CUSTOM || key == GLOBAL_FILTER || key == FILTER_EXCEPTIONS || key == LEGACY_FILTER
}
