package io.nekohasekai.sagernet.database

import android.database.sqlite.SQLiteCantOpenDatabaseException
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.aidl.TrafficData
import io.nekohasekai.sagernet.fmt.AbstractBean
import io.nekohasekai.sagernet.ktx.Logs
import io.nekohasekai.sagernet.ktx.app
import io.nekohasekai.sagernet.ktx.applyDefaultValues
import android.database.SQLException
import io.nekohasekai.sagernet.template.BuiltInTemplates
import java.io.IOException
import java.util.*


object ProfileManager {

    interface Listener {
        suspend fun onAdd(profile: ProxyEntity)
        suspend fun onTrafficCleared(groupId: Long) = Unit
        suspend fun onTrafficBatch(rows: Map<Long, TrafficData>) {
            rows.values.forEach { onUpdated(it) }
        }
        suspend fun onUpdated(data: TrafficData)
        suspend fun onUpdated(profile: ProxyEntity, noTraffic: Boolean)
        suspend fun onRemoved(groupId: Long, profileId: Long)
    }

    interface RuleListener {
        suspend fun onAdd(rule: RuleEntity)
        suspend fun onUpdated(rule: RuleEntity)
        suspend fun onRemoved(ruleId: Long)
        suspend fun onCleared()
        suspend fun onRestored() = Unit
    }

    private val listeners = ArrayList<Listener>()
    private val ruleListeners = ArrayList<RuleListener>()

    suspend fun iterator(what: suspend Listener.() -> Unit) {
        synchronized(listeners) {
            listeners.toList()
        }.forEach { listener ->
            what(listener)
        }
    }

    suspend fun ruleIterator(what: suspend RuleListener.() -> Unit) {
        val ruleListeners = synchronized(ruleListeners) {
            ruleListeners.toList()
        }
        for (listener in ruleListeners) {
            what(listener)
        }
    }

    fun addListener(listener: Listener) {
        synchronized(listeners) {
            listeners.add(listener)
        }
    }

    fun removeListener(listener: Listener) {
        synchronized(listeners) {
            listeners.remove(listener)
        }
    }

    fun addListener(listener: RuleListener) {
        synchronized(ruleListeners) {
            ruleListeners.add(listener)
        }
    }

    fun removeListener(listener: RuleListener) {
        synchronized(ruleListeners) {
            ruleListeners.remove(listener)
        }
    }

    suspend fun createProfile(groupId: Long, bean: AbstractBean): ProxyEntity {
        bean.applyDefaultValues()

        val profile = ProxyEntity(groupId = groupId).apply {
            id = 0
            putBean(bean)
            userOrder = SagerDatabase.proxyDao.nextOrder(groupId) ?: 1
        }
        profile.id = SagerDatabase.proxyDao.addProxy(profile)
        iterator { onAdd(profile) }
        return profile
    }

    /** For an imported single URI. Manual profile creation keeps its original name. */
    suspend fun importProfile(groupId: Long, bean: AbstractBean): ProxyEntity {
        bean.name?.let { bean.name = BuiltInTemplates.formatName(app, it) }
        return createProfile(groupId, bean)
    }

    suspend fun updateProfile(profile: ProxyEntity) {
        updateProfile(listOf(profile))
    }

    suspend fun updateProfile(profiles: List<ProxyEntity>) {
        SagerDatabase.instance.runInTransaction {
            val dao = SagerDatabase.proxyDao
            // An editor can hold a detached profile across a manual reorder.
            profiles.forEach { profile ->
                dao.getUserOrder(profile.groupId, profile.id)?.let { profile.userOrder = it }
            }
            dao.updateProxy(profiles)
        }
        if (DataStore.serviceState.connected && profiles.any { it.id == DataStore.currentProfile }) {
            io.nekohasekai.sagernet.ipinfo.QueryRouteChanges.changed()
        }
        profiles.forEach {
            iterator { onUpdated(it, false) }
        }
    }

