package io.nekohasekai.sagernet.ipinfo

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Invalidate even across A -> B -> A while the sheet is closed. No profile data is retained. */
internal object QueryRouteChanges {
    private val version = MutableStateFlow(0L)
    val revisions = version.asStateFlow()
    @Synchronized fun changed() { version.value++ }
}

internal data class QueryRoute(val profileId: Long?, val networkId: Long?, val revision: Long = 0)
internal data class ReportRow(val ip: String, val attribution: AddressReport? = null)
internal data class ReportSection(val detail: String = "", val notes: List<String> = emptyList(),
    val rows: List<ReportRow> = emptyList(),
    val dnsAnswers: Map<Pair<String, Int>, List<String>> = emptyMap()) {
    /** Only complete, non-empty attribution results are reusable; failures remain retryable. */
    fun isCompleteAttribution() = rows.isNotEmpty() && rows.all { it.attribution?.hasAttribution == true }
}

/** Main-thread confined. Exactly one current route. Late writers can only write to their old,
 * detached Results. Only terminal data belongs here, never a source, URL, credential or View. */
internal class QueryResultCache(private val nowMs: () -> Long = { System.nanoTime() / 1_000_000L }) {
    private var created = 0L
    class Results {
        var exit: ReportSection? = null
        var entry: ReportSection? = null
    }
    private var current: QueryRoute? = null
    private var results = Results()
    fun forRoute(route: QueryRoute?): Results {
        val now = nowMs()
        if (route == null || route != current || now - created >= 60_000L) {
            current = route; created = now; results = Results()
        }
        return results
    }
}
