package io.nekohasekai.sagernet.utils

/** File naming and retention for the private crash archive. */
internal object CrashReportSelection {
    private val reportName = Regex("crash-([0-9]+)-([0-9]+)-(java|java-system|native|anr|low-memory|signal)\\.log")

    data class Id(val name: String, val timestamp: Long, val pid: Int, val kind: String)

    fun parse(name: String): Id? {
        val (_, timestamp, pid, kind) = reportName.matchEntire(name)?.groupValues ?: return null
        return Id(name, timestamp.toLongOrNull() ?: return null, pid.toIntOrNull() ?: return null, kind)
    }

    // A busy VPN process must not evict the report waiting for the user in the UI process.
    fun <T> excess(ordered: List<T>, limit: Int, newestUi: T?): List<T> =
        ordered.filterNot { it == newestUi }.drop(if (newestUi == null) limit else limit - 1)

    fun isRedundantJavaExit(exitKind: String, status: Int, process: String, pid: Int, exitTime: Long,
                            javaReports: List<Pair<Id, String>>): Boolean =
        (exitKind == "java-system" || (exitKind == "signal" && status == 9)) &&
            javaReports.any { (id, owner) ->
                owner == process && id.kind == "java" && id.pid == pid && exitTime - id.timestamp in -2_000L..60_000L
            }

    fun latencyMethod(summary: String?): String? = when (summary) {
        "neko.latency.v1.tcp" -> "TCP"
        "neko.latency.v1.url" -> "URL"
        else -> null
    }

    fun isRecent(id: Id, now: Long): Boolean = id.timestamp in (now - 15 * 60_000L)..now
}
