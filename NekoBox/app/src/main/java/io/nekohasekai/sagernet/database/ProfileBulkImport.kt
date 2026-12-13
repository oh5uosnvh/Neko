package io.nekohasekai.sagernet.database

import android.content.Context
import io.nekohasekai.sagernet.fmt.AbstractBean
import io.nekohasekai.sagernet.ktx.app
import io.nekohasekai.sagernet.ktx.applyDefaultValues
import io.nekohasekai.sagernet.template.BuiltInTemplates
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal object ProfileBulkImport {
    const val BATCH_SIZE = 128

    suspend fun insert(groupId: Long, beans: List<AbstractBean>): List<Long> = withContext(Dispatchers.IO) {
        if (beans.isEmpty()) return@withContext emptyList()
        insert(SagerDatabase.instance, groupId, beans).also { GroupManager.postReload(groupId) }
    }

    // Keep the transaction usable with an isolated database and no app-wide reload.
    internal suspend fun insert(
        db: SagerDatabase,
        groupId: Long,
        beans: List<AbstractBean>,
        context: Context = app,
        beforeInsert: (ProxyGroup) -> Unit = {},
        afterInsert: (List<Long>) -> Unit = {},
    ): List<Long> = withContext(Dispatchers.IO) {
        if (beans.isEmpty()) return@withContext emptyList()
        BuiltInTemplates.formatImported(context, beans)
        val job = currentCoroutineContext()
        val inserted = ArrayList<Long>(beans.size)
        val proxies = db.proxyDao()
        db.runInTransaction {
            beforeInsert(checkNotNull(db.groupDao().getById(groupId)))
            var order = proxies.nextOrder(groupId) ?: 1L
            for (start in beans.indices step BATCH_SIZE) {
                job.ensureActive()
                val end = minOf(start + BATCH_SIZE, beans.size)
                val entities = (start until end).map { index ->
                    val bean = beans[index]
                    bean.applyDefaultValues()
                    ProxyEntity(groupId = groupId, userOrder = order++).apply { putBean(bean) }
                }
                inserted.addAll(proxies.insertAndGetIds(entities))
            }
            afterInsert(inserted)
        }
        inserted.toList()
    }
}
