package io.nekohasekai.sagernet.fmt

import io.nekohasekai.sagernet.GroupType
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.database.RuleEntity
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.group.ClashDnsCandidates
import io.nekohasekai.sagernet.group.GroupDnsManagement
import io.nekohasekai.sagernet.group.GroupDnsPolicy
import io.nekohasekai.sagernet.group.GroupHosts
import io.nekohasekai.sagernet.group.GroupHostMapping
import moe.matsuri.nb4a.SingBoxOptionsUtil

/** Platform inputs only. Tests still execute the complete production ConfigBuilder and merges. */
interface ConfigBuildEnvironment {
    fun group(id: Long): ProxyGroup? = SagerDatabase.groupDao.getById(id)
    fun groupHosts(group: ProxyGroup): Map<String, List<String>> =
        io.nekohasekai.sagernet.group.GroupHostMapping.effective(group) {
            if (group.type == io.nekohasekai.sagernet.GroupType.SUBSCRIPTION)
                io.nekohasekai.sagernet.group.SubscriptionConfigStore.read(group.id)?.configurationText.orEmpty()
            else ""
        }
    fun groupNodeDns(group: ProxyGroup): List<String> = group.effectiveNodeDnsList()
    fun groupDohSource(group: ProxyGroup): String? = null
    fun importedGroupDohSource(group: ProxyGroup): String? = group.importedDnsYaml
    fun profiles(ids: List<Long>): List<ProxyEntity> = SagerDatabase.proxyDao.getEntities(ids)
    fun profile(id: Long): ProxyEntity? = SagerDatabase.proxyDao.getById(id)
    fun groupProfiles(id: Long): List<ProxyEntity> = SagerDatabase.proxyDao.getByGroup(id)
    fun allProfiles(): List<ProxyEntity> = SagerDatabase.proxyDao.getAll()
    fun rules(): List<RuleEntity> = SagerDatabase.rulesDao.enabledRules()
    fun packageUid(name: String): Int? {
        io.nekohasekai.sagernet.utils.PackageCache.awaitLoadSync()
        return io.nekohasekai.sagernet.utils.PackageCache[name]
    }
    fun domainStrategy(tag: String): String = SingBoxOptionsUtil.domainStrategy(tag)
    val routeMode get() = DataStore.routeMode
    val serviceMode get() = DataStore.serviceMode
    val allowAccess get() = DataStore.allowAccess
    val remoteDns get() = DataStore.remoteDns
    val directDns get() = DataStore.directDns
    val enableDnsRouting get() = DataStore.enableDnsRouting
    val enableFakeDns get() = DataStore.enableFakeDns
    val trafficSniffing get() = DataStore.trafficSniffing
    val ipv6Mode get() = DataStore.ipv6Mode
    val enableClashAPI: Boolean get() = DataStore.enableClashAPI
    val enableGlobalHotSwitch: Boolean get() = DataStore.enableGlobalHotSwitch
    val enableCacheFile get() = DataStore.enableCacheFile
    val dashboardPanel get() = DataStore.dashboardPanel
    val logLevel get() = DataStore.logLevel
    val tunImplementation get() = DataStore.tunImplementation
    val mtu get() = DataStore.mtu
    val mixedPort get() = DataStore.mixedPort
    val resolveDestination get() = DataStore.resolveDestination
    val bypassLanInCore get() = DataStore.bypassLanInCore
    val globalCustomConfig get() = DataStore.globalCustomConfig
    val globalAllowInsecure get() = DataStore.globalAllowInsecure
}

/** Optional cache for callers that build multiple boxes against the same group inputs. */
internal interface ScopedDohBuildEnvironment {
    fun resolvedScopedDoh(group: ProxyGroup): GroupDnsPolicy
}

internal fun ConfigBuildEnvironment.scopedDoh(group: ProxyGroup): GroupDnsPolicy =
    if (this is ScopedDohBuildEnvironment) resolvedScopedDoh(group) else group.effectiveDohPolicy {
        if (group.manualNodeDns() != null) return@effectiveDohPolicy GroupDnsPolicy.Empty
        if (group.dohOverride != null) return@effectiveDohPolicy group.effectiveDohPolicy()
        if (group.type != GroupType.BASIC && (group.type != GroupType.SUBSCRIPTION ||
            group.subscription?.autoAdoptNodeDns != true)) return@effectiveDohPolicy GroupDnsPolicy.Empty
        val stored = importedGroupDohSource(group)
        val source = if (stored == null) groupDohSource(group) ?: return@effectiveDohPolicy GroupDnsPolicy.Empty else null
        val nodes = groupProfiles(group.id).flatMap { GroupHostMapping.entryAddresses(it.requireBean()) }
        val profile = if (stored != null) {
            io.nekohasekai.sagernet.group.GroupYamlSidebands.stored(stored, null).dnsProjection(nodes)
        } else {
            ClashDnsCandidates.parse(checkNotNull(source), nodes, allowCachedFragment = group.type == GroupType.SUBSCRIPTION)
        }
        val privatePolicy = profile?.let { candidate ->
            candidate.privateCandidates()?.privatePolicy ?: GroupDnsPolicy.Empty
        } ?: GroupDnsPolicy.Empty
        val proxyServers = if (group.type == GroupType.SUBSCRIPTION) profile?.proxyAuto.orEmpty() else emptyList()
        GroupDnsPolicy(privatePolicy.rules, privatePolicy.serverRules, proxyServers, privatePolicy.bootstrap)
    }

internal fun ConfigBuildEnvironment.unscopedNodeDns(group: ProxyGroup, policy: GroupDnsPolicy): List<String> =
    // An imported policy/adopted list is never a default resolver for another hostname.
    if ((!policy.isEmpty || importedGroupDohSource(group) != null) && group.dohOverride == null && group.manualNodeDns() == null) emptyList()
    else groupNodeDns(group)

internal object AndroidConfigBuildEnvironment : ConfigBuildEnvironment {
    override fun groupHosts(group: ProxyGroup): Map<String, List<String>> {
        val hosts = GroupDnsManagement.effectiveHosts(group, io.nekohasekai.sagernet.group.SubscriptionConfigStore.read(group.id))
        // Imported basic-group Hosts are node-local; preserve subscription application Hosts
        // and explicitly edited Hosts with their existing scope.
        return if (group.type == GroupType.BASIC && group.hostsOverride == null && hosts.isNotEmpty()) {
            GroupHosts.nodeRelevantHosts(hosts, GroupDnsManagement.nodeAddresses(group.id))
        } else hosts
    }

    override fun groupDohSource(group: ProxyGroup): String? =
        io.nekohasekai.sagernet.group.SubscriptionConfigStore.read(group.id)?.configurationText

    override fun rules(): List<RuleEntity> =
        SagerDatabase.rulesDao.enabledRules()
}
