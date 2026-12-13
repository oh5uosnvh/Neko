package io.nekohasekai.sagernet.group

import androidx.room.withTransaction
import io.nekohasekai.sagernet.GroupType
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.GroupManager
import io.nekohasekai.sagernet.database.ProfileBulkImport
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.fmt.AbstractBean
import io.nekohasekai.sagernet.fmt.AndroidConfigBuildEnvironment
import io.nekohasekai.sagernet.fmt.scopedDoh
import io.nekohasekai.sagernet.fmt.unscopedNodeDns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.matsuri.nb4a.SingBoxDnsServerParser

object GroupDnsManagement {
    internal class InvalidDns(line: Int) : IllegalArgumentException("Invalid DNS on line $line") {
        val lineNumber = line
    }

    internal class InvalidHosts : IllegalArgumentException("Invalid Hosts mapping")

    internal fun mergeDetectedHosts(
        current: Map<String, List<String>>,
        candidates: Map<String, List<String>>,
        selected: Set<String>,
    ): Map<String, List<String>> = current.filterKeys { it !in candidates || it in selected } +
        candidates.filterKeys { it in selected && it !in current }

    /** Backfill from older source/ZIP snapshots before an update can replace them. */
    private fun imported(group: ProxyGroup, stored: StoredSubscriptionConfig?): GroupYamlSidebands {
        val legacy = if (group.importedDnsYaml == null || group.importedHostsYaml == null) {
            GroupYamlSidebands.fromLegacySnapshot(
                SubscriptionConfigStore.readImportedHosts(group.id), stored?.configurationText,
                allowFragment = group.type == GroupType.SUBSCRIPTION,
            )
        } else GroupYamlSidebands.Empty
        return GroupYamlSidebands.stored(group.importedDnsYaml, group.importedHostsYaml).withFallback(legacy)
    }

    /** Stage settings on the same Room row as the successful node update. */
    internal fun rememberSidebands(
        group: ProxyGroup, incoming: GroupYamlSidebands, previous: StoredSubscriptionConfig?, editor: Boolean = false,
        appendFile: Boolean = false,
    ) {
        // The YAML editor displays effective overrides. Saving that view must not turn a
        // manager override into imported provider data or discard the masked original.
        val original = if (editor) incoming.withoutOverrides(group.dohOverride ?: group.manualNodeDns(), group.hostsOverride)
            else incoming
        val existing = imported(group, previous)
        val merged = if (appendFile) existing.mergeForAppend(original) else existing.merged(original)
        GroupYamlSidebands.serialize(merged.dns)?.let { group.importedDnsYaml = it }
        GroupYamlSidebands.serialize(merged.hosts)?.let { group.importedHostsYaml = it }
    }

    internal fun importedDoh(
        group: ProxyGroup, nodes: Collection<String>, incoming: GroupYamlSidebands = GroupYamlSidebands.Empty,
    ): ClashDnsCandidates.Profile? = imported(group, SubscriptionConfigStore.read(group.id)).merged(incoming).dnsProjection(nodes)

    internal fun inheritedHosts(group: ProxyGroup, incoming: GroupYamlSidebands = GroupYamlSidebands.Empty): Map<String, List<String>> =
        imported(group, SubscriptionConfigStore.read(group.id)).merged(incoming).hostsProjection()

    internal fun effectiveHosts(
        group: ProxyGroup, stored: StoredSubscriptionConfig?, incoming: GroupYamlSidebands = GroupYamlSidebands.Empty,
    ): Map<String, List<String>> = group.hostsOverride?.let(GroupHosts::parseHosts)
        ?: imported(group, stored).merged(incoming).hostsProjection(forRuntime = true)

    /** A null override inherits; a blank one also masks fields embedded in the original YAML. */
    internal fun yamlOverrides(group: ProxyGroup, stored: StoredSubscriptionConfig?): Map<String, Any?> =
        imported(group, stored).yamlOverrides(group.dohOverride ?: group.manualNodeDns(), group.hostsOverride)

    /** An actual YAML snapshot supplies its own source; only persisted choices may overlay it. */
    internal fun editorYamlOverrides(
        group: ProxyGroup, stored: StoredSubscriptionConfig?, draft: SubscriptionEditorFormat.Draft,
    ): Map<String, Any?> {
        val explicit = group.dohOverride ?: group.manualNodeDns()
        val overrides = yamlOverrides(group, stored)
        val hasYamlSource = draft.format == SubscriptionEditorFormat.Format.YAML || draft.yamlContext != null
        return if (explicit == null && stored != null && hasYamlSource) overrides - "dns" else overrides
    }

    /** Stage the local editor choice in the same transaction as the saved source and nodes. */
    internal fun rememberEditorDns(group: ProxyGroup, choice: String?) {
        if (choice == null) return
        validateDoh(choice)
        group.dohOverride = choice
        if (choice.isBlank()) group.saveManualNodeDns("")
    }

