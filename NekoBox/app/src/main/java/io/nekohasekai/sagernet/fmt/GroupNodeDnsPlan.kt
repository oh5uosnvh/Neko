package io.nekohasekai.sagernet.fmt

import io.nekohasekai.sagernet.group.GroupDnsPolicy
import io.nekohasekai.sagernet.group.GroupHosts
import moe.matsuri.nb4a.SingBoxDnsServerParser
import moe.matsuri.nb4a.SingBoxOptions.DNSRule_DefaultOptions
import moe.matsuri.nb4a.SingBoxOptions.DNSServerOptions

/** Tracks the isolated node resolvers used by one generated configuration. */
internal class GroupNodeDnsPlan(private val warn: (String) -> Unit = {}) {
    private class Resolver(
        val addresses: List<String>,
        val hosts: Map<String, List<String>>,
        val rules: Map<String, List<String>>,
        val serverRules: Map<String, List<String>>,
        val bootstrap: List<String>,
        val servers: List<DNSServerOptions>,
        val tag: String,
    )

    private val resolvers = LinkedHashMap<Long, Resolver>()
    private val domainGroups = LinkedHashMap<String, LinkedHashSet<Long>>()
    private val defaultDomains = LinkedHashSet<String>()

    val servers: List<DNSServerOptions>
        get() = resolvers.values.flatMap { it.servers }

    /**
     * Records a domain belonging to a node whose group uses default DNS (no group DNS).
     * If another active group binds the exact same domain to a private resolver, unscoped
     * TUN lookups for that domain will be rejected instead of leaking to the private DNS.
     */
    fun registerDefaultDomain(nodeAddress: String?) {
        nodeDomain(nodeAddress)?.let(defaultDomains::add)
    }

    /**
     * Keep the first valid endpoint as primary and the rest as ordered backups.
     * Both outbound dialers and exact TUN DNS rules use the same resolver tag.
     *
     * @param forExport When `true`, omits NekoPro's private `type: "fallback"` wrapper and emits
     * only the primary standard sing-box 1.14 DNS server so exported JSON runs on upstream sing-box.
     */
    fun bind(
        groupId: Long,
        addresses: List<String>,
        nodeAddress: String?,
        forExport: Boolean = false,
        hosts: Map<String, List<String>> = emptyMap(),
        policy: GroupDnsPolicy = GroupDnsPolicy.Empty,
    ): String {
        val effectiveHosts = if (forExport) emptyMap() else hosts.filterKeys(GroupHosts::isDnsPattern)
        if (forExport && addresses.isEmpty()) return "dns-direct"
        val resolver = resolvers.getOrPut(groupId) {
            val tag = "dns-group-$groupId"
            val endpoints = ArrayList<DNSServerOptions>()
            val validAddresses = linkedSetOf<String>()
            addresses.forEachIndexed { index, raw ->
                val address = raw.trim()
                if (address.isEmpty() || address in validAddresses) return@forEachIndexed
                val endpoint = try {
                    SingBoxDnsServerParser.parseGroupNodeDns(address, "$tag-${endpoints.size + 1}")
                } catch (_: IllegalArgumentException) {
                    warn("Skipping invalid group DNS endpoint #${index + 1} for group $groupId")
                    return@forEachIndexed
                }
                validAddresses.add(address)
                endpoints.add(endpoint)
            }
            require(endpoints.isNotEmpty() || hosts.isNotEmpty() || !policy.isEmpty) { "no valid group DNS endpoint" }
            val emittedServers = when {
                !forExport && !policy.isEmpty -> policyServers(tag, policy, effectiveHosts,
                    endpoints, fallback = "dns-direct", node = true)
                effectiveHosts.isNotEmpty() -> {
                    val upstreamTag = "$tag-upstream"
                    val upstreams = when (endpoints.size) {
                        0 -> emptyList()
                        1 -> listOf(endpoints.first().apply { this.tag = upstreamTag })
                        else -> endpoints + DNSServerOptions().apply {
                            type = "fallback"
                            this.tag = upstreamTag
                            servers = endpoints.map { it.tag }
                        }
                    }
                    upstreams + DNSServerOptions().apply {
                        type = "neko-policy"
                        this.tag = tag
                        _hack_config_map["fallback"] = listOf(if (endpoints.isEmpty()) "dns-direct" else upstreamTag)
                        _hack_config_map["hosts"] = effectiveHosts
                    }
                }
                endpoints.isEmpty() -> listOf(DNSServerOptions().apply {
                    type = "neko-policy"
                    this.tag = tag
                    _hack_config_map["fallback"] = listOf("dns-direct")
                })
                endpoints.size == 1 || forExport -> {
                    // Upstream sing-box 1.14 does not implement NekoPro's `type: "fallback"` transport;
                    // exported configs keep only the primary standard endpoint under the group tag.
                    listOf(endpoints.first().apply { this.tag = tag })
                }
                else -> {
                    endpoints + DNSServerOptions().apply {
                        type = "fallback"
                        this.tag = tag
                        servers = endpoints.map { it.tag }
                    }
                }
            }
            Resolver(validAddresses.toList().ifEmpty { policy.servers }, effectiveHosts, policy.rules,
                policy.serverRules, policy.bootstrap, emittedServers, tag)
        }
        val host = nodeDomain(nodeAddress)
        if (host != null) {
            // Node-only YAML rules must never leak into application/TUN DNS. The selected
            // group's ordinary policy and Hosts are routed separately by general().
            if (policy.isEmpty && (addresses.isNotEmpty() || effectiveHosts.isNotEmpty())) {
                domainGroups.getOrPut(host) { linkedSetOf() }.add(groupId)
            } else {
                defaultDomains.add(host)
            }
        }
        return resolver.tag
    }

