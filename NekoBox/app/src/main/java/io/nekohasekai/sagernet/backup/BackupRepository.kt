package io.nekohasekai.sagernet.backup

import android.os.Parcel
import android.os.Parcelable
import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.database.*
import io.nekohasekai.sagernet.database.preference.KeyValuePair
import io.nekohasekai.sagernet.database.preference.PublicDatabase
import io.nekohasekai.sagernet.ktx.app
import moe.matsuri.nb4a.utils.Util
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Keeps the pre26 Parcel/base64 envelope, using CURRENT entity codecs (hosts, DNS, native beans). */
object BackupRepository {
    data class Selection(val profiles: Boolean, val rules: Boolean, val settings: Boolean)
    data class RestorePlan(
        val profiles: List<ProxyEntity>?, val groups: List<ProxyGroup>?,
        val rules: List<RuleEntity>?, val settings: List<KeyValuePair>?,
        val recovery: RecoveryReport? = null,
    )
    data class RecoveryReport(
        val groups: RecordCount, val profiles: RecordCount, val rules: RecordCount,
        val clearedGroupReferences: Int,
    )
    data class RecordCount(val recovered: Int, val skipped: Int)

    fun encodeParcel(value: Parcelable): String {
        val parcel = Parcel.obtain()
        return try {
            value.writeToParcel(parcel, 0)
            Util.b64EncodeUrlSafe(parcel.marshall())
        } finally { parcel.recycle() }
    }

    @Synchronized
    fun export(selection: Selection): String {
        require(selection.profiles || selection.rules || selection.settings) { "Select at least one backup section" }
        val out = JSONObject().put("version", 1)
        fun array(values: List<Parcelable>) = JSONArray().apply { values.forEach { put(encodeParcel(it)) } }
        // Read each database in a consistent snapshot without rewriting any entity or setting.
        SagerDatabase.instance.runInTransaction {
            if (selection.profiles) {
                out.put("profiles", array(SagerDatabase.proxyDao.getAll()))
                out.put("groups", array(SagerDatabase.groupDao.allGroups()))
            }
            if (selection.rules) out.put("rules", array(SagerDatabase.rulesDao.allRules()))
        }
        if (selection.settings) PublicDatabase.instance.runInTransaction {
            out.put("settings", array(PublicDatabase.kvPairDao.all().filterNot { RetiredBandwidthSettings.contains(it.key) }))
        }
        return out.toString(2).also { require(it.toByteArray().size <= BackupArchive.MAX_BYTES) { "Backup exceeds size limit" } }
    }

    fun parse(bytes: ByteArray): JSONObject = parse(bytes.inputStream())

    fun parse(input: InputStream): JSONObject {
        val json = BackupArchive.decode(input)
        val content = try {
            JSONObject(json)
        } catch (_: org.json.JSONException) {
            throw IllegalArgumentException("Invalid backup JSON")
        }
        return content.also(::validateEnvelope)
    }

    fun validateEnvelope(content: JSONObject) {
        val version = content.opt("version")
        require(version is Number && version.toDouble() == 1.0) { "Unsupported backup format version" }
        require(listOf("profiles", "rules", "settings").any(content::has)) { "No backup sections" }
        if (content.has("profiles")) require(content.has("groups")) { "Missing groups section" }
        if (content.has("groups")) require(content.has("profiles")) { "Missing profiles section" }
        for (key in listOf("profiles", "groups", "rules", "settings")) if (content.has(key)) {
            require(content.get(key) is JSONArray) { "Invalid $key section" }
            require(content.getJSONArray(key).length() <= 100000) { "Too many backup entries" }
        }
    }

    private val parcelBase64 = Regex("[A-Za-z0-9_+/=\\-\\r\\n]+")

