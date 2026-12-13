package io.nekohasekai.sagernet.ui

import io.nekohasekai.sagernet.GroupOrder
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.ktx.Logs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.Callable

internal object NodeCardOrder {
    fun canDrag(order: Int) = order == GroupOrder.ORIGIN || isCustom(order)

    fun isCustom(order: Int) = order == GroupOrder.CUSTOM || order == GroupOrder.CUSTOM_MANUAL

    fun afterDrag(order: Int) = if (order == GroupOrder.CUSTOM) GroupOrder.CUSTOM_MANUAL else order

    fun move(ids: MutableList<Long>, from: Int, to: Int): Boolean {
        if (from == to || from !in ids.indices || to !in ids.indices) return false
        ids.add(to, ids.removeAt(from))
        return true
    }

    // A delete or subscription refresh can change membership while the gesture is active.
    fun reconcile(preview: List<Long>, current: List<Long>): List<Long> {
        val remaining = current.toMutableSet()
        return preview.filter { remaining.remove(it) } + current.filter { it in remaining }
    }
}

/** Enqueue on Main before publishing a reload. Writes outlive the group view and stay FIFO. */
internal object NodeCardOrderStore {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    @Volatile private var tail: Job? = null
    val pendingWrite: Job? get() = tail

    fun save(groupId: Long, order: Int, ids: List<Long>, preserveHiddenSlots: Boolean = false, onFailure: () -> Unit) {
        val previous = tail
        tail = scope.launch(Dispatchers.IO) {
            previous?.join()
            val saved = try {
                persist(SagerDatabase.instance, groupId, order, ids, preserveHiddenSlots)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logs.w(e)
                false
            }
            if (!saved) scope.launch { onFailure() }
        }
    }

    suspend fun awaitPending() = tail?.join()

    internal fun persist(db: SagerDatabase, groupId: Long, order: Int, ids: List<Long>, preserveHiddenSlots: Boolean = false): Boolean =
        db.runInTransaction(Callable {
            val groups = db.groupDao()
            if (groups.getOrder(groupId) != order) return@Callable false
            val nodes = db.proxyDao()
            val current = nodes.getUserOrders(groupId)
            val ranks = current.associate { it.id to it.userOrder }
            val currentIds = current.map { it.id }
            val reordered = if (preserveHiddenSlots) GroupNameOrder.replaceVisibleSlots(currentIds, ids.filter { it in ranks })
                else NodeCardOrder.reconcile(ids, currentIds)
            reordered.forEachIndexed { index, id ->
                val rank = index.toLong() + 1
                if (ranks[id] != rank) nodes.updateUserOrder(groupId, id, rank)
            }
            val nextOrder = NodeCardOrder.afterDrag(order)
            if (nextOrder != order) groups.updateOrder(groupId, nextOrder)
            true
        })
}
