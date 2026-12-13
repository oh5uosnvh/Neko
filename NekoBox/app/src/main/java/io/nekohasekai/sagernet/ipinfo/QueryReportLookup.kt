package io.nekohasekai.sagernet.ipinfo

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlin.coroutines.coroutineContext

/** Incremental state for one lookup. Only snapshot() after completion/deadline is cacheable. */
internal class QueryReportLookup(private val previous: ReportSection? = null) {
    private var section: ReportSection? = null
    private val reports = mutableMapOf<String, AddressReport?>()
    fun snapshot() = section?.let { it.copy(rows = it.rows.map { row -> row.copy(attribution = reports[row.ip]) }) }
        ?: ReportSection(notes = listOf("本次检测失败（查询失败或超时）"))

    suspend fun run(net: QuerySource, name: String?, manual: Boolean,
        resolved: (ReportSection) -> Unit, attributed: (String, AddressReport?) -> Unit) {
        val literal = name?.let(ReportAddress::literal)
        val reusable = previous?.takeIf { it.rows.isNotEmpty() &&
            (it.detail == name || (literal != null && it.rows.singleOrNull()?.ip == literal)) }
        val found = when {
            reusable != null && reusable.notes.isEmpty() -> reusable
            name == null -> ReportSection(notes = listOf(if (manual) "请输入有效 IP 或域名" else "没有已连接的单一节点地址"))
            literal != null -> addressSection("", listOf(literal))
            else -> RegionalDns.resolve(name, net, reusable?.dnsAnswers.orEmpty())
        }
        coroutineContext.ensureActive()
        reusable?.rows?.forEach { if (it.attribution != null) reports[it.ip] = it.attribution }
        section = found
        resolved(snapshot())
        val limit = Semaphore(4)
        coroutineScope {
            found.rows.filter { it.ip !in reports }.forEach { row -> launch {
                // Bound each IP independently; permit-queued addresses get a full attempt too.
                val result = try { limit.withPermit { withTimeoutOrNull(23_000L) {
                    if (manual) net.report(row.ip) else net.entryReport(row.ip)
                } } }
                    catch (e: CancellationException) { throw e } catch (_: Exception) { null }
                ensureActive()
                reports[row.ip] = result; attributed(row.ip, result)
            } }
        }
    }
}
