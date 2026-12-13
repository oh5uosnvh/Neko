package io.nekohasekai.sagernet.ui.profile

/** Slot positions are visual/dial order (front to exit), as in ChainBean.proxies. */
internal class ChainDraft private constructor(val slots: List<Long?>) {
    val profileIds: List<Long> get() = slots.filterNotNull()
    val exitIndex: Int get() = slots.lastIndex
    val hasEmptySlot: Boolean get() = null in slots

    // New chains only have endpoints. Existing longer chains retain every saved hop.
    fun add(profileId: Long): ChainDraft {
        val free = slots.indexOfFirst { it == null }
        return if (free >= 0) replace(free, profileId)
        else this
    }

    fun replace(index: Int, profileId: Long): ChainDraft =
        ChainDraft(slots.toMutableList().apply { this[index] = profileId })

    fun remove(index: Int): ChainDraft = ChainDraft(slots.toMutableList().apply {
        if (index == 0 || index == exitIndex) this[index] = null
        else removeAt(index)
    })

    fun swap(from: Int, to: Int): ChainDraft = ChainDraft(slots.toMutableList().apply {
        this[from] = slots[to]
        this[to] = slots[from]
    })

    fun snapshot(): LongArray = slots.map { it ?: 0L }.toLongArray()

    companion object {
        fun fromSaved(profileIds: List<Long>) = ChainDraft(when (profileIds.size) {
            0 -> listOf(null, null)
            1 -> listOf(profileIds[0], null)
            else -> profileIds.toList()
        })

        // Bundle only: persisted ChainBean lists are never padded with a sentinel.
        fun restore(snapshot: LongArray): ChainDraft {
            if (snapshot.size < 2) return fromSaved(snapshot.filter { it > 0 })
            return ChainDraft(buildList {
                snapshot.forEachIndexed { index, id ->
                    if (id != 0L || index == 0 || index == snapshot.lastIndex) add(id.takeUnless { it == 0L })
                }
            })
        }
    }
}
