package io.nekohasekai.sagernet.database

import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.bg.BaseService
import io.nekohasekai.sagernet.bg.SubscriptionUpdater
import io.nekohasekai.sagernet.group.DuplicateGroupScanner
import io.nekohasekai.sagernet.group.GroupUpdater
import io.nekohasekai.sagernet.group.SubscriptionConfigStore
import io.nekohasekai.sagernet.ipinfo.AddressRedactor
import io.nekohasekai.sagernet.ktx.Logs
import java.util.concurrent.Callable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import moe.matsuri.nb4a.Protocols

class ProfileCleanupPreview internal constructor(
    val groupId: Long,
    val names: List<String>,
    internal val ids: List<Long>,
    internal val duplicate: Boolean,
) {
    val count: Int get() = ids.size
}

/** IDs keep their original group and, for a cleanup, must still meet its predicate at commit. */
internal data class NodeDeletionTarget(val groupId: Long, val duplicateCleanup: Boolean? = null)

/** Entry points used by the profile, group and route screens. */
object DurableDeleteManager {
    private fun <T> transaction(work: (SagerDatabase, DeleteUndoStore) -> T): T {
        val db = SagerDatabase.instance
        return db.runInTransaction(Callable { work(db, DeleteUndoStore(db.openHelper.writableDatabase, System.currentTimeMillis())) })
    }

    private fun prune(store: DeleteUndoStore) {
        // A deleted group's private file remains at its original path during undo. No live
        // group can use the ID, and the DB snapshot is not removed until file cleanup runs.
        store.expiredGroups().forEach { id ->
            if (store.ids("SELECT id FROM proxy_groups WHERE id = ?", id).isEmpty()) SubscriptionConfigStore.delete(id)
        }
        store.prune()
    }


    private fun activeIds(): Set<Long> {
        val state = DataStore.serviceState
        return if (state.started || state == BaseService.State.Stopping) setOf(DataStore.selectedProxy, DataStore.currentProfile)
        else setOf(DataStore.selectedProxy)
    }

    /** Call within the transaction that will delete these rows. */
    internal fun canDeleteProfiles(db: SagerDatabase, ids: List<Long>): Boolean {
        val store = DeleteUndoStore(db.openHelper.writableDatabase, System.currentTimeMillis())
        return eligible(db, store, ids, activeIds()).size == ids.size
    }

    internal fun eligible(
        db: SagerDatabase, store: DeleteUndoStore, candidates: Collection<Long>, active: Set<Long>,
        removingGroups: Set<Long> = emptySet(),
    ): Set<Long> {
        if (candidates.isEmpty()) return emptySet()
        val eligible = candidates.toMutableSet()
        eligible.removeAll(active)
        eligible.removeAll(store.ids("SELECT DISTINCT outbound FROM rules WHERE outbound > 0").toSet())
        eligible.removeAll(store.groupProxyReferences(excluding = removingGroups))

        // A chain deleted with its targets is safe. Any surviving chain keeps its full
        // dependency closure, including a chain retained because another row references it.
        val chains = store.ids("SELECT id FROM proxy_entities WHERE chainBean IS NOT NULL")
            .chunked(DeleteUndoStore.CHUNK).flatMap { db.proxyDao().getEntities(it) }
            .associate { it.id to it.chainBean?.proxies.orEmpty() }
        val retained = ArrayDeque(chains.keys.filter { it !in eligible })
        while (retained.isNotEmpty()) {
            for (id in chains[retained.removeFirst()].orEmpty()) {
                if (eligible.remove(id) && id in chains) retained.addLast(id)
            }
        }
        return eligible
    }

    private inline fun <T> lockGroup(groupId: Long, work: () -> T?): T? {
        if (!GroupUpdater.updating.add(groupId)) return null
        return try { work() } finally { GroupUpdater.updating.remove(groupId) }
    }

    /** Reserve all IDs or none; the same monitor protects GroupUpdater's synchronized set. */
    internal fun <T> lockGroups(groupIds: Set<Long>, work: () -> T?): T? {
        if (groupIds.isEmpty()) return null
        val locks = GroupUpdater.updating
        synchronized(locks) {
            if (groupIds.any { it in locks }) return null
            locks.addAll(groupIds)
        }
        return try { work() } finally { locks.removeAll(groupIds) }
    }

    internal suspend fun removeNodes(groupId: Long, ids: Collection<Long>?): DeleteUndoBatch? =
        withContext(Dispatchers.IO + NonCancellable) {
            val batch = lockGroup(groupId) {
                transaction { db, store ->
                    prune(store)
                    removeNodesInTransaction(db, store, groupId, ids, null)
                }
            }
            batch?.also { GroupManager.postMembershipChange(groupId) }
        }

