package io.nekohasekai.sagernet.ui

/** A membership-only change keeps all surviving IDs in the same relative order. */
internal data class NodeMembershipChanges(val removals: List<IntRange>, val insertions: List<IntRange>) {
    companion object {
        fun between(before: List<Long>, after: List<Long>): NodeMembershipChanges? {
            if (before == after) return NodeMembershipChanges(emptyList(), emptyList())
            val oldIds = before.toHashSet()
            val newIds = after.toHashSet()
            val removals = absentRanges(before, newIds) ?: return null
            val insertions = absentRanges(after, oldIds) ?: return null
            val oldSurvivors = before.asSequence().filter { it in newIds }.iterator()
            for (id in after) {
                if (id in oldIds && (!oldSurvivors.hasNext() || oldSurvivors.next() != id)) return null
            }
            if (oldSurvivors.hasNext()) return null
            return NodeMembershipChanges(removals, insertions)
        }

        private fun absentRanges(ids: List<Long>, retained: Set<Long>): List<IntRange>? {
            val ranges = ArrayList<IntRange>()
            var start = -1
            for (index in ids.indices) {
                if (ids[index] !in retained) {
                    if (start < 0) start = index
                } else if (start >= 0) {
                    ranges.add(start until index)
                    // A long, fragmented bulk change should remain a single invalidation.
                    if (ranges.size >= 64) return null
                    start = -1
                }
            }
            if (start >= 0) ranges.add(start until ids.size)
            return ranges
        }
    }
}
