package io.nekohasekai.sagernet.ui

import io.nekohasekai.sagernet.database.ProxyEntity

/** One immutable target selection, made before any target status is reset. */
object LatencyTestSelector {
    fun select(
        profiles: Iterable<ProxyEntity>,
        request: LatencyTestRequest,
        activeIds: Set<Long> = emptySet(),
        supports: (ProxyEntity) -> Boolean,
    ): List<ProxyEntity> = LatencyTestStatus.select(profiles, request, activeIds,
        { it.id }, { it.groupId }, { it.status }, supports)
}

/** Testing and result-destructive actions share one busy-state visibility gate. */
object LatencyTestMenuPolicy {
    private val affected = intArrayOf(
        io.nekohasekai.sagernet.R.id.action_connection_tcp_ping,
        io.nekohasekai.sagernet.R.id.action_connection_url_test,
        io.nekohasekai.sagernet.R.id.action_connection_test_clear_results,
        io.nekohasekai.sagernet.R.id.action_connection_test_delete_unavailable,
    )
    fun apply(menu: android.view.Menu, busy: Boolean) {
        affected.forEach { id -> menu.findItem(id)?.isVisible = !busy }
    }
    fun isCleanup(id: Int) = id == io.nekohasekai.sagernet.R.id.action_connection_test_clear_results ||
        id == io.nekohasekai.sagernet.R.id.action_connection_test_delete_unavailable
}

/** Reservation is deliberately type-free at the FlMenu boundary. */
interface LatencyMenuReservation {
    fun reserveTestRequest(itemId: Int): Boolean
    fun cancelReservedTestRequest()
}