    internal suspend fun previewNodeDeletion(
        ids: Collection<Long>, groupId: Long?, duplicateCleanup: Boolean?,
    ): Map<Long, NodeDeletionTarget> = withContext(Dispatchers.IO) {
        transaction { db, store ->
            val targets = if (groupId != null) {
                ids.associateWith { NodeDeletionTarget(groupId, duplicateCleanup) }
            } else {
                store.nodeGroups(ids).mapValues { (_, group) -> NodeDeletionTarget(group, duplicateCleanup) }
            }
            validatedNodeDeletion(db, store, targets)
        }
    }

    internal fun validatedNodeDeletion(
        db: SagerDatabase, store: DeleteUndoStore, targets: Map<Long, NodeDeletionTarget>,
        active: Set<Long> = activeIds(),
    ): Map<Long, NodeDeletionTarget> {
        val existing = store.nodeGroups(targets.keys)
        val result = mutableMapOf<Long, NodeDeletionTarget>()
        for ((groupId, entries) in targets.entries.groupBy { it.value.groupId }) {
            if (store.ids("SELECT id FROM proxy_groups WHERE id = ?", groupId).isEmpty()) continue
            val cleanupIds = mutableMapOf<Boolean, Set<Long>>()
            val candidates = entries.filter { (id, target) ->
                existing[id] == groupId && (target.duplicateCleanup?.let { duplicate ->
                    id in cleanupIds.getOrPut(duplicate) { cleanupCandidates(db, store, groupId, duplicate, active).ids.toSet() }
                } ?: true)
            }
            // Keep the existing per-group reference policy; each archived group batch remains restorable.
            val removable = eligible(db, store, candidates.map { it.key }, active)
            candidates.forEach { if (it.key in removable) result[it.key] = it.value }
        }
        return result
    }

    /** Called only when the node Snackbar is dismissed without Undo, or its view is torn down. */
    internal suspend fun commitNodeDeletion(targets: Map<Long, NodeDeletionTarget>): Set<Long> =
        withContext(Dispatchers.IO + NonCancellable) {
            val groups = targets.values.mapTo(sortedSetOf()) { it.groupId }
            val locked = mutableSetOf<Long>()
            val removed = try {
                for (group in groups) if (GroupUpdater.updating.add(group)) locked.add(group)
                transaction { db, store ->
                    prune(store)
                    applyNodeDeletion(db, store, targets.filterValues { it.groupId in locked })
                }
            } finally {
                for (group in locked) GroupUpdater.updating.remove(group)
            }
            removed.values.map { it.groupId }.distinct().forEach { GroupManager.postMembershipChange(it) }
            removed.keys
        }

    internal fun applyNodeDeletion(
        db: SagerDatabase, store: DeleteUndoStore, targets: Map<Long, NodeDeletionTarget>,
        active: Set<Long> = activeIds(),
    ): Map<Long, NodeDeletionTarget> {
        val valid = validatedNodeDeletion(db, store, targets, active)
        for ((group, entries) in valid.entries.groupBy { it.value.groupId }) {
            store.removeNodes(DeleteKind.NODES, group, entries.map { it.key })
        }
        return valid
    }

    private fun removeNodesInTransaction(
        db: SagerDatabase, store: DeleteUndoStore, groupId: Long, ids: Collection<Long>?, cleanup: ProfileCleanupPreview?,
    ): DeleteUndoBatch? {
        if (store.ids("SELECT id FROM proxy_groups WHERE id = ?", groupId).isEmpty()) return null
        val active = activeIds()
        val candidates = when {
            cleanup != null -> cleanupCandidates(db, store, groupId, cleanup.duplicate, active).ids
                .toHashSet().let { latest -> cleanup.ids.filter { it in latest } }
            else -> {
                val existing = store.ids("SELECT id FROM proxy_entities WHERE groupId = ?", groupId)
                if (ids == null) existing else ids.toHashSet().let { requested -> existing.filter { it in requested } }
            }
        }
        val kind = if (ids == null && cleanup == null) DeleteKind.CLEAR_GROUP else DeleteKind.NODES
        // Intersecting the preview can leave another candidate alive. Recheck its references.
        val removable = eligible(db, store, candidates, active)
        return store.removeNodes(kind, groupId, removable)
    }

    private fun runningProfiles(): Set<Long> {
        val state = DataStore.serviceState
        // Stopping is published before the core has finished tearing down the profile.
        return if (state.started || state == BaseService.State.Stopping) setOf(DataStore.currentProfile) else emptySet()
    }

