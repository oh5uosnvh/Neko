package io.nekohasekai.sagernet.ui

/** Workers record measurements immediately. Main publishes the changed IDs in bounded batches. */
internal class CardLatencyResults<T : Any>(
    private val targets: Set<Long>,
    private val post: (Runnable, delayMillis: Long) -> Unit,
    private val remove: (Runnable) -> Unit,
    private val render: (Frame<T>) -> Unit,
) {
    data class Counts(val success: Int, val failed: Int) {
        val finished: Int get() = success + failed
    }
    data class Frame<T>(val changes: Map<Long, T>, val counts: Counts)

    private companion object {
        // Keep text, accessibility and card layout work below display refresh cadence.
        const val PUBLISH_INTERVAL_MS = 50L
    }

    private val lock = Any()
    private val results = HashMap<Long, T>()
    private var changes = HashMap<Long, T>()
    private var success = 0
    private var failed = 0
    private var running = true
    private var scheduled = false
    private val publish = Runnable {
        val frame = synchronized(lock) {
            if (!running) return@Runnable
            scheduled = false
            Frame(changes, Counts(success, failed)).also { changes = HashMap() }
        }
        render(frame)
    }

    fun isPending(id: Long): Boolean = synchronized(lock) { running && id in targets && id !in results }
    fun result(id: Long): T? = synchronized(lock) { results[id] }
    fun counts(): Counts = synchronized(lock) { Counts(success, failed) }

    fun complete(id: Long, result: T, succeeded: Boolean) = synchronized(lock) {
        if (!running || id !in targets || id in results) return@synchronized
        results[id] = result
        changes[id] = result
        if (succeeded) success++ else failed++
        if (!scheduled) {
            scheduled = true
            post(publish, PUBLISH_INTERVAL_MS)
        }
    }

    /** On main: suppress pending callbacks. Completed records remain available to bindings. */
    fun stop(): Boolean = synchronized(lock) {
        if (!running) return@synchronized false
        running = false
        if (scheduled) remove(publish)
        scheduled = false
        changes = HashMap()
        true
    }

    /** Called off main for the one database transaction after workers have joined. */
    fun measurements(): List<T> = synchronized(lock) { results.values.toList() }
}
