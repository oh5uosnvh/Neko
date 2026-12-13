package io.nekohasekai.sagernet.fmt

import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.group.GroupDnsPolicy
import io.nekohasekai.sagernet.group.GroupHostMapping
import io.nekohasekai.sagernet.group.GroupHosts
import moe.matsuri.nb4a.SingBoxOptions.*
import moe.matsuri.nb4a.utils.JavaUtil.gson

/** DNS-only sing-box instance; the measured TCP socket still uses the physical network. */
internal class TcpEntryDnsConfig private constructor(
    private val groupId: Long,
    private val policy: GroupDnsPolicy,
    private val hosts: Map<String, List<String>>,
    val legacyResolvers: List<String>,
) {
    val resolverTag: String get() = "dns-group-$groupId"
    val hasScopedPolicy: Boolean get() = !policy.isEmpty

    fun dialTarget(host: String): String? = GroupHostMapping.textAliasTarget(host, hosts)

    fun forHost(host: String, mapped: Boolean = false): String? {
        if (GroupHosts.isIp(host)) return null
        val name = runCatching { GroupHosts.domain(host) }.getOrNull() ?: return null
        if (!mapped && !policy.matchesNode(name) && GroupHosts.bestHostMatch(hosts, name) == null) return null
        val plan = GroupNodeDnsPlan()
        plan.bind(groupId, legacyResolvers, name, hosts = hosts, policy = policy)
        return gson.toJson(MyOptions().apply {
            log = LogOptions().apply { level = "panic" }
            dns = DNSOptions().apply {
                // Preserve raw TCP's physical-network system DNS for bootstrap/default lookups.
                servers = mutableListOf(DNSServerOptions().apply { type = "local"; tag = "dns-direct" },
                    DNSServerOptions().apply { type = "local"; tag = "dns-local" })
                servers.addAll(plan.servers)
                final_ = resolverTag
            }
            outbounds = mutableListOf(Outbound().apply { type = "direct"; tag = "direct" })
        }.asMap())
    }

    companion object {
        fun load(group: ProxyGroup, environment: ConfigBuildEnvironment): TcpEntryDnsConfig {
            val policy = environment.scopedDoh(group)
            return TcpEntryDnsConfig(group.id, policy, environment.groupHosts(group),
                environment.unscopedNodeDns(group, policy))
        }
    }
}