    internal suspend fun previewGroupDeletion(id: Long): Boolean = withContext(Dispatchers.IO) {
        transaction { db, store -> removableStagedGroups(db, store, setOf(id), runningProfiles()).isNotEmpty() }
    }

    internal fun removableStagedGroups(
        db: SagerDatabase, store: DeleteUndoStore, requested: Set<Long>, active: Set<Long>,
    ): Set<Long> {
        val protected = store.nodeGroups(active).values.toSet()
        return requested.filterTo(linkedSetOf()) { it !in protected && db.groupDao().containsId(it) }
    }

    // Refresh/import may be finishing an atomic write. Wait for it, then revalidate in Room.
    private suspend fun <T> withGroupWrites(ids: Set<Long>, work: () -> T): T {
        val locks = GroupUpdater.updating
        while (!synchronized(locks) { if (ids.any(locks::contains)) false else { locks.addAll(ids); true } }) {
            kotlinx.coroutines.delay(50)
        }
        return try { work() } finally { locks.removeAll(ids) }
    }

    private suspend fun deleteGroups(ids: Set<Long>): Map<Long, DeleteUndoBatch> = withContext(Dispatchers.IO + NonCancellable) {
        val batches = withGroupWrites(ids) {
            transaction { db, store ->
                prune(store)
                val order = db.groupDao().allGroups()
                val removed = removableStagedGroups(db, store, ids, runningProfiles())
                removed.associateWith(store::removeGroup).also { batches ->
                    if (batches.isNotEmpty()) repairGroupSelection(db, store, order, batches.keys, batches.values.last())
                }
            }
        }
        if (batches.isNotEmpty()) publishRemovedGroups(batches.keys)
        batches
    }

    private fun repairGroupSelection(db: SagerDatabase, store: DeleteUndoStore, order: List<ProxyGroup>,
                                     removed: Set<Long>, batch: DeleteUndoBatch) {
        var remaining = order.filter { it.id !in removed }
        if (remaining.isEmpty()) {
            val group = ProxyGroup(ungrouped = true)
            group.id = db.groupDao().createGroup(group)
            store.markReplacement(batch.id, group.id)
            remaining = listOf(group)
        }
        val visible = remaining.filter { !it.ungrouped || db.proxyDao().countByGroup(it.id) > 0L }.ifEmpty { remaining.take(1) }
        val selected = DataStore.configurationStore.getLong(Key.PROFILE_GROUP, -1L)
        if (visible.none { it.id == selected }) {
            val ids = visible.map { it.id }.toSet()
            val before = order.map { it.id }.filter { it == selected || it in ids }
            DataStore.selectedGroup = groupAfterRemoval(before, selected, selected)?.takeIf { it in ids } ?: visible.first().id
        }
        val selectedNode = DataStore.selectedProxy
        if (selectedNode > 0 && store.nodeGroups(listOf(selectedNode)).isEmpty()) {
            DataStore.selectedProxy = runningProfiles().firstOrNull() ?: 0L
        }
        if (runningProfiles().isEmpty() && DataStore.currentProfile > 0 &&
            store.nodeGroups(listOf(DataStore.currentProfile)).isEmpty()) DataStore.currentProfile = 0L
    }

    private suspend fun publishRemovedGroups(ids: Set<Long>) {
        for (id in ids) GroupManager.iterator { afterGroupCommit { groupRemoved(id) } }
        afterGroupCommit { ProfileManager.ruleIterator { onRestored() } }
        afterGroupCommit { SubscriptionUpdater.reconfigureUpdater() }
    }

    internal suspend fun removeGroup(groupId: Long): DeleteUndoBatch? = deleteGroups(setOf(groupId))[groupId]

    internal suspend fun removeStagedGroups(ids: Set<Long>): Set<Long> = deleteGroups(ids).keys

    private data class DuplicateGroupRequest(
        val matches: List<DuplicateGroupScanner.Match>, val primaryIds: Set<Long>, val duplicateIds: Set<Long>,
    ) {
        companion object {
            fun parse(expected: List<DuplicateGroupScanner.Match>): DuplicateGroupRequest? {
                if (expected.isEmpty()) return null
                val primaries = HashSet<Long>()
                val duplicates = sortedSetOf<Long>()
                val matches = expected.map { match ->
                    if (match.primary.id <= 0 || !primaries.add(match.primary.id) || match.duplicates.isEmpty()) return null
                    val members = match.duplicates.toList()
                    for (member in members) if (member.id <= 0 || !duplicates.add(member.id)) return null
                    match.copy(duplicates = members)
                }
                if (primaries.any { it in duplicates }) return null
                return DuplicateGroupRequest(matches, primaries, duplicates)
            }
        }
    }

