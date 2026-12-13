package io.nekohasekai.sagernet.ipinfo

import kotlinx.coroutines.*

/** Each independently refreshable row/section owns one cancellable deadline. Main-thread confined. */
internal class QueryTasks<K>(private val scope: CoroutineScope, private val changed: () -> Unit,
    private val timeoutMs: Long = 10_000L) {
    private val jobs = mutableMapOf<K, Job>()
    val isBusy get() = jobs.isNotEmpty()
    fun busy(key: K) = key in jobs
    fun cancel(key: K) { jobs.remove(key)?.let { it.cancel(); changed() } }
    fun cancelAll() { jobs.keys.toList().forEach(::cancel) }
    fun run(key: K, failed: () -> Unit, work: suspend () -> Unit) = run(key, timeoutMs, failed, work)
    fun run(key: K, deadlineMs: Long, failed: () -> Unit, work: suspend () -> Unit) {
        jobs.remove(key)?.cancel()
        val next = scope.launch(start = CoroutineStart.LAZY) {
            try {
                if (withTimeoutOrNull(deadlineMs.coerceAtLeast(1L)) { work(); true } != true) failed()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                failed()
            } finally {
                if (jobs[key] === coroutineContext[Job]) { jobs.remove(key); changed() }
            }
        }
        jobs[key] = next
        changed()
        next.start()
    }
}
