package io.nekohasekai.sagernet.ui

/** The two real executors already owned by ConfigurationFragment. */
enum class LatencyTestMethod { URL, TCP }
enum class LatencyTestScope { ALL, FAILED, UNTESTED }

data class LatencyTestRequest(
    val groupId: Long,
    val method: LatencyTestMethod,
    val scope: LatencyTestScope,
)

/** Explicit status classification: future status values must not become UNTESTED. */
object LatencyTestStatus {
    /** Shared by production DAO adapter and JVM tests, not a parallel test-only model. */
    fun <T> select(
        source: Iterable<T>, request: LatencyTestRequest, activeIds: Set<Long>,
        id: (T) -> Long, group: (T) -> Long, status: (T) -> Int,
        supports: (T) -> Boolean,
    ): List<T> = source.asSequence()
        .filter { group(it) == request.groupId }
        .filter { matches(status(it), request.scope) }
        .filter { id(it) !in activeIds }
        .filter(supports)
        .distinctBy(id).toList()
    fun isFailed(status: Int) = status == 2 || status == 3
    fun isUntested(status: Int) = status == 0
    fun matches(status: Int, scope: LatencyTestScope) = when (scope) {
        LatencyTestScope.ALL -> true
        LatencyTestScope.FAILED -> isFailed(status)
        LatencyTestScope.UNTESTED -> isUntested(status)
    }
}