    internal suspend fun removeDuplicateGroups(expected: List<DuplicateGroupScanner.Match>): DeleteUndoBatch? {
        val request = DuplicateGroupRequest.parse(expected) ?: return null
        return withContext(Dispatchers.IO + NonCancellable) {
            val batch = withGroupWrites(request.primaryIds + request.duplicateIds) {
                transaction { db, store ->
                    val order = db.groupDao().allGroups()
                    removeVerifiedDuplicateGroups(db, store, request, ::runningProfiles)?.also {
                        repairGroupSelection(db, store, order, request.duplicateIds, it)
                    }
                }
            } ?: return@withContext null
            publishRemovedGroups(request.duplicateIds)
            batch
        }
    }

    /** Transaction seam also used with an isolated Room database in instrumentation tests. */
    internal fun removeVerifiedDuplicateGroups(
        db: SagerDatabase, store: DeleteUndoStore, expected: List<DuplicateGroupScanner.Match>,
        activeProfiles: Set<Long>,
    ): DeleteUndoBatch? {
        val request = DuplicateGroupRequest.parse(expected) ?: return null
        return removeVerifiedDuplicateGroups(db, store, request) { activeProfiles }
    }

    private fun removeVerifiedDuplicateGroups(
        db: SagerDatabase, store: DeleteUndoStore, request: DuplicateGroupRequest,
        running: () -> Set<Long>,
    ): DeleteUndoBatch? {
        val groups = db.groupDao().allGroups()
        val byId = groups.associateBy { it.id }
        if (!byId.keys.containsAll(request.primaryIds)) return null
        if (request.duplicateIds.any { it !in byId }) return null

        // The scanner never dispatches/suspends internally: blocking here keeps all DAO reads
        // on Room's transaction thread. Include unrelated groups so primary ranking and URL
        // reservations are exactly the same as in the review (not a pairwise approximation).
        val fresh = runBlocking { DuplicateGroupScanner.scan(groups, db.proxyDao()::getByGroup) }
            .associateBy { it.primary.id }
        for (match in request.matches) {
            val current = fresh[match.primary.id] ?: return null
            if (current.primary != match.primary) return null
            val members = current.duplicates.associateBy { it.id }
            if (match.duplicates.any { members[it.id] != it }) return null
        }

        if (removableStagedGroups(db, store, request.duplicateIds, running()) != request.duplicateIds) return null
        return store.removeDuplicateGroups(request.duplicateIds)
    }

    private suspend fun afterGroupCommit(work: suspend () -> Unit) {
        try {
            work()
        } catch (_: Exception) {
            // A post-commit notification failure must not hide a valid undo token.
            Logs.w("Could not publish a duplicate-group database change")
        }
    }

    internal suspend fun removeRule(ruleId: Long): DeleteUndoBatch? = withContext(Dispatchers.IO + NonCancellable) {
        val batch = transaction { db, store ->
            prune(store)
            db.rulesDao().getById(ruleId)?.let(store::removeRule)
        }
        batch?.also { ProfileManager.ruleIterator { onRemoved(ruleId) } }
    }

    internal suspend fun removeStagedRules(ids: Set<Long>): Set<Long> = withContext(Dispatchers.IO + NonCancellable) {
        if (ids.isEmpty()) return@withContext emptySet()
        val removed = transaction { db, store ->
            prune(store)
            val rules = ids.mapNotNull(db.rulesDao()::getById)
            if (store.removeRules(rules) == null) emptySet() else rules.mapTo(linkedSetOf()) { it.id }
        }
        if (removed.isNotEmpty()) ProfileManager.ruleIterator { afterGroupCommit { onRestored() } }
        removed
    }

