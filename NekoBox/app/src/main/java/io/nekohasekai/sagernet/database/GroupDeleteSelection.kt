package io.nekohasekai.sagernet.database

/** Compute the browsing destination before the old tab's position disappears. */
internal fun groupAfterRemoval(ids: List<Long>, removedId: Long, selectedId: Long): Long? {
    val position = ids.indexOf(removedId)
    if (selectedId != removedId && selectedId in ids) return selectedId
    if (position < 0) return ids.firstOrNull()
    return ids.getOrNull(position - 1) ?: ids.getOrNull(position + 1)
}