    private fun <T> decodeEntry(entry: Any?, creator: (Parcel) -> T): T {
        require(entry is String && entry.isNotEmpty() && entry.length <= BackupArchive.MAX_BYTES)
        require(entry.matches(parcelBase64))
        val bytes = Util.b64Decode(entry)
        require(bytes.isNotEmpty())
        val parcel = Parcel.obtain()
        return try {
            parcel.unmarshall(bytes, 0, bytes.size)
            parcel.setDataPosition(0)
            creator(parcel).also { require(parcel.dataAvail() == 0) }
        } finally { parcel.recycle() }
    }

    private fun <T> decode(content: JSONObject, section: String, creator: (Parcel) -> T): List<T> {
        val array = content.getJSONArray(section)
        return (0 until array.length()).map { i ->
            try {
                decodeEntry(array.get(i), creator)
            } catch (failure: Exception) {
                // Generic parse exceptions can include node URLs or credentials.
                val detail = (failure as? LegacyBackupException)?.message ?: "Unsupported or damaged entry"
                throw LegacyBackupException("$section #${i + 1}: $detail")
            }
        }
    }

    /** Decode and validate every selected record BEFORE stopping service or writing anything. */
    fun prepare(content: JSONObject, selection: Selection): RestorePlan {
        validateEnvelope(content)
        val decodedGroups = if (selection.profiles && content.has("profiles")) decode(content, "groups") { parcel ->
            LegacyBackupCodec.group(requireNotNull(parcel.createByteArray()) { "Missing group payload" })
        } else null
        val groups = decodedGroups?.map { it.value }
        val groupCodecs = decodedGroups?.associateBy { it.value.id }
        val profiles = if (groupCodecs != null) decode(content, "profiles") { parcel ->
            val bytes = requireNotNull(parcel.createByteArray()) { "Missing profile payload" }
            require(bytes.isNotEmpty()) { "Empty profile payload" }
            LegacyProfileBackup.decode(bytes, groupCodecs)
        } else null
        val rules = if (selection.rules && content.has("rules")) decode(content, "rules", LegacyBackupCodec::rule) else null
        val settings = if (selection.settings && content.has("settings")) decode(content, "settings", KeyValuePair.CREATOR::createFromParcel) else null
        fun validateIds(ids: List<Long>) {
            require(ids.all { it > 0 } && ids.toSet().size == ids.size) { "Invalid or duplicate backup IDs" }
        }
        profiles?.let { validateIds(it.map(ProxyEntity::id)) }
        groups?.let { validateIds(it.map(ProxyGroup::id)) }
        rules?.let { validateIds(it.map(RuleEntity::id)) }
        if (profiles != null && groups != null) {
            val ids = groups.map { it.id }.toSet()
            require(profiles.all { it.groupId in ids }) { "Backup profile references missing group" }
        }
        settings?.let {
            require(it.map(KeyValuePair::key).toSet().size == it.size) { "Duplicate setting keys" }
            it.forEach(::validateSetting)
        }
        require(profiles != null || rules != null || settings != null) { "Select at least one available section" }
        return RestorePlan(profiles, groups, rules, settings?.filterNot { RetiredBandwidthSettings.contains(it.key) })
    }

