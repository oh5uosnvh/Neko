package io.nekohasekai.sagernet.fmt

import android.widget.Toast
import io.nekohasekai.sagernet.*
import io.nekohasekai.sagernet.bg.VpnService
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.database.ProxyEntity.Companion.TYPE_CONFIG
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.fmt.ConfigBuildResult.IndexEntity
import io.nekohasekai.sagernet.fmt.hysteria.HysteriaBean
import io.nekohasekai.sagernet.fmt.hysteria.buildSingBoxOutboundHysteriaBean
import io.nekohasekai.sagernet.fmt.internal.ChainBean
import io.nekohasekai.sagernet.fmt.shadowsocks.ShadowsocksBean
import io.nekohasekai.sagernet.fmt.shadowsocks.buildSingBoxOutboundShadowsocksBean
import io.nekohasekai.sagernet.fmt.socks.SOCKSBean
import io.nekohasekai.sagernet.fmt.socks.buildSingBoxOutboundSocksBean
import io.nekohasekai.sagernet.fmt.ssh.SSHBean
import io.nekohasekai.sagernet.fmt.ssh.buildSingBoxOutboundSSHBean
import io.nekohasekai.sagernet.fmt.tuic.TuicBean
import io.nekohasekai.sagernet.fmt.tuic.buildSingBoxOutboundTuicBean
import io.nekohasekai.sagernet.fmt.juicity.JuicityBean
import io.nekohasekai.sagernet.fmt.juicity.buildSingBoxOutboundJuicityBean
import io.nekohasekai.sagernet.fmt.masque.MASQUEBean
import io.nekohasekai.sagernet.fmt.masque.buildSingBoxOutboundMasqueBean
import io.nekohasekai.sagernet.fmt.mieru.MieruBean
import io.nekohasekai.sagernet.fmt.mieru.buildSingBoxOutboundMieruBean
import io.nekohasekai.sagernet.fmt.v2ray.StandardV2RayBean
import io.nekohasekai.sagernet.fmt.v2ray.buildSingBoxOutboundStandardV2RayBean
import io.nekohasekai.sagernet.fmt.wireguard.WireGuardBean
import io.nekohasekai.sagernet.fmt.wireguard.buildSingBoxEndpointWireGuardBean
import io.nekohasekai.sagernet.group.GroupDnsPolicy
import io.nekohasekai.sagernet.group.GroupHostMapping
import io.nekohasekai.sagernet.ktx.Logs
import io.nekohasekai.sagernet.ktx.app
import io.nekohasekai.sagernet.ktx.isIpAddress
import io.nekohasekai.sagernet.ktx.mkPort
import io.nekohasekai.sagernet.ktx.runOnMainDispatcher
import io.nekohasekai.sagernet.security.ClashApiSecret
import moe.matsuri.nb4a.*
import moe.matsuri.nb4a.SingBoxOptions.*
import moe.matsuri.nb4a.plugin.Plugins
import moe.matsuri.nb4a.proxy.anytls.AnyTLSBean
import io.nekohasekai.sagernet.fmt.shadowsocksr.ShadowsocksRBean
import io.nekohasekai.sagernet.fmt.shadowsocksr.buildSingBoxOutboundShadowsocksRBean
import moe.matsuri.nb4a.proxy.anytls.buildSingBoxOutboundAnyTLSBean
import moe.matsuri.nb4a.proxy.xhttp.XhttpBean
import moe.matsuri.nb4a.proxy.xhttp.buildSingBoxOutboundXhttpBean
import moe.matsuri.nb4a.proxy.config.ConfigBean
import moe.matsuri.nb4a.proxy.shadowtls.ShadowTLSBean
import moe.matsuri.nb4a.proxy.shadowtls.buildSingBoxOutboundShadowTLSBean
import moe.matsuri.nb4a.utils.JavaUtil.gson
import moe.matsuri.nb4a.utils.Util
import moe.matsuri.nb4a.utils.listByLineOrComma
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

const val TAG_MIXED = "mixed-in"

const val TAG_PROXY = "proxy"
const val TAG_DIRECT = "direct"
const val TAG_BYPASS = "bypass"
const val TAG_BLOCK = "block"

const val LOCALHOST = "127.0.0.1"

class ConfigBuildResult(
    var config: String,
    var externalIndex: List<IndexEntity>,
    var mainEntId: Long,
    var trafficMap: Map<String, List<ProxyEntity>>,
    var profileTagMap: Map<Long, String>,
    val selectorGroupId: Long,
    val preserveConnectionsOnSelectorSwitch: Boolean = false,
) {
    data class IndexEntity(var chain: LinkedHashMap<Int, ProxyEntity>)
}

private class MissingShadowsocksPassword(profileId: Long, chainId: Long) :
    IllegalArgumentException("Shadowsocks profile $profileId: missing password (chain profile $chainId)")