    private fun nodeDomain(address: String?): String? = address?.takeUnless(GroupHosts::isIp)?.let {
        runCatching { GroupHosts.domain(it) }.getOrNull()
    }

    /** Only the selected group's ordinary policy and hosts can intercept application DNS. */
    fun general(
        policy: GroupDnsPolicy,
        hosts: Map<String, List<String>>,
        fallback: String,
    ): Pair<List<DNSServerOptions>, List<DNSRule_DefaultOptions>> {
        val dnsHosts = hosts.filterKeys(GroupHosts::isDnsPattern)
        val keys = (dnsHosts.keys + policy.rules.keys).distinct()
        if (keys.isEmpty()) return emptyList<DNSServerOptions>() to emptyList()
        val tag = "dns-group-hosts-general"
        return policyServers(tag, policy, dnsHosts, emptyList(), fallback, node = false) to listOf(
            DNSRule_DefaultOptions().apply {
                server = tag
                action = "route"
                domain_regex = keys.map { key ->
                    val prefix = when {
                        key.startsWith("+.") -> "(?:.+\\.)?"
                        key.startsWith("*.") -> "[^.]+\\."
                        key.startsWith(".") -> ".+\\."
                        else -> ""
                    }
                    val domain = key.removePrefix("+.").removePrefix("*.").removePrefix(".")
                    "(?i)^$prefix" + domain.replace(".", "\\.") + "\\.?$"
                }
            },
        )
    }

    private fun policyServers(
        tag: String,
        policy: GroupDnsPolicy,
        hosts: Map<String, List<String>>,
        explicit: List<DNSServerOptions>,
        fallback: String,
        node: Boolean,
    ): List<DNSServerOptions> = buildList {
        val tags = linkedMapOf<String, String>()
        fun endpoint(address: String, bootstrapTag: String): String = tags.getOrPut(address) {
            val endpointTag = "$tag-up-${tags.size + 1}"
            add(SingBoxDnsServerParser.parseGroupNodeDns(address, endpointTag).apply {
                if (domain_resolver != null) domain_resolver = bootstrapTag
            })
            endpointTag
        }
        val bootstrapTag = if (policy.bootstrap.isEmpty()) "dns-direct" else "$tag-bootstrap".also { bootstrap ->
            val resolvers = policy.bootstrap.map { endpoint(it, "dns-local") }
            add(DNSServerOptions().apply {
                type = "neko-policy"
                this.tag = bootstrap
                _hack_config_map["fallback"] = resolvers
            })
        }
        val fallbacks = when {
            explicit.isNotEmpty() && node -> {
                // Preserve the separately configured node DNS as fallback, below domain policies.
                addAll(explicit)
                explicit.map { it.tag }
            }
            node && policy.servers.isNotEmpty() -> policy.servers.map { endpoint(it, bootstrapTag) }
            else -> listOf(fallback)
        }
        fun rules(values: Map<String, List<String>>) = values.map { (pattern, addresses) ->
            mapOf("pattern" to pattern, "servers" to addresses.map { endpoint(it, bootstrapTag) })
        }
        val generalRules = rules(policy.rules)
        val nodeRules = if (node) rules(policy.serverRules) else emptyList()
        add(DNSServerOptions().apply {
            type = "neko-policy"
            this.tag = tag
            _hack_config_map["fallback"] = fallbacks
            if (hosts.isNotEmpty()) _hack_config_map["hosts"] = hosts
            if (generalRules.isNotEmpty()) _hack_config_map["rules"] = generalRules
            if (nodeRules.isNotEmpty()) _hack_config_map["server_rules"] = nodeRules
        })
    }

    /**
     * A socket's explicit resolver retains its group identity even across chain hops. For TUN
     * queries only the domain is visible. If active groups disagree on that exact domain
     * (either two different private resolvers, or a private resolver colliding with a default-DNS
     * group), refuse the unscoped query instead of routing it to an arbitrary resolver.
     */
    fun domainRules(): List<DNSRule_DefaultOptions> {
        val domainsByTag = LinkedHashMap<String?, MutableList<String>>()
        domainGroups.forEach { (domain, groups) ->
            val tag = if (domain in defaultDomains) {
                null
            } else {
                val choices = groups.map(resolvers::getValue).distinctBy {
                    listOf(it.addresses, it.hosts, it.rules, it.serverRules, it.bootstrap)
                }
                choices.singleOrNull()?.tag
            }
            domainsByTag.getOrPut(tag) { mutableListOf() }.add(domain)
        }
        return domainsByTag.map { (tag, domains) ->
            DNSRule_DefaultOptions().apply {
                domain = domains
                if (tag == null) {
                    action = "reject"
                } else {
                    action = "route"
                    server = tag
                }
            }
        }
    }
}
