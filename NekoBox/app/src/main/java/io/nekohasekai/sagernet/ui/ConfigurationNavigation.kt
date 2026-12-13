package io.nekohasekai.sagernet.ui

internal object ConfigurationNavigation {
    fun groupDestination(currentIndex: Int, selectedIndex: Int): Int =
        if (selectedIndex < 0 || currentIndex == selectedIndex) 0 else selectedIndex

    fun cardDestination(ids: List<Long>, selectedId: Long, selectedVisible: Boolean, bottom: Boolean): Long? =
        when {
            bottom -> ids.lastOrNull()
            selectedVisible -> ids.firstOrNull()
            else -> selectedId.takeIf(ids::contains) ?: ids.firstOrNull()
        }
}

/** Keeps an explicit selection authoritative until both pager and tab strip are aligned. */
internal class ConfigurationGroupSelection {
    var pendingId: Long? = null
        private set

    fun request(id: Long) {
        pendingId = id
    }

    fun restore(ids: List<Long>, preferredId: Long) {
        pendingId = pendingId?.takeIf(ids::contains) ?: preferredId.takeIf(ids::contains) ?: ids.firstOrNull()
    }

    fun pendingPosition(ids: List<Long>): Int = pendingId?.let(ids::indexOf) ?: -1

    fun acceptsPagerCallback(position: Int, currentPosition: Int): Boolean =
        pendingId == null && position == currentPosition

    fun complete(id: Long): Boolean {
        if (pendingId != id) return false
        pendingId = null
        return true
    }
}