    internal suspend fun rememberImportedConfig(groupId: Long, content: String, ownedProfileIds: List<Long>) {
        require(content.encodeToByteArray().size <= SubscriptionConfigFileStore.MAX_CONFIG_BYTES)
        update(groupId, notify = false) { group ->
            check(group.type == GroupType.BASIC)
            rememberSidebands(group, GroupYamlSidebands.read(content), SubscriptionConfigStore.read(groupId))
            SubscriptionConfigStore.save(groupId, content, SubscriptionConfigStore.IMPORT_USER_AGENT, ownedProfileIds)
        }
    }

    internal suspend fun importProfiles(
        groupId: Long,
        nodes: List<AbstractBean>,
        sidebands: GroupYamlSidebands,
        source: String?,
        fileName: String? = null,
        appendFile: Boolean = false,
    ): List<Long> {
        check(GroupUpdater.updating.add(groupId)) { "Group update in progress" }
        var previous: StoredSubscriptionConfig? = null
        var saveSource = source != null
        var storedSource = false
        val ids = try {
            val originalYaml = source?.takeIf { appendFile }?.let(OriginalYamlSource::find)
            ProfileBulkImport.insert(SagerDatabase.instance, groupId, nodes, beforeInsert = { group ->
                check(group.type == GroupType.BASIC)
                previous = SubscriptionConfigStore.read(groupId)
                if (appendFile) {
                    // An existing snapshot owns specific rows. With no snapshot the editor
                    // recovers ALL editable rows, not just the last file. Preserve either state.
                    saveSource = source != null && previous == null && !SubscriptionConfigStore.hasSourceFiles(groupId) &&
                        SagerDatabase.proxyDao.countByGroup(groupId) == 0L
                }
                val title = SubscriptionNames.fromLocalFile(fileName)
                // The first successful file import names a new group, never the built-in group
                // or an existing collection receiving additional nodes.
                if (title != null && group.name.isNullOrBlank() && !group.ungrouped && previous == null &&
                    SagerDatabase.proxyDao.countByGroup(groupId) == 0L) {
                    group.name = title
                }
                rememberSidebands(group, sidebands, previous, appendFile = appendFile)
                val hosts = if (group.rewriteHosts) effectiveHosts(group, previous, GroupYamlSidebands.Empty) else emptyMap()
                if (hosts.isNotEmpty()) nodes.forEach { GroupHostMapping.rewrite(it, hosts, true) }
                SagerDatabase.groupDao.updateGroup(group)
            }, afterInsert = { inserted ->
                if (saveSource && source != null) {
                    SubscriptionConfigStore.save(groupId, source, SubscriptionConfigStore.IMPORT_USER_AGENT, inserted,
                        originalYaml = originalYaml ?: previous?.originalYaml)
                    storedSource = true
                }
            })
        } catch (e: Throwable) {
            if (storedSource) runCatching { SubscriptionConfigStore.restore(groupId, previous) }
            throw e
        } finally {
            GroupUpdater.updating.remove(groupId)
        }
        GroupManager.postReload(groupId)
        GroupManager.postUpdate(groupId)
        return ids
    }

    internal fun nodeAddresses(groupId: Long): List<String> = SagerDatabase.proxyDao.getByGroup(groupId).flatMap {
        GroupHostMapping.entryAddresses(it.requireBean())
    }.distinct()

    internal fun draftHosts(source: String): Map<String, List<String>> = GroupHosts.fromDraft(source)

    internal data class RecoveredBaseline(val snapshotAtMs: Long, val revision: Long)

    /** Null leaves a field untouched; an empty override explicitly disables inheritance. */
    internal suspend fun save(
        groupId: Long, doh: String?, dohEnabled: Boolean?, hosts: String?, baseline: RecoveredBaseline? = null,
    ): Long? {
        if (doh == null && dohEnabled == null && hosts == null) return baseline?.revision
        val parsed = withContext(Dispatchers.IO) {
            validateDoh(doh)
            hosts?.let {
                try {
                    GroupHosts.parseHosts(it)
                } catch (_: IllegalArgumentException) {
                    throw InvalidHosts()
                }
            }
        }
        return update(groupId, runtimeState = { runtimeState(it, dns = doh != null || dohEnabled != null, hosts = hosts != null) }) { group ->
            fun revision() = RecoveredGroupConfig.revision(group, SagerDatabase.proxyDao.getByGroup(groupId))
            if (baseline != null) {
                RawUpdater.checkSnapshotRevision(groupId, SubscriptionConfigStore.read(groupId), baseline.snapshotAtMs)
                check(revision() == baseline.revision) { "The group profiles changed while this draft was open" }
            }
            if (doh != null) {
                group.dohOverride = doh.trim()
                if (doh.isBlank()) group.saveManualNodeDns("")
            }
            if (dohEnabled != null) group.dohEnabled = dohEnabled
            if (hosts != null && group.hostsOverride != hosts.trim()) {
                group.hostsOverride = hosts.trim()
                if (group.rewriteHosts) rewriteProfiles(group, checkNotNull(parsed))
            }
            // Hosts may have rewritten profile beans. Fingerprint those rows before releasing the transaction.
            baseline?.let { revision() }
        }
    }