    /** Preview recoverable records without touching either database. Settings are never recovered. */
    fun prepareRecovery(content: JSONObject, selection: Selection): RestorePlan {
        validateEnvelope(content)
        require(!selection.settings) { "Recovery does not import global settings" }
        val groupEntries = content.optJSONArray("groups").takeIf { selection.profiles }
        val profileEntries = content.optJSONArray("profiles").takeIf { selection.profiles }
        val ruleEntries = content.optJSONArray("rules").takeIf { selection.rules }
        require(groupEntries != null || ruleEntries != null) { "Select at least one available section" }

        val groups = recoverEntries(groupEntries) { parcel, claimId ->
            val bytes = recoveryPayload(parcel, claimId)
            LegacyBackupCodec.group(bytes, recover = true)
        }
        val groupCodecs = groups.associateBy { it.value.id }
        val profiles = recoverEntries(profileEntries) { parcel, claimId ->
            val bytes = recoveryPayload(parcel, claimId)
            LegacyProfileBackup.decode(bytes, groupCodecs)
        }
        val closedProfiles = BackupRecovery.closedProfiles(profiles)
        val profileIds = closedProfiles.mapTo(hashSetOf(), ProxyEntity::id)
        var cleared = 0
        fun clearMissing(id: Long): Long {
            if (id <= 0 || id in profileIds) return id
            cleared++
            return -1
        }
        val closedGroups = groups.map { (group) ->
            group.copy(frontProxy = clearMissing(group.frontProxy), landingProxy = clearMissing(group.landingProxy))
        }
        val rules = recoverEntries(ruleEntries) { parcel, claimId ->
            require(parcel.dataAvail() >= Long.SIZE_BYTES)
            claimId(parcel.readLong())
            parcel.setDataPosition(0)
            LegacyBackupCodec.rule(parcel)
        }.filter { it.outbound <= 0 || it.outbound in profileIds }
        fun count(entries: JSONArray?, recovered: Int) = RecordCount(recovered, (entries?.length() ?: 0) - recovered)
        return RestorePlan(closedProfiles.takeIf { profileEntries != null }, closedGroups.takeIf { groupEntries != null },
            rules.takeIf { ruleEntries != null }, null,
            RecoveryReport(count(groupEntries, closedGroups.size), count(profileEntries, closedProfiles.size),
                count(ruleEntries, rules.size), cleared))
    }

