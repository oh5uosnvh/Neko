package io.nekohasekai.sagernet.ui

internal data class NodeCardSelection(val selectedId: Long, val runningId: Long?) {
    fun canEdit(id: Long) = id != runningId

    // DurableDeleteManager also rechecks references (including chains) at preview and commit.
    fun canDelete(id: Long) = canEdit(id) && id != selectedId
}