    suspend fun undo(batchId: Long): Boolean = withContext(Dispatchers.IO + NonCancellable) {
        val pending = transaction { _, store -> prune(store); store.get(batchId) } ?: return@withContext false
        fun restore(): Boolean = transaction { db, store ->
            val (batch, kind) = store.get(batchId) ?: return@transaction false
            val replacement = store.replacement(batch.id)
            if (!store.restore(batch, kind)) return@transaction false
            if (kind == DeleteKind.GROUP && replacement != null && db.proxyDao().countByGroup(replacement) == 0L &&
                db.groupDao().getById(replacement) == ProxyGroup(id = replacement, ungrouped = true)) {
                db.groupDao().deleteById(replacement)
                if (DataStore.configurationStore.getLong(Key.PROFILE_GROUP, -1L) == replacement)
                    DataStore.selectedGroup = batch.groupId
            }
            true
        }
        val (batch, kind) = pending
        if (kind == DeleteKind.DUPLICATE_GROUPS) {
            val groupIds = transaction { _, store -> store.archivedGroupIds(batchId).toSet() }
            if (groupIds.size != batch.count) return@withContext false
            val restored = lockGroups(groupIds) {
                transaction { db, store ->
                    val record = store.get(batchId) ?: return@transaction null
                    if (record != pending || store.archivedGroupIds(batchId).toSet() != groupIds ||
                        !store.restore(batch, kind)) return@transaction null
                    // Capture all rows before commit so notifications use the restored values.
                    groupIds.map { checkNotNull(db.groupDao().getById(it)) }
                }
            } ?: return@withContext false
            for (group in restored) GroupManager.iterator { afterGroupCommit { groupRestored(group) } }
            afterGroupCommit { ProfileManager.ruleIterator { onRestored() } }
            afterGroupCommit { SubscriptionUpdater.reconfigureUpdater() }
            return@withContext true
        }
        val restored = if (kind == DeleteKind.ROUTES) restore() else lockGroup(batch.groupId, ::restore) == true
        if (!restored) return@withContext false
        when (kind) {
            DeleteKind.GROUP -> {
                SagerDatabase.groupDao.getById(batch.groupId)?.let { group ->
                    GroupManager.iterator { groupRestored(group) }
                }
                ProfileManager.ruleIterator { onRestored() }
                SubscriptionUpdater.reconfigureUpdater()
            }
            DeleteKind.NODES, DeleteKind.CLEAR_GROUP -> GroupManager.postMembershipChange(batch.groupId)
            DeleteKind.ROUTES -> ProfileManager.ruleIterator { onRestored() }
            DeleteKind.DUPLICATE_GROUPS -> error("Duplicate-group undo must use the batch path")
        }
        true
    }

    internal data class Candidates(val ids: List<Long>, val names: List<String> = emptyList())

    internal fun cleanupCandidates(
        db: SagerDatabase, store: DeleteUndoStore, groupId: Long, duplicate: Boolean, active: Set<Long>,
        hideAddress: Boolean? = null,
    ): Candidates {
        if (!duplicate) {
            val ids = store.ids("SELECT id FROM proxy_entities WHERE groupId = ? AND status NOT IN (0, 1) ORDER BY userOrder, id", groupId)
            return Candidates(eligible(db, store, ids, active).toList())
        }

        val seen = HashSet<String>()
        val ids = mutableListOf<Long>()
        val profilesInOrder = store.ids("SELECT id FROM proxy_entities WHERE groupId = ? ORDER BY userOrder, id", groupId)
        for (chunk in profilesInOrder.chunked(DeleteUndoStore.CHUNK)) {
            val profiles = db.proxyDao().getEntities(chunk).associateBy { it.id }
            for (id in chunk) {
                val profile = profiles[id] ?: continue
                // This is the original equality key, including ConfigBean's raw-content rule.
                val key = Protocols.Deduplication(profile.requireBean(), profile.displayType()).hash()
                if (!seen.add(key)) ids.add(id)
            }
        }
        val removable = eligible(db, store, ids, active)
        val ordered = ids.filter { it in removable }
        val names = if (hideAddress == null || ordered.isEmpty()) emptyList() else {
            val sample = ordered.take(50)
            val profiles = db.proxyDao().getEntities(sample).associateBy { it.id }
            sample.mapNotNull { id -> profiles[id]?.let { AddressRedactor.beanTitle(it.requireBean(), hideAddress) } }
        }
        return Candidates(ordered, names)
    }

    internal suspend fun preview(groupId: Long, duplicate: Boolean, hideAddress: Boolean?) = withContext(Dispatchers.IO) {
        transaction { db, store ->
            val result = cleanupCandidates(db, store, groupId, duplicate, activeIds(), hideAddress)
            ProfileCleanupPreview(groupId, result.names, result.ids, duplicate)
        }
    }

    internal suspend fun applyCleanup(preview: ProfileCleanupPreview): DeleteUndoBatch? = withContext(Dispatchers.IO + NonCancellable) {
        val groupId = preview.groupId
        val batch = lockGroup(groupId) {
            transaction { db, store ->
                prune(store)
                removeNodesInTransaction(db, store, groupId, null, preview)
            }
        }
        batch?.also { GroupManager.postMembershipChange(groupId) }
    }
}
