package io.nekohasekai.sagernet.group

/** Maps each edited node to an owned row when there is a stable match. */
internal object ImportedConfigProfiles {
    data class Identity(val name: String, val endpoint: Pair<String?, Int?>, val kind: Class<*>)

    fun matches(previous: List<Identity>, edited: List<Identity>): List<Int?> {
        val result = MutableList<Int?>(edited.size) { null }
        val used = BooleanArray(previous.size)
        fun <K> matchBy(key: (Identity) -> K) {
            val available = previous.indices.filterNot { used[it] }.groupBy { key(previous[it]) }
            val pending = edited.indices.filter { result[it] == null }.groupBy { key(edited[it]) }
            for ((value, indices) in pending) {
                val candidates = available[value] ?: continue
                if (candidates.size != 1 || indices.size != 1) continue
                val index = candidates.single()
                result[indices.single()] = index
                used[index] = true
            }
        }
        matchBy { it }
        matchBy { it.name to it.kind }
        matchBy { it.endpoint to it.kind }
        // Equal unmatched runs can be edits to names and addresses together. Keep their row IDs.
        val remaining = previous.indices.filterNot { used[it] }
        val pending = edited.indices.filter { result[it] == null }
        if (remaining.size == pending.size) {
            for ((old, new) in remaining.zip(pending)) {
                if (previous[old].kind == edited[new].kind) result[new] = old
            }
        }
        return result
    }
}