    suspend fun saveDetectedDoh(groupId: Long, doh: String) {
        update(groupId, runtimeState = { runtimeState(it, dns = true, hosts = false) }) { group ->
            validateDoh(doh)
            group.dohOverride = doh.trim()
            group.dohEnabled = true
        }
    }

    internal fun validateDoh(doh: String?) {
        if (doh != null && GroupDnsPolicy.isYaml(doh)) {
            try {
                GroupDnsPolicy.parse(doh)
            } catch (_: IllegalArgumentException) {
                throw InvalidDns(doh.lineSequence().indexOfFirst { it.isNotBlank() } + 1)
            }
            return
        }
        doh?.lineSequence()?.forEachIndexed { index, line ->
            val endpoint = line.trim()
            if (endpoint.isEmpty()) return@forEachIndexed
            try {
                SingBoxDnsServerParser.parseGroupNodeDns(endpoint, "dns-group-validate")
            } catch (_: IllegalArgumentException) {
                throw InvalidDns(index + 1)
            }
        }
    }

    /** ⇆ persists the card representation, never the draft or resolver configuration. */
    suspend fun swapHosts(groupId: Long): Boolean = update(groupId, displayOnly = true) { group ->
        val enabled = !group.rewriteHosts
        val hosts = if (enabled) AndroidConfigBuildEnvironment.groupHosts(group) else emptyMap()
        require(!enabled || hosts.isNotEmpty())
        group.rewriteHosts = enabled
        rewriteProfiles(group, hosts)
        enabled
    }

    private fun rewriteProfiles(group: ProxyGroup, hosts: Map<String, List<String>>) {
        val changed = SagerDatabase.proxyDao.getByGroup(group.id).filter { entity ->
            val bean = entity.requireBean()
            val before = bean.serverAddress
            if (!GroupHostMapping.rewrite(bean, hosts, group.rewriteHosts)) return@filter false
            entity.putBean(bean)
            if (before != bean.serverAddress) clearEndpointCache(entity)
            true
        }
        if (changed.isNotEmpty()) SagerDatabase.proxyDao.updateProxy(changed)
    }

    private data class EffectiveDns(
        val rules: Map<String, List<String>>,
        val serverRules: Map<String, List<String>>,
        val servers: List<String>,
        val bootstrap: List<String>,
        val unscoped: List<String>,
        val requiresAdoption: Boolean,
    )

    /** Compare configured runtime inputs, not editor text or persisted display flags. */
    internal fun runtimeState(group: ProxyGroup, dns: Boolean, hosts: Boolean): Any {
        val environment = AndroidConfigBuildEnvironment
        val effectiveDns = if (!dns) null else {
            val policy = environment.scopedDoh(group)
            EffectiveDns(policy.rules, policy.serverRules, policy.servers, policy.bootstrap,
                environment.unscopedNodeDns(group, policy), group.requiresNodeDnsAdoption())
        }
        return effectiveDns to if (hosts) environment.groupHosts(group) else null
    }

    private suspend fun <T> update(
        groupId: Long,
        notify: Boolean = true,
        displayOnly: Boolean = false,
        runtimeState: ((ProxyGroup) -> Any)? = null,
        change: (ProxyGroup) -> T,
    ): T {
        val (group, result, runtimeChanged) = withContext(Dispatchers.IO) {
            check(GroupUpdater.updating.add(groupId)) { "Subscription update in progress" }
            try {
                SagerDatabase.instance.withTransaction {
                    val group = checkNotNull(SagerDatabase.groupDao.getById(groupId))
                    val before = runtimeState?.invoke(group)
                    val result = change(group)
                    val after = runtimeState?.invoke(group)
                    SagerDatabase.groupDao.updateGroup(group)
                    Triple(group, result, before != after)
                }
            } finally {
                GroupUpdater.updating.remove(groupId)
            }
        }
        if (notify) {
            if ((displayOnly || runtimeChanged) && DataStore.serviceState.connected && withContext(Dispatchers.IO) {
                    SagerDatabase.proxyDao.getById(DataStore.currentProfile)?.groupId == groupId
                }) io.nekohasekai.sagernet.ipinfo.QueryRouteChanges.changed()
            // A card-only change needs a profile refresh, not a second metadata rebind.
            GroupManager.postReload(groupId)
            if (!displayOnly) GroupManager.postUpdate(group)
            if (runtimeChanged && DataStore.serviceState.connected) {
                withContext(Dispatchers.Main.immediate) { SagerNet.reloadService() }
            }
        }
        return result
    }

    internal fun clearEndpointCache(entity: ProxyEntity) {
        entity.entryIp = ""
        entity.entryProvider = ""
        entity.exitIp = ""
        entity.exitProvider = ""
        entity.ipInfoUpdatedAt = 0L
    }
}
