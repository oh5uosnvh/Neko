package io.nekohasekai.sagernet.ui

import com.google.android.material.snackbar.Snackbar
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.ktx.runOnMainDispatcher

/** Only the current prompt owns staged IDs. A replacement settles its predecessor first. */
internal class PendingCardDeletion(
    private val makeSnackbar: (Int) -> Snackbar,
    private val refresh: () -> Unit,
    private val commit: suspend (Set<Long>) -> Set<Long>,
    private val rejected: () -> Unit,
    private val duration: Int = Snackbar.LENGTH_LONG,
) {
    private val pending = PendingNodeDeletion<Unit>()
    private var bar: Snackbar? = null
    val hiddenIds get() = pending.hiddenIds
    val count get() = pending.count

    fun stage(id: Long): Boolean {
        if (id in pending.hiddenIds) return false
        detach()
        if (pending.stage(mapOf(id to Unit)).isEmpty()) return false
        refresh()
        val next = makeSnackbar(count).setDuration(duration)
        next.setAction(R.string.undo) {
            if (bar === next) {
                bar = null
                pending.undo()
                refresh()
            }
        }.addCallback(object : Snackbar.Callback() {
            override fun onDismissed(transientBottomBar: Snackbar, event: Int) {
                if (bar !== transientBottomBar) return
                bar = null
                commitPending()
            }
        })
        bar = next
        // Material replaces the previous bar; its late callback no longer owns the queue.
        next.show()
        return true
    }

    fun detach() {
        val previous = bar
        bar = null
        previous?.dismiss()
        commitPending()
    }

    private fun commitPending() {
        val ids = pending.beginCommit().keys
        if (ids.isEmpty()) return
        runOnMainDispatcher {
            val removed = try { commit(ids) } catch (_: Exception) { emptySet() }
            pending.finishCommit(ids)
            refresh()
            if (removed.size != ids.size && bar == null) rejected()
        }
    }
}