fun buildConfig(
    proxy: ProxyEntity, forTest: Boolean = false, forExport: Boolean = false,
    environment: ConfigBuildEnvironment = AndroidConfigBuildEnvironment,
    serviceMode: String? = null,
): ConfigBuildResult {

    proxy.normalizeLegacyProtocol()
    if (proxy.type == TYPE_CONFIG) {
        val bean = proxy.requireBean() as ConfigBean
        if (bean.type == 0) {
            return ConfigBuildResult(
                moe.matsuri.nb4a.proxy.config.ProtocolAliases.normalizeJson(bean.config!!),
                listOf(),
                proxy.id, //
                mapOf(TAG_PROXY to listOf(proxy)), //
                mapOf(proxy.id to TAG_PROXY), //
                -1L
            )
        }
    }

    if (proxy.requireBean() is ConfigBean) {
        (proxy.requireBean() as ConfigBean).refreshOutboundAddress()
    }

    val trafficMap = HashMap<String, List<ProxyEntity>>()
    val tagMap = HashMap<Long, String>()
    // Hidden front hops can be shared, but never with a selectable/rule-pinned entry.
    // A front with mux enabled is not interchangeable with one whose chain already applied mux.
    val sharedFrontTags = HashMap<Pair<Long, Boolean>, String>()
    val groupNodeDnsPlan = GroupNodeDnsPlan(Logs::w)
    val groupHostsCache = HashMap<Long, Map<String, List<String>>>()
    val groupDnsCache = HashMap<Long, List<String>>()
    val groupDohCache = HashMap<Long, GroupDnsPolicy>()
    fun effectiveGroupDoh(group: ProxyGroup): GroupDnsPolicy = if (forExport) GroupDnsPolicy.Empty else
        groupDohCache.getOrPut(group.id) { environment.scopedDoh(group) }
    val outboundTags = hashSetOf(TAG_PROXY, TAG_DIRECT, TAG_BYPASS, TAG_BLOCK)
    val group = environment.group(proxy.groupId)

    fun uniqueOutboundTag(base: String): String {
        var tag = base
        var suffix = 0
        while (!outboundTags.add(tag)) tag = "$base-${++suffix}"
        return tag
    }

    fun ProxyEntity.resolveChain(): List<ProxyEntity> {
        val thisGroup = environment.group(groupId)
        val hops = mutableListOf<ProxyEntity>()
        val path = linkedSetOf<Long>()

        // Work in exit-to-front order throughout. Reverse the children, not their
        // flattened leaves, so a nested chain keeps its own dial order.
        fun expand(profile: ProxyEntity) {
            check(path.add(profile.id)) { "Proxy chain cycle: ${(path.toList() + profile.id).joinToString(" -> ")}" }
            try {
                when (val bean = profile.requireBean()) {
                    is ChainBean -> {
                        val ids = bean.proxies.orEmpty()
                        check(ids.isNotEmpty()) { "Empty proxy chain at profile ${profile.id}" }
                        val members = environment.profiles(ids).associateBy { it.id }
                        for (memberId in ids.asReversed()) {
                            check(!path.contains(memberId)) {
                                "Proxy chain cycle: ${(path.toList() + memberId).joinToString(" -> ")}"
                            }
                            expand(checkNotNull(members[memberId]) { "Missing proxy chain member $memberId in profile ${profile.id}" })
                        }
                    }
                    is ConfigBean -> {
                        check(bean.type != 0) { "Full configuration profile ${profile.id} cannot be a proxy chain hop" }
                        hops += profile
                    }
                    else -> hops += profile
                }
            } finally {
                path.remove(profile.id)
            }
        }

        fun expandGroupHop(hopId: Long?) {
            if (hopId == null || hopId <= 0 || hopId == id) return
            path.add(id)
            try {
                expand(checkNotNull(environment.profile(hopId)) { "Missing group chain hop $hopId for profile $id" })
            } finally {
                path.remove(id)
            }
        }

        expandGroupHop(thisGroup?.landingProxy)
        expand(this)
        expandGroupHop(thisGroup?.frontProxy)
        // Validate the complete chain before buildChain mutates the generated config.
        // A broken optional selector member must not leave half-built outbounds behind.
        if (!forExport) hops.forEach { hop ->
            val bean = hop.requireBean()
            if (bean is ShadowsocksBean && bean.method != "none" && bean.password.isNullOrEmpty()) {
                throw MissingShadowsocksPassword(hop.id, id)
            }
        }
        return hops
    }

    val isGlobalMode = environment.routeMode == 1
    val extraRules = if (forTest || isGlobalMode) listOf() else
        environment.rules().flatMap { it.compiledAlternatives() }
    val extraProxies =
        if (forTest) mapOf() else environment.profiles(extraRules.mapNotNull { rule ->
            rule.outbound.takeIf { it > 0 && it != proxy.id }
        }.toHashSet().toList()).associateBy { it.id }
    val preserveSelectorConnections = !forTest && !forExport && proxy.type != TYPE_CONFIG &&
        group?.id == proxy.groupId && environment.enableGlobalHotSwitch
    val buildSelector = !forTest && !forExport && group?.id == proxy.groupId &&
        (group.isSelector || preserveSelectorConnections)
    val userDNSRuleList = mutableListOf<DNSRule_DefaultOptions>()
    val domainListDNSDirectForce = mutableListOf<String>()
    val bypassDNSBeans = hashSetOf<AbstractBean>()
    val isVPN = (serviceMode ?: environment.serviceMode) == Key.MODE_VPN
    val bind = if (!forTest && environment.allowAccess) "0.0.0.0" else LOCALHOST
    val directDnsSettings = group?.directDnsOverride?.takeUnless { forExport || it.isBlank() } ?: environment.directDns
    val directDNS = directDnsSettings.split('\n', ',')
        .mapNotNull { dns -> dns.trim().takeIf { it.isNotBlank() && !it.startsWith("#") } }
    val enableDnsRouting = environment.enableDnsRouting
    val useFakeDns = environment.enableFakeDns && !forTest
    // rev24 supports destination replacement on public inbound options, not on a
    // sniff route action. Do not move this onto internal plugin mapping inbounds.
    val sniffOverride = environment.trafficSniffing == 2
    val sniffRule = !forTest && environment.trafficSniffing > 0 && !sniffOverride
    val externalIndexMap = ArrayList<IndexEntity>()
    val ipv6Mode = if (forTest) IPv6Mode.ENABLE else environment.ipv6Mode

    fun genDomainStrategy(noAsIs: Boolean): String {
        return when {
            !noAsIs -> ""
            ipv6Mode == IPv6Mode.DISABLE -> "ipv4_only"
            ipv6Mode == IPv6Mode.PREFER -> "prefer_ipv6"
            ipv6Mode == IPv6Mode.ONLY -> "ipv6_only"
            else -> "prefer_ipv4"
        }
    }

    return MyOptions().apply {
        val enableClashApi = environment.enableClashAPI && !forExport
        val needCacheFile = !forExport && (environment.enableCacheFile || useFakeDns)
        if (!forTest && (enableClashApi || needCacheFile)) experimental = ExperimentalOptions().apply {
            if (enableClashApi) clash_api = ClashAPIOptions().apply {
                external_controller = "127.0.0.1:9090"
                secret = ClashApiSecret.value
                val uiDirName = if (environment.dashboardPanel == "yacd") "yacd" else "metacubexd"
                external_ui = java.io.File(SagerNet.application.filesDir, uiDirName).absolutePath
                access_control_allow_private_network = true
            }
            if (needCacheFile) cache_file = CacheFile().apply {
                enabled = true
                store_fakeip = useFakeDns
                path = "cache.db"
                // WHY: Keying cache_id by groupId preserves 198.18.0.0/15 FakeIP -> domain records
                // when switching between standalone profiles in the same group while isolating groups.
                cache_id = "group-${if (buildSelector) group!!.id else proxy.groupId}"
            }
        }

        log = LogOptions().apply {
            level = when (environment.logLevel) {
                0 -> "panic"
                1 -> "warn"
                2 -> "info"
                3 -> "debug"
                4 -> "trace"
                else -> "warn"
            }
        }

        dns = DNSOptions().apply {
            servers = mutableListOf()
            rules = mutableListOf()
        }

        fun autoDnsDomainStrategy(s: String): String? {
            if (s.isNotEmpty()) {
                return s
            }
            return when (ipv6Mode) {
                IPv6Mode.DISABLE -> "ipv4_only"
                IPv6Mode.ENABLE -> "prefer_ipv4"
                IPv6Mode.PREFER -> "prefer_ipv6"
                IPv6Mode.ONLY -> "ipv6_only"
                else -> null
            }
        }

        inbounds = mutableListOf()

        if (!forTest) {
            if (isVPN) inbounds.add(Inbound_TunOptions().apply {
                type = "tun"
                tag = "tun-in"
                if (sniffOverride) {
                    sniff = true
                    sniff_override_destination = true
                }
                stack = when (environment.tunImplementation) {
                    TunImplementation.GVISOR -> "gvisor"
                    TunImplementation.SYSTEM -> "system"
                    else -> "mixed"
                }
                mtu = environment.mtu
                when (ipv6Mode) {
                    IPv6Mode.DISABLE -> {
                        address = listOf(VpnService.PRIVATE_VLAN4_CLIENT + "/28")
                    }

                    IPv6Mode.ONLY -> {
                        address = listOf(VpnService.PRIVATE_VLAN6_CLIENT + "/126")
                    }

                    else -> {
                        address = listOf(
                            VpnService.PRIVATE_VLAN4_CLIENT + "/28",
                            VpnService.PRIVATE_VLAN6_CLIENT + "/126"
                        )
                    }
                }
            })
            inbounds.add(Inbound_MixedOptions().apply {
                type = "mixed"
                tag = TAG_MIXED
                if (sniffOverride) {
                    sniff = true
                    sniff_override_destination = true
                }
                listen = bind
                listen_port = environment.mixedPort
            })
        }

        outbounds = mutableListOf()

        // init routing object
        route = RouteOptions().apply {
            auto_detect_interface = true
            default_domain_resolver = "dns-direct"
            // WireGuard is an endpoint since 1.13; without route.final the
            // default outbound falls back to the first *outbound* (direct),
            // so a WireGuard-only profile would leak all traffic direct.
            // "proxy" resolves both to the selector/exit outbound and to a
            // WireGuard endpoint tagged "proxy" (OutboundManager checks the
            // endpoint manager for the final tag at start).
            final_ = TAG_PROXY
            rules = mutableListOf()
            rule_set = mutableListOf()
        }

        if (sniffRule) {
            route.rules.add(Rule_DefaultOptions().apply {
                // Preserve the legacy inbound scope. Internal mapping
                // inbounds carry proxy handshakes and must not be sniffed.
                inbound = listOf("tun-in", TAG_MIXED)
                action = "sniff"
            })
        }
        if (environment.resolveDestination) {
            route.rules.add(Rule_DefaultOptions().apply {
                inbound = listOf("tun-in", TAG_MIXED)
                action = "resolve"
                strategy = genDomainStrategy(true)
            })
        }

        // Internal plugin traffic must match these routes before public DNS hijacking
        // (a proxy server may itself listen on port 53) or any user/LAN rules.
        val chainMappingRules = mutableListOf<Rule_DefaultOptions>()
        val chainListenPorts = inbounds.filterIsInstance<Inbound_MixedOptions>().mapNotNull { it.listen_port }.toHashSet()
        fun nextChainPort(): Int {
            while (true) {
                val port = mkPort()
                if (chainListenPorts.add(port)) return port
            }
        }

        // returns outbound tag
        fun buildChain(
            chainId: Long,
            entity: ProxyEntity,
            profileList: List<ProxyEntity> = entity.resolveChain(),
        ): String {
            if (profileList.isEmpty()) {
                throw IllegalStateException("Empty proxy chain for ${entity.displayName()}")
            }
            val chainTrafficProfiles = (listOf(entity) + profileList).distinctBy { it.id }

            var currentOutbound: SingBoxOption
            lateinit var pastOutbound: SingBoxOption
            var pastInboundTag: String? = null
            var pastEntity: ProxyEntity? = null
            val externalChainMap = LinkedHashMap<Int, ProxyEntity>()
            externalIndexMap.add(IndexEntity(externalChainMap))

            var chainTagOut = ""
            val chainTag = "c-$chainId"
            var muxApplied = false

            val defaultServerDomainStrategy = environment.domainStrategy("server")
            val nonDialerCustomTypes = setOf("selector", "urltest", "block", "direct", "dns")

            profileList.forEachIndexed { index, proxyEntity ->
                val entityGroup = environment.group(proxyEntity.groupId)
                // Export stored endpoints, not the group's private runtime Hosts table.
                val groupHosts = if (forExport || entityGroup == null) emptyMap() else
                    groupHostsCache.getOrPut(entityGroup.id) { environment.groupHosts(entityGroup) }
                val sourceBean = proxyEntity.requireBean()
                val external = proxyEntity.needExternal()
                // ⇆ only changes the persisted card. Build from the logical protocol settings;
                // the runtime dial target is chosen independently of address persistence.
                val logicalBean = if (forExport) GroupHostMapping.forPublicExport(sourceBean) else GroupHostMapping.forBuild(sourceBean)
                val bean = if (external && logicalBean === sourceBean) sourceBean.clone() else logicalBean
                if (bean is ConfigBean) bean.refreshOutboundAddress()

                val isFront = index == profileList.lastIndex
                val frontKey = if (isFront && index != 0 && !external) proxyEntity.id to muxApplied else null
                val sharedFrontTag = frontKey?.let(sharedFrontTags::get)
                val tagOut = when {
                    index == 0 && chainId == 0L -> TAG_PROXY
                    index == 0 && buildSelector -> uniqueOutboundTag(entity.displayName())
                    sharedFrontTag != null -> sharedFrontTag
                    frontKey != null -> uniqueOutboundTag("g-${proxyEntity.id}")
                    else -> uniqueOutboundTag("$chainTag-$index-${proxyEntity.id}")
                }

                val groupDoh = entityGroup?.let(::effectiveGroupDoh) ?: GroupDnsPolicy.Empty
                val groupNodeDnsList = entityGroup?.let {
                    groupDnsCache.getOrPut(it.id) { environment.unscopedNodeDns(it, groupDoh) }
                }.orEmpty()
                val entryHosts = GroupHostMapping.entryAddresses(bean)
                val hasGroupResolver = groupNodeDnsList.isNotEmpty() || groupHosts.isNotEmpty() ||
                    entryHosts.any(groupDoh::matchesNode)
                val entryHost = entryHosts.firstOrNull().orEmpty()
                val entryDomainHosts = entryHosts.filter { !SingBoxDnsServerParser.isIpLiteral(it) }
                val entryIsDomain = entryDomainHosts.isNotEmpty()
                val textAliasTarget = GroupHostMapping.textAliasTarget(entryHost, groupHosts)
                if (entryIsDomain && !hasGroupResolver) {
                    entryDomainHosts.forEach(groupNodeDnsPlan::registerDefaultDomain)
                    if (entityGroup?.requiresNodeDnsAdoption() == true) {
                        // 逻辑修正（2026-11-21）：不再硬性中止构建。自动采纳开启但订阅源从不提供
                        // dns.proxy-server-nameserver 时（如纯节点订阅），回退 default_domain_resolver=dns-direct
                        // 拨号，由 GroupSettings 的状态行和刷新提示引导手填。
                        Logs.w("Group '${entityGroup.displayName()}' has auto-adopt node DNS enabled but no resolver; falling back to the default resolver for ${bean.displayName()}")
                    }
                }

                if (isFront && !hasGroupResolver) bypassDNSBeans += bean

                if (index == 0) {
                    chainTagOut = tagOut
                } else if (pastEntity!!.needExternal()) {
                    val mappingTag = checkNotNull(pastInboundTag) {
                        "External proxy profile ${pastEntity!!.id} cannot dial through another chain hop"
                    }
                    chainMappingRules.add(Rule_DefaultOptions().apply {
                        inbound = listOf(mappingTag)
                        outbound = tagOut
                    })
                } else {
                    val transform = pastOutbound.transformSerializedMap
                    pastOutbound.transformSerializedMap = java.util.function.Consumer { serialized ->
                        transform?.accept(serialized)
                        val type = serialized["type"] as? String
                        check(type?.lowercase() !in nonDialerCustomTypes) {
                            "Outbound type $type cannot dial through another chain hop"
                        }
                        // A per-outbound custom merge must not replace the chain's edge.
                        serialized["detour"] = tagOut
                    }
                }

                if (sharedFrontTag != null) return@forEachIndexed
                if (frontKey != null) sharedFrontTags[frontKey] = tagOut
                pastInboundTag = null

                check(!external || isFront || bean.canMapping()) {
                    "External proxy profile ${proxyEntity.id} cannot dial through another chain hop"
                }

                val pluginPort = if (external) nextChainPort() else null
                if (pluginPort != null) {
                    externalChainMap[pluginPort] = proxyEntity.copy().putBean(bean)
                    currentOutbound = Outbound_SocksOptions().apply {
                        type = "socks"
                        server = LOCALHOST
                        server_port = pluginPort
                    }
                } else {
                    // internal outbound

                    currentOutbound = when (bean) {
                        is XhttpBean -> buildSingBoxOutboundXhttpBean(bean)
                        is ConfigBean -> CustomSingBoxOption(bean.config)

                        is ShadowTLSBean -> // before StandardV2RayBean
                            buildSingBoxOutboundShadowTLSBean(bean)

                        is StandardV2RayBean -> // http/trojan/vmess/vless
                            buildSingBoxOutboundStandardV2RayBean(bean, environment.globalAllowInsecure)

                        is HysteriaBean ->
                            buildSingBoxOutboundHysteriaBean(bean)

                        is TuicBean ->
                            buildSingBoxOutboundTuicBean(bean)

                        is JuicityBean ->
                            buildSingBoxOutboundJuicityBean(bean)

                        is MASQUEBean ->
                            buildSingBoxOutboundMasqueBean(bean)

                        is MieruBean ->
                            buildSingBoxOutboundMieruBean(bean)

                        is SOCKSBean ->
                            buildSingBoxOutboundSocksBean(bean)

                        is ShadowsocksRBean -> buildSingBoxOutboundShadowsocksRBean(bean)

                        is ShadowsocksBean ->
                            buildSingBoxOutboundShadowsocksBean(bean)

                        is WireGuardBean -> // sing-box 1.13+: WireGuard is an endpoint
                            buildSingBoxEndpointWireGuardBean(bean)

                        is SSHBean ->
                            buildSingBoxOutboundSSHBean(bean)

                        is AnyTLSBean ->
                            buildSingBoxOutboundAnyTLSBean(bean)

                        is moe.matsuri.nb4a.proxy.snell.SnellBean ->
                            moe.matsuri.nb4a.proxy.snell.buildSingBoxOutboundSnellBean(bean)

                        else -> throw IllegalStateException("can't reach")
                    }

                    // internal mux
                    if (!muxApplied) {
                        val muxObj = proxyEntity.singMux()
                        if (muxObj != null && muxObj.enabled) {
                            muxApplied = true
                            currentOutbound._hack_config_map["multiplex"] = muxObj.asMap()
                        }
                    }
                }

                if (external && textAliasTarget != null) {
                    // Keep an encodable logical identity for plugins; a free-text alias is
                    // not an implicit TLS/HTTP name. Explicit plugin credentials are untouched.
                    bean.serverAddress = GroupHostMapping.dnsIdentity(entryHost) ?: textAliasTarget
                }
                val customBasicMap = (currentOutbound as? CustomSingBoxOption)?.getBasicMap()
                val customType = (customBasicMap?.get("type") as? String)?.lowercase()
                val isNonDialerCustom = customType != null && customType in nonDialerCustomTypes
                val hasExplicitCustomDomainResolver = customBasicMap?.containsKey("domain_resolver") == true

                // internal & external
                currentOutbound.apply {
                    // udp over tcp (type-safe check, zero reflection)
                    if ((bean as? io.nekohasekai.sagernet.fmt.UdpOverTcpConfigurable)?.sUoT == true) {
                        _hack_config_map["udp_over_tcp"] = true
                    }

                    // Omit domain_strategy on non-dialer custom outbounds (selector/urltest/block/direct/dns)
                    // and when blank to avoid sing-box 1.14 unknown/deprecated field rejections.
                    if (!isNonDialerCustom && !forTest && defaultServerDomainStrategy.isNotEmpty()) {
                        _hack_config_map["domain_strategy"] = defaultServerDomainStrategy
                    }

                    // Use the same group resolver for native, bridged, and test dialers.
                    // A pinned export address no longer needs the resolver or its private URL.
                    if (hasGroupResolver && !external &&
                        !isNonDialerCustom && !hasExplicitCustomDomainResolver && (!forExport || entryIsDomain)
                    ) {
                        val boundTag = try {
                            val primaryTag = groupNodeDnsPlan.bind(
                                proxyEntity.groupId,
                                groupNodeDnsList,
                                entryDomainHosts.firstOrNull() ?: entryHost,
                                forExport = forExport,
                                hosts = groupHosts,
                                policy = groupDoh,
                            )
                            entryDomainHosts.drop(1).forEach { extraHost ->
                                groupNodeDnsPlan.bind(
                                    proxyEntity.groupId,
                                    groupNodeDnsList,
                                    extraHost,
                                    forExport = forExport,
                                    hosts = groupHosts,
                                    policy = groupDoh,
                                )
                            }
                            primaryTag
                        } catch (_: IllegalArgumentException) {
                            throw IllegalArgumentException(app.getString(R.string.group_node_dns_invalid))
                        }
                        _hack_config_map["domain_resolver"] = boundTag
                    }

                    _hack_config_map["tag"] = tagOut

                    _hack_custom_config = bean.customOutboundJson
                }

                // External proxy need a dokodemo-door inbound to forward the traffic
                // For external proxy software, their traffic must goes to v2ray-core to use protected fd.
                if (external) {
                    bean.finalAddress = textAliasTarget ?: GroupHostMapping.dialAddress(entryHost, groupHosts) ?: bean.serverAddress
                    bean.finalPort = bean.serverPort!!
                }
                val externalGroupResolverTag = if (external && hasGroupResolver && (!forExport || entryIsDomain)) {
                    try {
                        // Bind external plugin's entry domain into the group DNS plan so both
                        // mapped direct outbounds and unmapped TUN lookups use the group resolver.
                        groupNodeDnsPlan.bind(
                            proxyEntity.groupId,
                            groupNodeDnsList,
                            entryDomainHosts.firstOrNull() ?: entryHost,
                            forExport = forExport,
                            hosts = groupHosts,
                            policy = groupDoh,
                        )
                    } catch (_: IllegalArgumentException) {
                        throw IllegalArgumentException(app.getString(R.string.group_node_dns_invalid))
                    }
                } else {
                    null
                }
                if (bean.canMapping() && external) {
                    // Only the physical front may use a plugin's protected direct dial.
                    var needsMapping = true
                    if (isFront) {
                        val pluginId = when (bean) {
                            is HysteriaBean -> if (bean.protocolVersion == 1) "hysteria-plugin" else "hysteria2-plugin"
                            else -> ""
                        }
                        if (Plugins.isUsingMatsuriExe(pluginId)) {
                            needsMapping = false
                        } else if (Plugins.getPluginExternal(pluginId) != null) {
                            throw Exception("You are using an unsupported $pluginId, please download the correct plugin.")
                        }
                    }
                    if (needsMapping) {
                        val mappingPort = nextChainPort()
                        bean.finalAddress = LOCALHOST
                        bean.finalPort = mappingPort
                        val mappingTag = "$chainTag-mapping-$index-${proxyEntity.id}"
                        pastInboundTag = mappingTag

                        inbounds.add(Inbound_DirectOptions().apply {
                            type = "direct"
                            listen = LOCALHOST
                            listen_port = mappingPort
                            tag = mappingTag
                            override_address = textAliasTarget ?: bean.serverAddress
                            override_port = bean.serverPort
                        })
                        // Resolve before handing the plugin destination to direct or to the
                        // next chain hop. Otherwise that hop can resolve the alias elsewhere.
                        if (externalGroupResolverTag != null && entryIsDomain &&
                            (textAliasTarget == null || !SingBoxDnsServerParser.isIpLiteral(textAliasTarget))
                        ) {
                            chainMappingRules.add(Rule_DefaultOptions().apply {
                                inbound = listOf(mappingTag)
                                action = "resolve"
                                _hack_config_map["server"] = externalGroupResolverTag
                            })
                        }
                        if (isFront) {
                            chainMappingRules.add(Rule_DefaultOptions().apply {
                                inbound = listOf(mappingTag)
                                outbound = TAG_DIRECT
                            })
                        }
                    }
                }

                val isEndpoint = !external && (currentOutbound is Endpoint || customType == "wireguard")
                currentOutbound.transformSerializedMap = java.util.function.Consumer {
                    if (!external && !isNonDialerCustom && groupHosts.isNotEmpty()) {
                        applyTextAliasDialTargets(it, groupHosts, isEndpoint)
                    }
                    // Selector, route and detour references must survive the outbound merge.
                    it["tag"] = tagOut
                    if (pluginPort != null) {
                        // The bridge must dial the local plugin, not bypass its mapping inbound.
                        it["type"] = "socks"
                        it["server"] = LOCALHOST
                        it["server_port"] = pluginPort
                        it.remove("detour")
                    }
                }
                if (isEndpoint) {
                    if (endpoints == null) endpoints = mutableListOf()
                    endpoints.add(currentOutbound)
                } else {
                    outbounds.add(currentOutbound)
                }
                pastOutbound = currentOutbound
                pastEntity = proxyEntity
            }

            trafficMap[chainTagOut] = chainTrafficProfiles
            return chainTagOut
        }

        // build outbounds
        if (buildSelector) {
            // Validate each chain before mutating the generated configuration.
            val selectedChain = proxy.resolveChain()
            val selectableTags = linkedMapOf<Long, String>()
            for (candidate in environment.groupProfiles(group!!.id)) {
                if (candidate.groupId != proxy.groupId) continue
                if (candidate.type == TYPE_CONFIG && (candidate.requireBean() as? ConfigBean)?.type == 0) continue
                val selected = candidate.id == proxy.id
                val chain = if (selected) selectedChain else try {
                    candidate.resolveChain()
                } catch (e: MissingShadowsocksPassword) {
                    Logs.w("Skipping selector profile ${candidate.id}: ${e.message}")
                    continue
                }
                val tag = tagMap[candidate.id] ?: buildChain(candidate.id, if (selected) proxy else candidate, chain)
                tagMap[candidate.id] = tag
                selectableTags[candidate.id] = tag
            }
            check(proxy.id in selectableTags) { "Selected profile ${proxy.id} cannot be built as a selector member" }
            outbounds.add(0, Outbound_SelectorOptions().apply {
                type = "selector"
                tag = TAG_PROXY
                default_ = selectableTags[proxy.id]
                outbounds = selectableTags.values.toList()
                interrupt_exist_connections = false
            })
        } else {
            tagMap[proxy.id] = buildChain(0, proxy)
        }
        // build outbounds from route item
        extraProxies.forEach { (key, p) ->
            tagMap.getOrPut(key) { buildChain(key, p) }
        }

        // apply user rules
        for (rule in extraRules) {
            if (rule.packages.isNotEmpty()) {
                if (!isVPN) {
                    runOnMainDispatcher {
                        Toast.makeText(
                            SagerNet.application,
                            SagerNet.application.getString(R.string.route_need_vpn, rule.displayName()),
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }
            val uidList = rule.packages.mapNotNull { environment.packageUid(it)?.takeIf { uid -> uid >= 1000 } }.distinct()
            if (rule.packages.isNotEmpty() && uidList.isEmpty()) continue
            val ruleSets = mutableListOf<RuleSet>()

            val ruleObj = Rule_DefaultOptions().apply {
                if (uidList.isNotEmpty()) {
                    user_id = uidList
                }
                var domainList: List<String>? = null
                if (rule.domains.isNotBlank()) {
                    domainList = rule.domains.listByLineOrComma()
                    makeSingBoxRule(domainList, false)
                }
                if (rule.ip.isNotBlank()) {
                    makeSingBoxRule(rule.ip.listByLineOrComma(), true)
                }

                if (rule_set != null) generateRuleSet(rule_set, ruleSets)
                val legacySets = LegacyRouteRuleSets.parse(rule.legacyRuleSets)
                if (legacySets.isNotEmpty()) {
                    rule_set = rule_set.orEmpty() + legacySets.map { it.tag }
                    ruleSets.addAll(legacySets.map { entry -> RuleSet().apply {
                        type = "remote"
                        tag = entry.tag
                        format = entry.format
                        url = entry.url
                    } })
                }

                if (rule.port.isNotBlank()) {
                    port = mutableListOf<Int>()
                    port_range = mutableListOf<String>()
                    rule.port.listByLineOrComma().map {
                        if (it.contains(":")) {
                            port_range.add(it)
                        } else {
                            it.toIntOrNull()?.apply { port.add(this) }
                        }
                    }
                }
                if (rule.sourcePort.isNotBlank()) {
                    source_port = mutableListOf<Int>()
                    source_port_range = mutableListOf<String>()
                    rule.sourcePort.listByLineOrComma().map {
                        if (it.contains(":")) {
                            source_port_range.add(it)
                        } else {
                            it.toIntOrNull()?.apply { source_port.add(this) }
                        }
                    }
                }
                if (rule.network.isNotBlank()) {
                    network = listOf(rule.network)
                }
                if (rule.source.isNotBlank()) {
                    source_ip_cidr = rule.source.listByLineOrComma()
                }
                if (rule.protocol.isNotBlank()) {
                    protocol = rule.protocol.listByLineOrComma()
                }

                fun makeDnsRuleObj(): DNSRule_DefaultOptions {
                    return DNSRule_DefaultOptions().apply {
                        if (uidList.isNotEmpty()) user_id = uidList
                        domainList?.let { makeSingBoxRule(it) }
                    }
                }

                val hasNonDnsConditions =
                    rule.ip.isNotBlank() ||
                        rule.port.isNotBlank() ||
                        rule.sourcePort.isNotBlank() ||
                        rule.network.isNotBlank() ||
                        rule.source.isNotBlank() ||
                        rule.protocol.isNotBlank() ||
                        rule.config.isNotBlank()

                if (!hasNonDnsConditions && (legacySets.isEmpty() || !domainList.isNullOrEmpty() || uidList.isNotEmpty())) {
                    when (val outId = rule.outbound) {
                        -1L -> {
                            userDNSRuleList += makeDnsRuleObj().apply { server = "dns-direct" }
                        }

                        0L -> {
                            if (useFakeDns) userDNSRuleList += makeDnsRuleObj().apply {
                                server = "dns-fake"
                                inbound = listOf("tun-in")
                                query_type = listOf("A", "AAAA")
                            }
                            userDNSRuleList += makeDnsRuleObj().apply {
                                server = "dns-remote"
                            }
                        }

                        -2L -> {
                            userDNSRuleList += makeDnsRuleObj().apply {
                                action = "predefined"
                                rcode = "NOERROR"
                            }
                        }

                        else -> if (outId > 0L && (outId == proxy.id || tagMap.containsKey(outId))) {
                            if (useFakeDns) userDNSRuleList += makeDnsRuleObj().apply {
                                server = "dns-fake"
                                inbound = listOf("tun-in")
                                query_type = listOf("A", "AAAA")
                            }
                            userDNSRuleList += makeDnsRuleObj().apply {
                                server = "dns-remote"
                            }
                        }
                    }
                }

                for (tag in legacySets.filterNot { it.ip }.map { it.tag }.distinct()) {
                    when (rule.outbound) {
                        -1L -> userDNSRuleList += DNSRule_DefaultOptions().apply {
                            rule_set = listOf(tag); server = "dns-direct"
                        }
                        -2L -> userDNSRuleList += DNSRule_DefaultOptions().apply {
                            rule_set = listOf(tag); action = "predefined"; rcode = "NOERROR"
                        }
                        0L -> if (useFakeDns) userDNSRuleList += DNSRule_DefaultOptions().apply {
                            rule_set = listOf(tag); server = "dns-fake"; inbound = listOf("tun-in")
                            query_type = listOf("A", "AAAA")
                        } else userDNSRuleList += DNSRule_DefaultOptions().apply {
                            rule_set = listOf(tag); server = "dns-remote"
                        }
                    }
                }

                outbound = when (val outId = rule.outbound) {
                    0L -> TAG_PROXY
                    -1L -> TAG_BYPASS
                    -2L -> TAG_BLOCK
                    else -> tagMap[outId].orEmpty()
                }

                _hack_custom_config = rule.config
            }

            if (!ruleObj.checkEmpty()) {
                if (ruleObj.outbound.isNullOrBlank()) {
                    runOnMainDispatcher {
                        Toast.makeText(
                            SagerNet.application,
                            "Warning: " + rule.displayName() + ": A non-existent outbound was specified.",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                } else {
                    // block 改用新的写法
                    if (ruleObj.outbound == TAG_BLOCK) {
                        ruleObj.outbound = null
                        ruleObj.action = "reject"
                    }
                    route.rules.add(ruleObj)
                    route.rule_set.addAll(ruleSets)
                }
            }
        }

        // 对 rule_set tag 去重
        if (route.rule_set != null) {
            route.rule_set = route.rule_set.distinctBy { it.tag }
        }

        for (freedom in arrayOf(TAG_DIRECT, TAG_BYPASS)) outbounds.add(Outbound().apply {
            tag = freedom
            type = "direct"
        })

        // Bypass Lookup for the first profile
        bypassDNSBeans.forEach { bean ->
            val hosts = GroupHostMapping.entryAddresses(bean)
            hosts.forEach { rawHost ->
                val normalized = rawHost.trim().trimEnd('.')
                if (normalized.isNotEmpty() && !SingBoxDnsServerParser.isIpLiteral(normalized)) {
                    domainListDNSDirectForce.add("full:$normalized")
                }
            }
        }

        val hasProxyTarget = outbounds.any {
            (it as? Outbound)?.tag == TAG_PROXY ||
                it._hack_config_map["tag"] == TAG_PROXY ||
                (it as? CustomSingBoxOption)?.basicMap?.get("tag") == TAG_PROXY
        } || (endpoints?.any {
            it._hack_config_map["tag"] == TAG_PROXY ||
                (it as? CustomSingBoxOption)?.basicMap?.get("tag") == TAG_PROXY
        } == true)
        val remoteDnsServers = when {
            !forTest -> buildRemoteDnsServers(environment.remoteDns, TAG_PROXY, forExport, Logs::w)
            hasProxyTarget -> runCatching {
                buildRemoteDnsServers(environment.remoteDns, TAG_PROXY, forExport, Logs::w)
            }.getOrDefault(emptyList())
            else -> emptyList()
        }
        remoteDnsServers.forEach { serverOpt ->
            serverOpt.server?.let { host ->
                val normalized = host.trim().trimEnd('.')
                if (normalized.isNotEmpty() && !SingBoxDnsServerParser.isIpLiteral(normalized)) {
                    domainListDNSDirectForce.add("full:$normalized")
                }
            }
        }

        // Group DoH bootstraps through its explicit `dns-direct` resolver; that socket lookup
        // bypasses TUN rules. Do not route a node's exact host to public DNS if the names overlap.
        val groupNodeDnsRules = groupNodeDnsPlan.domainRules()
        val privateNodeHosts = groupNodeDnsRules.flatMap { it.domain.orEmpty() }.toHashSet()
        groupNodeDnsPlan.servers.forEach { serverOpt ->
            val normalized = serverOpt.server?.trim()?.trimEnd('.').orEmpty()
            if (normalized.isNotEmpty() && !SingBoxDnsServerParser.isIpLiteral(normalized)) {
                domainListDNSDirectForce.add("full:$normalized")
            }
        }
        domainListDNSDirectForce.removeAll { it.removePrefix("full:").trimEnd('.').lowercase() in privateNodeHosts }

        // sing-box 1.14 typed DNS servers (legacy address format and top-level dns.fakeip removed)
        dns.servers.add(DNSServerOptions().apply {
            type = "local"
            tag = "dns-local"
        })

        if (directDNS.isEmpty()) {
            throw Exception("No direct DNS, check your settings!")
        }
        if (forExport) {
            // Upstream sing-box 1.14 does not implement NekoPro's private `type: "fallback"` transport.
            dns.servers.add(
                SingBoxDnsServerParser.parse(
                    rawAddress = directDNS.first(),
                    tag = "dns-direct",
                    defaultDetour = null,
                    domainResolver = "dns-local",
                )
            )
        } else {
            val directMemberTags = ArrayList<String>()
            val directSubServers = ArrayList<DNSServerOptions>()
            var hasLocalFallback = false
            directDNS.distinct().forEach { addr ->
                val parsed = SingBoxDnsServerParser.parse(
                    rawAddress = addr,
                    tag = "dns-direct-${directSubServers.size + 1}",
                    defaultDetour = null,
                    domainResolver = "dns-local",
                )
                if (parsed.type == "local") {
                    if (!hasLocalFallback) {
                        directMemberTags.add("dns-local")
                        hasLocalFallback = true
                    }
                } else {
                    directSubServers.add(parsed)
                    directMemberTags.add(parsed.tag)
                }
            }
            // WHY: Public direct resolvers (e.g., AliDNS 223.5.5.5) periodically return SERVFAIL for
            // private/newer airport TLDs (e.g., .sbs/.top) that carrier/Wi-Fi DNS (`dns-local`) resolves cleanly.
            // Automatic failover to `dns-local` preserves primary speed while eliminating single-resolver SERVFAIL.
            if (!hasLocalFallback) {
                directMemberTags.add("dns-local")
            }
            if (directSubServers.isEmpty()) {
                dns.servers.add(DNSServerOptions().apply {
                    type = "local"
                    tag = "dns-direct"
                })
            } else {
                dns.servers.addAll(directSubServers)
                dns.servers.add(DNSServerOptions().apply {
                    type = "fallback"
                    tag = "dns-direct"
                    servers = directMemberTags
                })
            }
        }

        dns.servers.addAll(remoteDnsServers)

        dns.servers.addAll(groupNodeDnsPlan.servers)
        // As in pre26, only matching ordinary rules from the selected group affect applications.
        val (generalPolicyServers, generalPolicyRules) = if (forExport || group == null) {
            emptyList<DNSServerOptions>() to emptyList<DNSRule_DefaultOptions>()
        } else {
            groupNodeDnsPlan.general(effectiveGroupDoh(group),
                groupHostsCache.getOrPut(group.id) { environment.groupHosts(group) },
                fallback = if (forTest) "dns-direct" else "dns-remote")
        }
        dns.servers.addAll(generalPolicyServers)

        dns.strategy = autoDnsDomainStrategy(
            environment.domainStrategy(if (forTest) "dns-direct" else "dns-remote")
        )
        dns.final_ = if (forTest) "dns-direct" else "dns-remote"

        // dns object user rules
        if (enableDnsRouting && !isGlobalMode) {
            userDNSRuleList.forEach {
                if (!it.checkEmpty()) dns.rules.add(it)
            }
        }

        if (forTest) {
            // WHY: Ephemeral test instances (URLTest, topology exit probe) must still honor
            // per-group Private DoH rules and bootstrap direct rules instead of clearing all DNS rules.
            dns.rules = mutableListOf()
            if (domainListDNSDirectForce.isNotEmpty()) {
                dns.rules.add(0, DNSRule_DefaultOptions().apply {
                    makeSingBoxRule(domainListDNSDirectForce.toHashSet().toList())
                    server = "dns-direct"
                })
            }
            dns.rules.addAll(0, generalPolicyRules)
            dns.rules.addAll(0, groupNodeDnsRules)
        } else {
            // built-in DNS rules (insert after sniff so protocol=["dns"] can match sniffed DNS)
            val hijackInsertIndex = if (sniffRule) 1 else 0
            route.rules.add(hijackInsertIndex, Rule_DefaultOptions().apply {
                protocol = listOf("dns")
                action = "hijack-dns"
            })
            route.rules.add(hijackInsertIndex, Rule_DefaultOptions().apply {
                port = listOf(53)
                action = "hijack-dns"
            })
            if (environment.bypassLanInCore) {
                route.rules.add(Rule_DefaultOptions().apply {
                    outbound = TAG_BYPASS
                    ip_is_private = true
                })
            }
            // block mcast (split into two rules so dst and src are OR'd rather than AND'd)
            route.rules.add(Rule_DefaultOptions().apply {
                ip_cidr = listOf("224.0.0.0/3", "ff00::/8")
                action = "reject"
            })
            route.rules.add(Rule_DefaultOptions().apply {
                source_ip_cidr = listOf("224.0.0.0/3", "ff00::/8")
                action = "reject"
            })
            // FakeDNS server (1.14 typed fakeip server format)
            if (useFakeDns) {
                dns.servers.add(DNSServerOptions().apply {
                    type = "fakeip"
                    tag = "dns-fake"
                    inet4_range = FakeDnsRanges.ipv4(ipv6Mode)
                    inet6_range = FakeDnsRanges.ipv6(ipv6Mode)
                })
                dns.rules.add(DNSRule_DefaultOptions().apply {
                    inbound = listOf("tun-in")
                    query_type = listOf("A", "AAAA")
                    server = "dns-fake"
                    disable_cache = true
                })
            }
            // Bootstrap and legacy direct targets keep their priority over ordinary DNS rules.
            if (domainListDNSDirectForce.isNotEmpty()) {
                dns.rules.add(0, DNSRule_DefaultOptions().apply {
                    makeSingBoxRule(domainListDNSDirectForce.toHashSet().toList())
                    server = "dns-direct"
                })
            }
            // Exact node-hostname rules win; unmatched application traffic keeps normal DNS and FakeIP.
            dns.rules.addAll(0, generalPolicyRules)
            dns.rules.addAll(0, groupNodeDnsRules)
        }

        route.rules.addAll(0, chainMappingRules)
        if (!forTest) _hack_custom_config = environment.globalCustomConfig
    }.let {
        val configMap = it.asMap()
        Util.mergeJSON(configMap, proxy.requireBean().customConfigJson!!)
        migrateLegacyWireGuardOutbounds(configMap)
        ConfigBuildResult(
            moe.matsuri.nb4a.proxy.config.ProtocolAliases.normalizeJson(gson.toJson(configMap)),
            externalIndexMap,
            proxy.id,
            trafficMap,
            tagMap,
            if (buildSelector) group!!.id else -1L,
            preserveSelectorConnections,
        )
    }

}

@Suppress("UNCHECKED_CAST")
internal fun migrateLegacyWireGuardOutbounds(configMap: MutableMap<String, Any>) {
    fun normalizeLegacyWireGuardMap(entry: MutableMap<String, Any?>) {
        if ((entry["type"] as? String) != "wireguard") return
        if (entry["address"] == null && entry["local_address"] != null) {
            entry["address"] = entry.remove("local_address")
        }
        if (entry["peers"] == null && entry["server"] != null) {
            val peer = LinkedHashMap<String, Any?>()
            entry.remove("server")?.let { peer["address"] = it }
            entry.remove("server_port")?.let { peer["port"] = it }
            entry.remove("peer_public_key")?.let { peer["public_key"] = it }
            entry.remove("pre_shared_key")?.let { peer["pre_shared_key"] = it }
            entry.remove("reserved")?.let { peer["reserved"] = it }
            peer["allowed_ips"] = listOf("0.0.0.0/0", "::/0")
            entry["peers"] = listOf(peer)
        }
        entry.remove("gso")
    }

    val existingEndpoints = (configMap["endpoints"] as? List<*>)?.toMutableList() ?: mutableListOf()
    var endpointsModified = false

    val outboundsList = configMap["outbounds"] as? List<*>
    if (outboundsList != null) {
        val remainingOutbounds = ArrayList<Any?>(outboundsList.size)
        var outboundsModified = false
        for (item in outboundsList) {
            val map = item as? MutableMap<String, Any?>
            if (map != null && (map["type"] as? String) == "wireguard") {
                normalizeLegacyWireGuardMap(map)
                existingEndpoints.add(map)
                outboundsModified = true
                endpointsModified = true
            } else {
                remainingOutbounds.add(item)
            }
        }
        if (outboundsModified) {
            configMap["outbounds"] = remainingOutbounds
        }
    }

    for (item in existingEndpoints) {
        val map = item as? MutableMap<String, Any?> ?: continue
        if ((map["type"] as? String) == "wireguard") {
            normalizeLegacyWireGuardMap(map)
            endpointsModified = true
        }
    }
    if (endpointsModified && existingEndpoints.isNotEmpty()) {
        configMap["endpoints"] = existingEndpoints
    }
}
