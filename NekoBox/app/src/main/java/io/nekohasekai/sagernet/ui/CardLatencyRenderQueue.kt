package io.nekohasekai.sagernet.ui

/** Main-thread only. Progress and the worker's result cache do not wait for card rendering. */
internal class CardLatencyRenderQueue<H : Any>(
    private val postFrame: (Runnable) -> Unit,
    private val removeFrame: (Runnable) -> Unit,
    private val render: (H, animate: Boolean) -> Unit,
) {
    private val pending = LinkedHashMap<H, Boolean>()
    private var posted = false
    private var paused = false
    private var draining = false
    private val frame = Runnable(::drainFrame)

    val hasPending: Boolean get() = pending.isNotEmpty()

    fun setPaused(value: Boolean) {
        if (paused == value) return
        paused = value
        if (paused) {
            cancelFrame()
            // Do not replay visual transitions that arrived before or during a scroll.
            for (entry in pending.entries) entry.setValue(false)
        } else schedule()
    }

    fun enqueue(holder: H, animate: Boolean) {
        // A terminal/no-motion update can replace a previously queued animation, not vice versa.
        pending[holder] = animate && !paused && pending[holder] != false
        schedule()
    }

    fun remove(holder: H) {
        pending.remove(holder)
        if (pending.isEmpty()) cancelFrame()
    }

    fun clear() {
        pending.clear()
        cancelFrame()
    }

    private fun cancelFrame() {
        if (posted) removeFrame(frame)
        posted = false
    }

    private fun schedule() {
        if (paused || posted || draining || pending.isEmpty()) return
        posted = true
        postFrame(frame)
    }

    private fun drainFrame() {
        posted = false
        if (paused) return
        draining = true
        try {
            repeat(minOf(MAX_CARDS_PER_FRAME, pending.size)) {
                if (paused) return
                val entries = pending.entries.iterator()
                if (!entries.hasNext()) return
                val (holder, animate) = entries.next()
                entries.remove()
                render(holder, animate)
            }
        } finally {
            draining = false
            schedule()
        }
    }

    companion object {
        // Each label can require remeasuring the status slot and its auto-sizing protocol sibling.
        const val MAX_CARDS_PER_FRAME = 3
    }
}