    private fun recoveryPayload(parcel: Parcel, claimId: (Long) -> Unit): ByteArray {
        val bytes = requireNotNull(parcel.createByteArray())
        claimId(ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).getLong(Int.SIZE_BYTES))
        return bytes
    }

    private fun <T : Any> recoverEntries(array: JSONArray?, decode: (Parcel, (Long) -> Unit) -> T): List<T> {
        if (array == null) return emptyList()
        val seen = hashSetOf<Long>()
        val duplicates = hashSetOf<Long>()
        val decoded = mutableListOf<Pair<Long, T>>()
        for (i in 0 until array.length()) {
            try {
                var id = 0L
                val value = decodeEntry(array.get(i)) { parcel ->
                    decode(parcel) { candidate ->
                        require(candidate > 0)
                        id = candidate
                        // Reserve the identity before decoding so an unsupported record cannot
                        // make a reference resolve to a different record with the same ID.
                        if (!seen.add(id)) {
                            duplicates += id
                            throw IllegalArgumentException("Duplicate backup ID")
                        }
                    }
                }
                decoded += id to value
            } catch (_: Exception) {
                // Recovery reports counts only. Raw parser errors can contain credentials.
            }
        }
        return decoded.mapNotNull { (id, value) -> value.takeUnless { id in duplicates } }
    }

    @Suppress("DEPRECATION")
    private fun validateSetting(pair: KeyValuePair) {
        require(pair.key.isNotBlank()) { "Empty setting key" }
        val size = pair.value.size
        when (pair.valueType) {
            KeyValuePair.TYPE_BOOLEAN -> require(size == 1 && pair.value[0].toInt() in 0..1)
            KeyValuePair.TYPE_FLOAT, KeyValuePair.TYPE_INT -> require(size == 4)
            KeyValuePair.TYPE_LONG -> require(size == 8)
            KeyValuePair.TYPE_STRING -> Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(pair.value))
            KeyValuePair.TYPE_STRING_SET -> {
                val buffer = ByteBuffer.wrap(pair.value)
                while (buffer.hasRemaining()) {
                    require(buffer.remaining() >= 4) { "Truncated string set" }
                    val length = buffer.int
                    require(length >= 0 && length <= buffer.remaining()) { "Invalid string set length" }
                    buffer.position(buffer.position() + length)
                }
            }
            else -> error("Unsupported setting value type")
        }
    }

    /** Append copies only; leave the active service, preferences, caches and undo history alone. */
    @Synchronized
    fun append(plan: RestorePlan): List<ProxyGroup> {
        require(plan.settings == null) { "Append does not import global settings" }
        val groups = plan.groups.orEmpty()
        val profiles = plan.profiles.orEmpty()
        val rules = plan.rules.orEmpty().filterNot(RetiredRouteCatalog::owns)
        require(plan.groups != null || plan.rules != null) { "Select groups and profiles or routing rules" }
        if (plan.recovery != null) require(groups.isNotEmpty() || rules.isNotEmpty()) { "No recoverable backup records" }
        val profileIds = profiles.map(ProxyEntity::id).toSet()
        fun validateReference(id: Long) {
            require(id <= 0 || id in profileIds) { "Append requires the referenced profiles in the same import" }
        }
        groups.forEach { validateReference(it.frontProxy); validateReference(it.landingProxy) }
        profiles.forEach { profile ->
            profile.chainBean?.proxies.orEmpty().forEach {
                require(it in profileIds) { "Append requires all chain members in the same import" }
            }
        }
        rules.forEach { validateReference(it.outbound) }

        val added = mutableListOf<ProxyGroup>()
        SagerDatabase.instance.runInTransaction {
            val groupDao = SagerDatabase.groupDao
            val proxyDao = SagerDatabase.proxyDao
            val ruleDao = SagerDatabase.rulesDao
            fun nextOrder(max: Long, index: Int): Long {
                val offset = index.toLong() + 1
                require(max <= Long.MAX_VALUE - offset) { "No space to append backup ordering" }
                return max + offset
            }
            val groupIdMap = mutableMapOf<Long, Long>()
            val groupMax = if (groups.isEmpty()) 0 else groupDao.allGroups().maxOfOrNull { it.userOrder } ?: 0
            val orderedGroups = groups.sortedWith(compareBy(ProxyGroup::userOrder, ProxyGroup::id))
            for ((index, group) in orderedGroups.withIndex()) {
                val copy = group.copy(id = 0, userOrder = nextOrder(groupMax, index),
                    ungrouped = false, frontProxy = -1, landingProxy = -1)
                copy.id = groupDao.createGroup(copy)
                groupIdMap[group.id] = copy.id
                added += copy
            }
            val profileIdMap = HashMap<Long, Long>(profiles.size)
            val chains = mutableListOf<ProxyEntity>()
            // Bound Room's temporary copies and ID lists while keeping one transaction.
            for (start in profiles.indices step 512) {
                val batch = profiles.subList(start, minOf(start + 512, profiles.size))
                val copies = batch.map { it.copy(id = 0, groupId = groupIdMap.getValue(it.groupId)) }
                val inserted = proxyDao.insertAndGetIds(copies)
                check(inserted.size == copies.size)
                for (index in copies.indices) {
                    val id = inserted[index]
                    profileIdMap[batch[index].id] = id
                    if (copies[index].chainBean != null) chains += copies[index].copy(id = id)
                }
            }
            fun remap(id: Long): Long = if (id > 0) profileIdMap.getValue(id) else id
            for (start in chains.indices step 512) {
                val batch = chains.subList(start, minOf(start + 512, chains.size)).map { profile ->
                    // Reusable plan: remapping IDs must not mutate the source beans.
                    profile.copy(chainBean = checkNotNull(profile.chainBean).clone().apply {
                        proxies = proxies.orEmpty().map(::remap).toMutableList()
                    })
                }
                check(proxyDao.updateProxy(batch) == batch.size)
            }
            orderedGroups.zip(added).forEach { (group, copy) ->
                copy.frontProxy = remap(group.frontProxy)
                copy.landingProxy = remap(group.landingProxy)
                groupDao.updateGroup(copy)
            }
            if (rules.isNotEmpty()) {
                val existingRules = ruleDao.allRules()
                val ruleMax = existingRules.maxOfOrNull { it.userOrder } ?: 0
                val builtinKeys = existingRules.mapNotNull { it.builtinKey.takeIf(String::isNotEmpty) }.toMutableSet()
                ruleDao.insert(rules.sortedWith(compareBy(RuleEntity::userOrder, RuleEntity::id)).mapIndexed { index, rule ->
                    // A catalog key is a singleton identity. Keep duplicates as independent rules.
                    val key = rule.builtinKey.takeIf { it.isNotEmpty() && builtinKeys.add(it) }.orEmpty()
                    require(key.isNotEmpty() || !rule.hasCatalogSource || rule.sourceUrl.isNotBlank()) {
                        "Cannot append a duplicate catalog rule without its source URL"
                    }
                    rule.copy(id = 0, userOrder = nextOrder(ruleMax, index), outbound = remap(rule.outbound), builtinKey = key)
                })
            }
        }
        return added
    }

    /**
     * One SQLite transaction across profile DB + ATTACHed configuration DB, not two independent
     * Room commits. Both production DBs use TRUNCATE journals (SQLite super-journal atomicity).
     * Settings are inserted through bound parameters; Room's entity codecs remain untouched.
     */
    @Synchronized
    fun restore(plan: RestorePlan) {
        require(plan.recovery == null) { "Recovered backups can only be appended" }
        val room = SagerDatabase.instance
        val database = room.openHelper.writableDatabase
        val quarantine = if (plan.profiles != null) SnapshotQuarantine(
            File(app.noBackupFilesDir, "subscription_configs")
        ) else null
        var attached = false
        var committed = false
        try {
            if (plan.settings != null) {
                // Force schema creation/migration before ATTACH, outside the restore transaction.
                PublicDatabase.instance.openHelper.writableDatabase
                database.execSQL("ATTACH DATABASE ? AS backup_settings", arrayOf(app.getDatabasePath(Key.DB_PUBLIC).absolutePath))
                attached = true
                for (schema in listOf("main", "backup_settings")) {
                    database.query("PRAGMA $schema.journal_mode").use { cursor ->
                        check(cursor.moveToFirst() && cursor.getString(0).lowercase() in setOf("delete", "truncate", "persist")) {
                            "Restore requires rollback-journal databases"
                        }
                    }
                }
            }
            quarantine?.stage()
            room.runInTransaction {
                io.nekohasekai.sagernet.database.DeleteUndoStore(database, System.currentTimeMillis())
                    .clearForImport(profiles = plan.profiles != null && plan.groups != null, rules = plan.rules != null)
                if (plan.profiles != null && plan.groups != null) {
                    SagerDatabase.proxyDao.reset()
                    SagerDatabase.groupDao.reset()
                    SagerDatabase.groupDao.insert(plan.groups)
                    SagerDatabase.proxyDao.insert(plan.profiles)
                }
                if (plan.rules != null) {
                    SagerDatabase.rulesDao.reset()
                    SagerDatabase.rulesDao.insert(plan.rules.filterNot(RetiredRouteCatalog::owns))
                }
                if (plan.settings != null) {
                    database.execSQL("DELETE FROM backup_settings.KeyValuePair")
                    plan.settings.forEach {
                        database.execSQL("INSERT INTO backup_settings.KeyValuePair (`key`, valueType, value) VALUES (?, ?, ?)",
                            arrayOf(it.key, it.valueType, it.value))
                    }
                }
            }
            committed = true
        } catch (error: Throwable) {
            try { quarantine?.rollback() } catch (rollback: Throwable) { error.addSuppressed(rollback) }
            throw error
        } finally {
            // Never report a committed import as failed merely because private cache cleanup failed.
            if (attached) runCatching { database.execSQL("DETACH DATABASE backup_settings") }
            if (committed) quarantine?.discard()
        }
    }
}
