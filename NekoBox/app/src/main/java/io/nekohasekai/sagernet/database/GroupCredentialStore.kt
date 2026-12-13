package io.nekohasekai.sagernet.database

import io.nekohasekai.sagernet.group.CredentialDraft
import io.nekohasekai.sagernet.group.GroupCredentialPass
import io.nekohasekai.sagernet.group.GroupCredentialPass.Ineligible
import io.nekohasekai.sagernet.group.credentialTarget
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal object GroupCredentialStore {
    /** Read all IDs once (ORDER BY userOrder, id); hydrate bounded batches, never N+1 queries.
     * A menu check is advisory. For save the caller runs the entire walk in one transaction. */
    private fun walk(dao: ProxyEntity.Dao, groupId: Long, draft: CredentialDraft?, checkActive: () -> Unit) {
        val ids = dao.getIdsByGroup(groupId)
        val pass = GroupCredentialPass(draft)
        for (start in ids.indices step 128) {
            checkActive()
            val batch = ids.subList(start, minOf(start + 128, ids.size))
            val rows = dao.getEntities(batch)
            if (rows.size != batch.size) throw Ineligible()
            val byId = rows.associateBy { it.id }
            val updated = ArrayList<ProxyEntity>()
            for (id in batch) {
                val row = byId[id]?.takeIf { it.groupId == groupId } ?: throw Ineligible()
                if (pass.visit(credentialTarget(row.requireBean()))) updated.add(row)
            }
            if (updated.isNotEmpty()) check(dao.updateProxy(updated) == updated.size)
        }
        pass.finish()
        checkActive()
    }

    suspend fun available(groupId: Long): Boolean = withContext(Dispatchers.IO) {
        val job = currentCoroutineContext()
        try {
            walk(SagerDatabase.proxyDao, groupId, null) { job.ensureActive() }
            true
        } catch (_: RuntimeException) {
            job.ensureActive()
            false // Fail closed; decoder errors may contain credential text. Don't log them.
        }
    }

    suspend fun replace(groupId: Long, draft: CredentialDraft): Boolean = withContext(Dispatchers.IO) {
        val job = currentCoroutineContext()
        val db = SagerDatabase.instance
        try {
            db.runInTransaction {
                if (db.groupDao().getById(groupId) == null) throw Ineligible()
                walk(db.proxyDao(), groupId, draft) { job.ensureActive() }
            }
        } catch (_: Ineligible) {
            return@withContext false
        }
        withContext(NonCancellable) { GroupManager.postReload(groupId) }
        true
    }
}
