package io.nekohasekai.sagernet.ui

/** Main-thread state: Snackbar actions drain only the staged IDs, never older commits. */
internal class PendingNodeDeletion<T : Any> {
    private val staged = linkedMapOf<Long, T>()
    private val committing = mutableSetOf<Long>()
    val hiddenIds: Set<Long> get() = staged.keys + committing
    val count: Int get() = staged.size

    fun stage(targets: Map<Long, T>): Set<Long> = buildSet {
        for ((id, target) in targets) {
            if (id !in committing && id !in staged) {
                staged[id] = target
                add(id)
            }
        }
    }

    fun undo(): Map<Long, T> = staged.toMap().also { staged.clear() }

    fun beginCommit(): Map<Long, T> = undo().also { committing.addAll(it.keys) }

    fun finishCommit(ids: Set<Long>) { committing.removeAll(ids) }

    fun hasHiddenIds(): Boolean = staged.isNotEmpty() || committing.isNotEmpty()
}
