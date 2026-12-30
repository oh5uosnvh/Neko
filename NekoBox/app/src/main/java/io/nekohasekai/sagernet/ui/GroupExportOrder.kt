package io.nekohasekai.sagernet.ui

import android.content.Context
import io.nekohasekai.sagernet.GroupOrder
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.template.BuiltInTemplates

/**
 * Export must follow the order the cards are shown in, not the stored import order.
 * Mirrors the ConfigurationAdapter ordering: custom template sort, latency or name sort,
 * and the persisted user ranks otherwise.
 */
internal object GroupExportOrder {
    fun sort(context: Context, groupId: Long, rows: List<ProxyEntity>): List<ProxyEntity> {
        if (rows.size < 2) return rows
        val localOrder = SagerDatabase.groupDao.getOrder(groupId) ?: GroupOrder.ORIGIN
        val order = templateGroups.order(localOrder)
        return when (order) {
            GroupOrder.BY_NAME -> rows.sortedBy { it.displayName() }
            GroupOrder.BY_DELAY -> rows.sortedBy { if (it.status == 1) it.ping else Int.MAX_VALUE }
            GroupOrder.CUSTOM -> try {
                val key = BuiltInTemplates.ordering(context.applicationContext)
                val byId = rows.associateBy { it.id }
                BuiltInTemplates.orderedIds(
                    rows.map { it.id to key(it.displayName(), it.displayType()) },
                ).mapNotNull(byId::get)
            } catch (_: BuiltInTemplates.TemplateException) {
                rows
            }
            else -> rows
        }
    }
}