    suspend fun clearTrafficCounters(groupId: Long) {
        SagerDatabase.proxyDao.clearTrafficCounters(groupId)
        // Also clear live counters that have not been persisted yet.
        iterator { onTrafficCleared(groupId) }
    }

    suspend fun updateTraffic(profileId: Long, tx: Long, rx: Long) {
        if (SagerDatabase.proxyDao.updateTraffic(profileId, tx, rx) == 0) return
        iterator { onUpdated(TrafficData(id = profileId, rx = rx, tx = tx)) }
    }

    suspend fun deleteProfile(groupId: Long, profileId: Long) {
        deleteProfilesUndoable(groupId, listOf(profileId))
    }

    // Compatibility with callers still using the quick-delete entry point.
    suspend fun deleteProfile2(groupId: Long, profileId: Long) = deleteProfile(groupId, profileId)

    suspend fun deleteProfilesUndoable(groupId: Long, profileIds: Collection<Long>): DeleteUndoBatch? =
        DurableDeleteManager.removeNodes(groupId, profileIds)

    suspend fun previewDuplicateCleanup(groupId: Long, hideAddress: Boolean): ProfileCleanupPreview =
        DurableDeleteManager.preview(groupId, duplicate = true, hideAddress = hideAddress)

    suspend fun previewUnavailableCleanup(groupId: Long): ProfileCleanupPreview =
        DurableDeleteManager.preview(groupId, duplicate = false, hideAddress = null)

    suspend fun applyCleanup(preview: ProfileCleanupPreview): DeleteUndoBatch? = DurableDeleteManager.applyCleanup(preview)

    fun getProfile(profileId: Long): ProxyEntity? {
        if (profileId == 0L) return null
        return try {
            SagerDatabase.proxyDao.getById(profileId)
        } catch (ex: SQLiteCantOpenDatabaseException) {
            throw IOException(ex)
        } catch (ex: SQLException) {
            Logs.w(ex)
            null
        }
    }

    fun getProfiles(profileIds: List<Long>): List<ProxyEntity> {
        if (profileIds.isEmpty()) return listOf()
        return try {
            SagerDatabase.proxyDao.getEntities(profileIds)
        } catch (ex: SQLiteCantOpenDatabaseException) {
            throw IOException(ex)
        } catch (ex: SQLException) {
            Logs.w(ex)
            listOf()
        }
    }

    // postUpdate: post to listeners, don't change the DB

    suspend fun postUpdate(profileId: Long, noTraffic: Boolean = false) {
        postUpdate(getProfile(profileId) ?: return, noTraffic)
    }

    suspend fun postUpdate(profile: ProxyEntity, noTraffic: Boolean = false) {
        iterator { onUpdated(profile, noTraffic) }
    }

    suspend fun postUpdate(data: TrafficData) {
        iterator { onUpdated(data) }
    }

    suspend fun createRule(rule: RuleEntity, post: Boolean = true): RuleEntity {
        rule.userOrder = SagerDatabase.rulesDao.nextOrder() ?: 1
        rule.id = SagerDatabase.rulesDao.createRule(rule)
        if (post) {
            ruleIterator { onAdd(rule) }
        }
        return rule
    }

    suspend fun updateRule(rule: RuleEntity) {
        SagerDatabase.rulesDao.updateRule(rule)
        ruleIterator { onUpdated(rule) }
    }

    suspend fun deleteRule(ruleId: Long) {
        deleteRuleUndoable(ruleId)
    }

    suspend fun deleteRuleUndoable(ruleId: Long): DeleteUndoBatch? = DurableDeleteManager.removeRule(ruleId)

    suspend fun deleteRules(rules: List<RuleEntity>) {
        rules.forEach { deleteRuleUndoable(it.id) }
    }

    suspend fun ensureDefaultRoutes(reset: Boolean = false): List<RuleEntity> =
        DefaultRouteStore.ensure(SagerDatabase.instance, reset)

    suspend fun getRules(): List<RuleEntity> = ensureDefaultRoutes()

}
