package io.nekohasekai.sagernet.group

import com.google.common.net.InetAddresses
import moe.matsuri.nb4a.SingBoxDnsServerParser
import org.yaml.snakeyaml.DumperOptions
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor
import org.yaml.snakeyaml.representer.Representer
import java.net.Inet4Address
import java.net.InetAddress

/**
 * Parses subscription DNS candidates across Clash/Mihomo YAML, sing-box JSON, and
 * Surge/Surfboard `.conf` profiles without performing network requests or DNS lookups.
 */
internal object ClashDnsCandidates {
    enum class Category(val key: String) {
        POLICY(GroupDnsPolicy.POLICY),
        PROXY_POLICY(GroupDnsPolicy.SERVER_POLICY),
        PROXY("proxy-server-nameserver"),
        NAMESERVER("nameserver"),
        BOOTSTRAP("default-nameserver"),
        FALLBACK("fallback"),
        DIRECT("direct-nameserver"),
        DIRECT_POLICY("direct-nameserver-policy"),
        SING_BOX("dns.servers"),
        SURGE("doh-server / dns-server"),
        SCANNED("detected-doh-urls"),
    }

    enum class Status { SELECTABLE, SELF_REFERENCE, LOCAL, DISPLAY_ONLY, UNSUPPORTED, UNSAFE, INVALID }

    // Regular classes intentionally do not put a potentially credential-bearing URL in toString().
    class Row(val category: Category, val policy: String?, val label: String?, val status: Status,
              val patterns: List<String> = emptyList(), val matchesNode: Boolean = false) {
        val selectable: String? get() = label.takeIf { status == Status.SELECTABLE }
        val isNodePolicy: Boolean get() = category == Category.POLICY || category == Category.PROXY_POLICY
        // Ordinary nameserver-policy candidates retain their established picker defaults.
        // For the node-specific table only propose rules that actually address a group node.
        val defaultInLocalPicker: Boolean get() = selectable != null && when (category) {
            Category.POLICY, Category.PROXY -> true
            Category.PROXY_POLICY -> matchesNode
            else -> false
        }
    }

    class Profile(
        val rows: List<Row>,
        val auto: List<String>,
        val hasDns: Boolean,
        val truncated: Boolean,
        val malformed: Boolean = false,
        val recommended: List<String> = auto,
        val smart: List<String> = recommended,
        val enabled: Boolean = true,
        val privatePolicy: GroupDnsPolicy = GroupDnsPolicy.Empty,
        val matchesPrivateNode: Boolean = false,
        val proxyAuto: List<String> = emptyList(),
    ) {
        /** A concrete private rule must apply to a node; ordinary/default DNS is not a candidate. */
        fun privateCandidates(): Profile? {
            val proxyPolicyRows = rows.filter { it.category == Category.PROXY_POLICY && it.selectable != null }
            if (!matchesPrivateNode && proxyAuto.isEmpty() && proxyPolicyRows.isEmpty()) return null
            fun rows(category: Category, rules: Map<String, List<String>>) = rules.flatMap { (pattern, servers) ->
                servers.map { Row(category, pattern, it, Status.SELECTABLE) }
            }
            val choices = buildList {
                addAll(rows(Category.POLICY, privatePolicy.rules))
                // Candidate discovery displays the complete proxy-server-nameserver-policy table,
                // including non-winning/public rows. Runtime auto-adoption still uses only
                // privatePolicy.serverRules below, so visibility does not broaden DNS routing.
                addAll(proxyPolicyRows)
            }
            return Profile(choices, proxyAuto, true, false,
                smart = (rows(Category.POLICY, privatePolicy.rules) + proxyPolicyRows.filter { it.matchesNode })
                    .mapNotNull(Row::selectable).distinct(), privatePolicy = privatePolicy,
                matchesPrivateNode = true, proxyAuto = proxyAuto)
        }
    }

    /**
     * Default inspection clients, most likely to return a complete profile first.
     *
     * Providers commonly serve a nodes-only body to plain `clash-meta` while answering
     * FlClash or Clash Verge with the full YAML including `dns`. The order is therefore a
     * fallback chain, not a preference: the first response that carries a DNS section wins.
     */
    val CLIENT_USER_AGENTS = listOf(
        "FlClash/v0.9.4 clash-verge Platform/android",
        "clash-verge/v2.0.0",
        "clash-meta",
        "NekoPro/Android",
    )

    const val MAX_ROWS = 128
    private const val MAX_ENDPOINT_LENGTH = 2048
    private const val MAX_YAML_ALIASES = 8
    private const val MAX_YAML_NESTING_DEPTH = 20
    private val portableSchemes = setOf("udp", "tcp", "tls", "https", "quic", "h3")
    // These are common public examples, not proof that every other host is private.
    private val publicDohDomains = setOf(
        "dns.google", "dns.google.com", "cloudflare-dns.com", "one.one.one.one",
        "quad9.net", "opendns.com", "dns.alidns.com", "dns.pub", "doh.pub", "dot.pub", "doh.360.cn",
        "dns.adguard.com", "adguard-dns.com", "dns0.eu", "cleanbrowsing.org", "dns.sb",
        "controld.com", "freedns.controld.com", "doh.opendns.com", "dns.nextdns.io",
    )
    private val publicDohAddresses = setOf(
        "1.0.0.1", "1.1.1.1", "8.8.4.4", "8.8.8.8", "9.9.9.9", "149.112.112.112",
        "208.67.222.222", "208.67.220.220", "223.5.5.5", "223.6.6.6", "119.29.29.29", "114.114.114.114",
        "2606:4700:4700::1111", "2606:4700:4700::1001", "2001:4860:4860::8844",
        "2001:4860:4860::8888", "2620:fe::fe", "2620:fe::9",
    ).mapTo(hashSetOf(), InetAddresses::forString)
    private val ambiguousNumericHost = Regex("(?i)(?:0x[0x0-9a-f]+|[0-9]+)(?:\\.(?:0x[0-9a-f]+|[0-9]+))*")
    private val ambiguousPathEscape = Regex("(?i)%(?:00|0[ad]|2f|5c)")
    private val listenerAddress = Regex("(\\[[^\\[\\]]+]|[^:]*):([0-9]{1,5})")
    private val profileKey = Regex(
        """(?m)^[\t ]*(?:\{[\t ]*)?(?:proxies|proxy-providers|outbounds|dns|"proxies"|"proxy-providers"|"outbounds"|"dns"|'proxies'|'proxy-providers'|'outbounds'|'dns')[\t ]*:"""
    )
    private val surgeSectionRegex = Regex("""(?im)^[\t ]*\[(?:General|Proxy)][\t ]*$""")
    private val embeddedEncryptedDnsRegex = Regex(
        """(?i)\b(?:https|h3|doh|doh3|tls|quic)(?:\+local)?://[^\s'"<>`\[\]{}()]+"""
    )
    private val safeEcsValueRegex = Regex("""^[0-9a-fA-F:./]{1,64}$""")
    private val absent = Profile(emptyList(), emptyList(), false, false)
    private val malformed = Profile(emptyList(), emptyList(), false, false, malformed = true)

    /**
     * Parses Clash/Mihomo YAML, sing-box JSON, or Surge `.conf` profile text strictly for DNS
     * candidates without performing network requests or hostname resolution.
     */
    fun parse(text: String, nodeAddresses: Collection<String>? = null, allowCachedFragment: Boolean = false): Profile {
        val cleaned = text.removePrefix("\uFEFF")
        if (surgeSectionRegex.containsMatchIn(cleaned) && !cleaned.trimStart().startsWith('{')) {
            return parseSurgeConfig(cleaned)
        }
        val looksLikeProfile = profileKey.containsMatchIn(cleaned)
        if (!looksLikeProfile && !cleaned.trimStart().startsWith('{')) return absent
        val root = loadProfile(cleaned) ?: return if (looksLikeProfile) malformed else absent
        return parseProfile(cleaned, root, nodeAddresses, allowCachedFragment)
    }

    private fun loadProfile(cleaned: String): Map<*, *>? {
        val options = LoaderOptions().apply {
            codePointLimit = 8 * 1024 * 1024
            isAllowDuplicateKeys = false
            setAllowRecursiveKeys(false)
            maxAliasesForCollections = MAX_YAML_ALIASES
            nestingDepthLimit = MAX_YAML_NESTING_DEPTH
        }
        return try {
            val dumper = DumperOptions()
            Yaml(SafeConstructor(options), Representer(dumper), dumper, options).load<Any?>(cleaned) as? Map<*, *>
        } catch (_: RuntimeException) {
            null
        } catch (_: StackOverflowError) {
            null
        }
    }

    private fun parseProfile(
        cleaned: String, root: Map<*, *>, nodeAddresses: Collection<String>?, allowCachedFragment: Boolean = false,
    ): Profile {
        val isClashProfile = root["proxies"] is List<*> || root["proxy-providers"] is Map<*, *>
        val isSingBoxProfile = root["outbounds"] is List<*> || root["endpoints"] is List<*>
        val isCachedFragment = allowCachedFragment && !nodeAddresses.isNullOrEmpty() &&
            root.keys.all { it == "dns" || it == "hosts" }
        if (!isClashProfile && !isSingBoxProfile && !isCachedFragment) return absent
        if (!root.containsKey("dns")) return absent
        val dns = root["dns"] as? Map<*, *> ?: return malformed
        // Acknowledge the section so interactive inspection does not rescan its template URLs.
        if (isClashProfile && GroupYamlDocument.hasTemplateDns(cleaned, dns)) {
            return Profile(emptyList(), emptyList(), hasDns = true, truncated = false)
        }

        if (isSingBoxProfile && !isClashProfile && dns["servers"] is List<*>) {
            return parseSingBoxDns(dns)
        }
        val addresses = nodeAddresses ?: (root["proxies"] as? List<*>).orEmpty().mapNotNull {
            (it as? Map<*, *>)?.get("server") as? String
        }
        return parseClashDns(dns, addresses, fullProfile = !isCachedFragment)
    }

    /**
     * Parses [text] using [parse] first, and if no standard DNS section is found, scans raw lines
     * (including YAML/conf comments and custom provider fields) for valid encrypted DNS URLs.
     * Intended for interactive user inspection inside the Subscription Config / Private DNS UI.
     */
    fun parseOrScanInteractive(text: String, nodeAddresses: Collection<String>? = null): Profile {
        val structured = parse(text, nodeAddresses)
        // Scanning a declared DNS section can reinterpret unsupported entries or URL fragments
        // without the category, listener and routing context that made them unsafe.
        if (structured.hasDns || structured.malformed) return structured
        val scannedRows = scanEmbeddedEncryptedDnsRows(text)
        if (scannedRows.isEmpty()) return structured
        val mergedRows = (structured.rows + scannedRows).take(MAX_ROWS)
        return Profile(
            rows = mergedRows,
            auto = structured.auto,
            hasDns = true,
            truncated = structured.truncated || (structured.rows.size + scannedRows.size > MAX_ROWS),
            malformed = structured.malformed,
        )
    }

    /** Only the accepted nodes of this exact response decide whether it is preferable to
     * a nodes-only fallback. Never mix one UA's metadata with another UA's nodes. */
    class SnapshotPolicy(
        val auto: List<String>, val scopedDns: Boolean, val nodeHosts: Boolean,
        val suggestedDns: Boolean, val wholeClash: Boolean, val sidebands: GroupYamlSidebands,
    ) {
        val preferred: Boolean get() = scopedDns || nodeHosts || suggestedDns
        val hasSourceSidebands: Boolean get() = sidebands.dns != null || sidebands.hosts != null
    }

    fun snapshotPolicy(text: String, addresses: Collection<String>, clashRoot: Map<*, *>? = null): SnapshotPolicy {
        val cleaned = text.removePrefix("\uFEFF")
        // Non-Clash formats never produce automatic Clash DNS or imported Clash sidebands.
        val root = clashRoot ?: if (profileKey.containsMatchIn(cleaned) || cleaned.trimStart().startsWith('{')) {
            loadProfile(cleaned)
        } else null
        val isClash = root != null && (root["proxies"] is List<*> || root["proxy-providers"] is Map<*, *>)
        val clash = root?.takeIf { isClash }
        val profile = clash?.let { parseProfile(cleaned, it, addresses) } ?: absent
        val sidebands = clash?.let { GroupYamlSidebands.fromDocument(cleaned, it) } ?: GroupYamlSidebands.Empty
        val hosts = GroupHosts.nodeRelevantHosts(sidebands.hostsProjection(forRuntime = true), addresses).isNotEmpty()
        // A nonempty routing graph distinguishes a full Clash configuration from a list
        // that happens to be encoded as YAML. DNS/Hosts are not mandatory in a full config.
        val wholeClash = clash?.get("proxies") is List<*> &&
            (clash["proxy-groups"] as? List<*>).orEmpty().isNotEmpty() &&
            (clash["rules"] as? List<*>).orEmpty().isNotEmpty()
        return SnapshotPolicy(profile.auto, profile.matchesPrivateNode || profile.auto.isNotEmpty(), hosts,
            profile.recommended.isNotEmpty(), wholeClash, sidebands)
    }

    /** Recompute relevance for the group's current nodes from persisted source YAML. */
    fun parseImportedYamlDns(dns: Map<*, *>, nodeAddresses: Collection<String>): Profile =
        parseClashDns(dns, nodeAddresses, fullProfile = true)

    /** Explicit inspection of the entire local DNS section; it never changes import or runtime policy. */
    fun inspectLocalDns(dns: Map<*, *>, nodeAddresses: Collection<String>): Profile {
        if (dns["enable"] == false) return absent
        val listener = dns["listen"] as? String
        val preferH3 = dns["prefer-h3"] == true
        val domains = nodeAddresses.asSequence().mapNotNull { runCatching { GroupHosts.domain(it) }.getOrNull() }
            .filterNot(GroupHosts::isIp).toSet()
        val groupDomains = nodeAddresses.asSequence().filterNot(GroupHosts::isIp)
            .mapNotNull { runCatching { GroupHosts.domain(it) }.getOrNull() }.toSet()
        val suffixes = hashSetOf<String>()
        val childSuffixes = hashSetOf<String>()
        for (domain in domains) {
            val firstDot = domain.indexOf('.')
            if (firstDot < 0) continue
            childSuffixes.add(domain.substring(firstDot + 1))
            var dot = firstDot
            while (dot >= 0) {
                suffixes.add(domain.substring(dot + 1))
                dot = domain.indexOf('.', dot + 1)
            }
        }
        fun matchesNode(key: String): Boolean = when {
            key.startsWith("+.") -> key.substring(2).let { it in domains || it in suffixes }
            key.startsWith("*.") -> key.substring(2) in childSuffixes
            key.startsWith('.') -> key.substring(1) in suffixes
            else -> key in domains
        }
        val rows = mutableListOf<Row>()
        var truncated = false
        for (category in listOf(Category.POLICY, Category.PROXY_POLICY, Category.PROXY, Category.NAMESERVER,
            Category.BOOTSTRAP, Category.FALLBACK, Category.DIRECT, Category.DIRECT_POLICY)) {
            if (category.key !in dns) continue
            fun append(value: Any?, label: String?, patterns: List<String>, supported: Boolean) {
                val entries = value as? List<*> ?: listOf(value)
                val matched = patterns.any(::matchesNode)
                for (raw in entries) {
                    if (rows.size == MAX_ROWS) { truncated = true; break }
                    val endpoint = inspect(raw, listener, preferH3)
                    val status = when {
                        endpoint.status != Status.SELECTABLE -> endpoint.status
                        !supported -> Status.DISPLAY_ONLY
                        endpoint.lossy || entries.size > GroupDnsPolicy.MAX_SERVERS -> Status.UNSUPPORTED
                        else -> Status.SELECTABLE
                    }
                    rows += Row(category, label, endpoint.label, status, patterns, matched)
                }
            }
            val value = dns[category.key]
            if (category in setOf(Category.POLICY, Category.PROXY_POLICY, Category.DIRECT_POLICY)) {
                val policy = value as? Map<*, *>
                if (policy == null) { append(value, null, emptyList(), false); continue }
                for ((rule, endpoints) in policy) {
                    if (rows.size == MAX_ROWS) { truncated = true; break }
                    val label = (rule as? String)?.takeIf(::safeText)
                    val patterns = label?.split(',')?.mapNotNull { raw ->
                        val key = raw.trim()
                        val normalized = when {
                            key.startsWith("domain:", ignoreCase = true) -> key.substring(7)
                            key.startsWith("domain-suffix:", ignoreCase = true) -> "+." + key.substring(14)
                            else -> key
                        }
                        runCatching { GroupHosts.pattern(normalized) }.getOrNull()
                    }.orEmpty()
                    val supported = label != null && patterns.isNotEmpty() && patterns.size == label.split(',').size &&
                        category != Category.DIRECT_POLICY
                    append(endpoints, label, patterns, supported)
                }
            } else {
                // Portable addresses can be explicitly adopted; only node policies participate
                // in automatic discovery and Smart selection.
                append(value, null, emptyList(), supported = true)
            }
        }
        val defaults = rows.filter { it.defaultInLocalPicker }.mapNotNull(Row::selectable).distinct()
        // Preview only complete, winning node rules with a non-public resolver. Keep the
        // full row list for explicit detection, including portable public/default DNS.
        fun matchedRules(key: String): Map<String, List<String>> {
            if (truncated || domains.isEmpty()) return emptyMap()
            val (policy, privatePatterns) = privatePolicy(dns[key], listener, preferH3, scopedEditor = true)
            if (privatePatterns.isEmpty()) return emptyMap()
            val matches = domains.mapNotNull { GroupHosts.bestMatch(policy.rules, it) }.toSet()
            return policy.rules.filterKeys { it in matches && it in privatePatterns }
        }
        val scoped = GroupDnsPolicy(rules = matchedRules(GroupDnsPolicy.POLICY),
            serverRules = matchedRules(GroupDnsPolicy.SERVER_POLICY))
        return Profile(rows, emptyList(), hasDns = true, truncated = truncated, smart = defaults,
            privatePolicy = scoped, matchesPrivateNode = !scoped.isEmpty)
    }

    private fun parseClashDns(dns: Map<*, *>, nodeAddresses: Collection<String>, fullProfile: Boolean): Profile {
        val listener = (dns["listen"] as? String)?.takeIf { dns["enable"] == true }
        val preferH3 = dns["prefer-h3"] == true
        val proxyEntries = dns["proxy-server-nameserver"] as? List<*>
        val proxyAuto = if (fullProfile && dns["enable"] != false &&
            proxyEntries != null && proxyEntries.size in 1..GroupDnsPolicy.MAX_SERVERS) {
            val inspected = proxyEntries.map { inspect(it, listener, preferH3) }
            if (inspected.all { it.status == Status.SELECTABLE && !it.lossy })
                inspected.map { checkNotNull(it.label) } else emptyList()
        } else emptyList()
        val rows = mutableListOf<Row>()
        var truncated = false

        fun append(value: Any?, policy: String? = null) {
            for (entry in (value as? List<*> ?: listOf(value))) {
                if (rows.size == MAX_ROWS) {
                    truncated = true
                    break
                }
                val endpoint = inspect(entry, listener, preferH3)
                rows.add(Row(Category.POLICY, policy, endpoint.label, endpoint.status))
            }
        }
        val rawPolicy = dns[GroupDnsPolicy.POLICY]
        if (rawPolicy is Map<*, *>) {
            for ((key, endpoints) in rawPolicy) {
                if (rows.size == MAX_ROWS) {
                    truncated = true
                    break
                }
                val label = (key as? String)?.takeIf { it.isNotBlank() && safeText(it) }
                if (label == null) append(null) else append(endpoints, label)
            }
        } else if (dns.containsKey(GroupDnsPolicy.POLICY)) {
            append(null)
        }

        val enabled = !truncated && dns["enable"] == true
        val domains = if (enabled) nodeAddresses.asSequence().map(String::trim).filterNot(GroupHosts::isIp)
            .mapNotNull { runCatching { GroupHosts.domain(it) }.getOrNull() }.toSet() else emptySet()
        val automatic = if (domains.isEmpty()) emptyList() else {
            matchingPolicyResolvers(rawPolicy, domains, listener, preferH3, automatic = true)
        }
        val recommended = automatic.ifEmpty {
            if (!enabled) emptyList() else {
                // A shared private chain can be suggested, but cannot silently replace node DNS.
                commonPrivatePolicy(rawPolicy, listener, preferH3)
            }
        }
        val smart = automatic.ifEmpty {
            // Interactive only: suggest the common chain of policies that match known nodes,
            // including portable public resolvers. Never flatten conflicting per-node chains.
            if (domains.isEmpty()) recommended else matchingPolicyResolvers(
                rawPolicy, domains, listener, preferH3, automatic = false,
            ).ifEmpty { recommended }
        }
        val (policy, privatePatterns) = if (truncated || dns["enable"] == false) {
            GroupDnsPolicy.Empty to emptySet()
        } else privatePolicy(rawPolicy, listener, preferH3)
        val groupDomains = nodeAddresses.asSequence().filterNot(GroupHosts::isIp)
            .mapNotNull { runCatching { GroupHosts.domain(it) }.getOrNull() }.toSet()
        // Node-only policies stay on the dial resolver, never on the general DNS table
        // or the flat legacy resolver list. Use the original ordered chain as a unit.
        val serverTable = dns[GroupDnsPolicy.SERVER_POLICY] as? Map<*, *>
        if (dns["enable"] != false && serverTable != null) {
            for ((rawKey, rawValue) in serverTable) {
                val pattern = (rawKey as? String)?.takeIf { it.isNotBlank() && safeText(it) }
                val values = rawValue as? List<*> ?: listOf(rawValue)
                for (raw in values) {
                    if (rows.size == MAX_ROWS) { truncated = true; break }
                    val endpoint = inspect(raw, listener, preferH3)
                    rows += Row(Category.PROXY_POLICY, pattern, endpoint.label, endpoint.status,
                        matchesNode = pattern?.split(',')?.any { runCatching { GroupHosts.pattern(it.trim()) }
                            .getOrNull()?.let { key -> groupDomains.any { host -> GroupHosts.matches(key, host) } } == true } == true)
                }
                if (truncated) break
            }
        }
        val (serverPolicy, privateServerPatterns) = if (dns["enable"] != false && !truncated &&
            serverTable != null && serverTable.size <= MAX_ROWS && groupDomains.isNotEmpty()) {
            privatePolicy(serverTable, listener, preferH3)
        } else GroupDnsPolicy.Empty to emptySet()
        val winners = groupDomains.mapNotNull { GroupHosts.bestMatch(serverPolicy.rules, it) }.toSet()
        val serverRules = if (winners.any { it in privateServerPatterns }) serverPolicy.rules.filterKeys { it in winners }
            else emptyMap()
        val matchesPrivateNode = serverRules.isNotEmpty() || groupDomains.any { node ->
                GroupHosts.bestMatch(policy.rules, node)?.let { it in privatePatterns } == true
            }
        // An excerpt can support review with known group nodes, but cannot prove the full configuration.
        val autoCandidates = if (fullProfile) (proxyAuto + automatic).distinct() else emptyList()
        val autoPolicy = GroupDnsPolicy(
            rules = policy.rules,
            serverRules = serverRules,
            servers = proxyAuto,
            bootstrap = policy.bootstrap,
        )
        return Profile(rows, autoCandidates, true, truncated,
            recommended = if (fullProfile) recommended else emptyList(), smart = smart, enabled = dns["enable"] != false,
            privatePolicy = autoPolicy, matchesPrivateNode = matchesPrivateNode || proxyAuto.isNotEmpty(),
            proxyAuto = proxyAuto)
    }

    /**
     * pre26 imports concrete domain selectors and omits dynamic geosite/rule-set/regexp selectors.
     * Only explicit domain scope can distinguish a subscription policy from ordinary public defaults.
     * Keep public DoT/DoH fallbacks in a real private chain and keep public-only overrides where they
     * intersect it (e.g. an exact public exception inside a private suffix).
     */
    private fun privatePolicy(rawPolicy: Any?, listener: String?, preferH3: Boolean, scopedEditor: Boolean = false):
        Pair<GroupDnsPolicy, Set<String>> {
        val privatePatterns = mutableSetOf<String>()
        val rules = linkedMapOf<String, List<String>>()
        return try {
            for ((rawKey, rawValue) in (rawPolicy as? Map<*, *>).orEmpty()) {
                val selector = (rawKey as? String)?.trim()?.takeIf(::safeText) ?: continue
                if (selector.substringBefore(':').lowercase() in setOf("geosite", "rule-set", "regexp") && ':' in selector) continue
                val patterns = selector.split(',').map { key ->
                    val raw = key.trim()
                    val domain = when {
                        raw.startsWith("domain:", true) -> raw.substring(7)
                        raw.startsWith("domain-suffix:", true) -> "+." + raw.substring(14)
                        else -> raw
                    }
                    runCatching { GroupHosts.pattern(domain) }.getOrNull()
                }
                if (patterns.any { it == null } || patterns.size > MAX_ROWS || rules.size + patterns.size > MAX_ROWS) continue
                val keys = patterns.filterNotNull()
                if (keys.distinct().size != keys.size || keys.any { it in rules }) throw IllegalArgumentException()
                val values = rawValue as? List<*> ?: listOf(rawValue)
                if (values.size !in 1..GroupDnsPolicy.MAX_SERVERS) continue
                val chain = values.map { inspect(it, listener, preferH3) }
                if (chain.any { it.status != Status.SELECTABLE || it.lossy }) continue
                if (chain.any { if (scopedEditor) it.privateResolver else it.privateDoh }) privatePatterns.addAll(keys)
                keys.forEach { rules[it] = chain.map { server -> checkNotNull(server.label) }.distinct() }
            }
            if (privatePatterns.isEmpty()) GroupDnsPolicy.Empty to emptySet()
            else GroupDnsPolicy(rules = rules) to privatePatterns
        } catch (_: IllegalArgumentException) {
            // Ambiguous normalized selectors must not broaden a private policy.
            GroupDnsPolicy.Empty to emptySet()
        }
    }

    private fun commonPrivatePolicy(value: Any?, listener: String?, preferH3: Boolean): List<String> {
        val policies = value as? Map<*, *> ?: return emptyList()
        var common: List<String>? = null
        for ((key, raw) in policies) {
            if (key !is String || key.isBlank() || !safeText(key)) return emptyList()
            val entries = raw as? List<*> ?: listOf(raw)
            if (entries.isEmpty() || entries.size > MAX_ROWS) return emptyList()
            val chain = entries.map {
                val endpoint = inspect(it, listener, preferH3)
                if (endpoint.status != Status.SELECTABLE || !endpoint.privateDoh) return emptyList()
                checkNotNull(endpoint.label)
            }.distinct()
            if (common != null && common != chain) return emptyList()
            common = chain
        }
        return common.orEmpty()
    }

    private fun matchingPolicyResolvers(
        raw: Any?, domains: Set<String>, listener: String?, preferH3: Boolean, automatic: Boolean,
    ): List<String> {
        val rawPolicy = raw as? Map<*, *> ?: return emptyList()
        val policies = linkedMapOf<String, Any?>()
        var stoppedAtDynamicMatcher = false
        for ((key, value) in rawPolicy) {
            if (key !is String || !safeText(key)) return emptyList()
            // Mihomo searches its accumulated literal-domain trie before testing the
            // next dynamic matcher. Later rules cannot invalidate an earlier proven hit;
            // conversely we cannot prove an unmatched node skips a geosite/rule-set.
            if (key.startsWith("geosite:", true) || key.startsWith("rule-set:", true)) {
                stoppedAtDynamicMatcher = true
                break
            }
            for (pattern in key.split(',')) {
                val domain = runCatching { GroupHosts.pattern(pattern) }.getOrNull() ?: return emptyList()
                // Reject catch-alls, dynamic rule selectors and ambiguous duplicate patterns.
                val suffix = domain.removePrefix("+").removePrefix("*").removePrefix(".")
                if ('.' !in suffix || GroupHosts.isIp(suffix) || pattern != pattern.trim()) return emptyList()
                // Mihomo expands `+.` to an exact match plus the subdomain wildcard.
                val keys = if (domain.startsWith("+.")) listOf(suffix, ".$suffix") else listOf(domain)
                for (key in keys) {
                    if (policies.size == 2 * MAX_ROWS || key in policies) return emptyList()
                    policies[key] = value
                }
            }
        }
        val checked = mutableMapOf<String, List<String>>()
        var common: List<String>? = null
        for (domain in domains) {
            val key = GroupHosts.bestMatch(policies, domain)
            if (key == null) {
                if (automatic || stoppedAtDynamicMatcher) return emptyList()
                continue
            }
            val endpoints = checked.getOrPut(key) {
                val value = policies[key]
                val entries = value as? List<*> ?: listOf(value)
                if (entries.isEmpty() || entries.size > MAX_ROWS) return emptyList()
                entries.map { entry ->
                    val endpoint = inspect(entry, listener, preferH3)
                    if (endpoint.status != Status.SELECTABLE || endpoint.lossy || (automatic && !endpoint.privateDoh)) {
                        return emptyList()
                    }
                    checkNotNull(endpoint.label)
                }.distinct()
            }
            // One ordered selection cannot reproduce different per-node policies.
            if (common != null && common != endpoints) return emptyList()
            common = endpoints
        }
        return common.orEmpty()
    }

    private fun parseSingBoxDns(dns: Map<*, *>): Profile {
        val rawServers = dns["servers"] as? List<*> ?: return malformed
        val rows = mutableListOf<Row>()
        var truncated = false
        for (item in rawServers) {
            if (rows.size == MAX_ROWS) {
                truncated = true
                break
            }
            val serverMap = item as? Map<*, *>
            if (serverMap == null) {
                rows.add(Row(Category.SING_BOX, null, null, Status.INVALID))
                continue
            }
            val detour = (serverMap["detour"] as? String)?.trim().orEmpty()
            val isDirectDetour = detour.isEmpty() ||
                detour.equals("direct", ignoreCase = true) ||
                detour.equals("bypass", ignoreCase = true)

            val legacyAddress = (serverMap["address"] as? String)?.trim()
            if (!legacyAddress.isNullOrEmpty()) {
                if (!isDirectDetour) {
                    rows.add(Row(Category.SING_BOX, null, legacyAddress, Status.UNSAFE))
                } else {
                    val endpoint = inspect(legacyAddress, listener = null, preferH3 = false)
                    rows.add(Row(Category.SING_BOX, null, endpoint.label, endpoint.status))
                }
                continue
            }

            val type = (serverMap["type"] as? String)?.trim()?.lowercase().orEmpty()
            if (type in setOf("local", "dhcp")) {
                rows.add(Row(Category.SING_BOX, null, type, Status.LOCAL))
                continue
            }
            if (type == "fakeip" || type !in portableSchemes) {
                rows.add(Row(Category.SING_BOX, null, type.ifEmpty { null }, Status.UNSUPPORTED))
                continue
            }
            val host = (serverMap["server"] as? String)?.trim().orEmpty()
            if (host.isEmpty()) {
                rows.add(Row(Category.SING_BOX, null, null, Status.INVALID))
                continue
            }
            val port = (serverMap["server_port"] as? Number)?.toInt()
            val path = (serverMap["path"] as? String)?.trim()
            val formattedHost = if (':' in host && !host.startsWith("[")) "[$host]" else host
            val portSegment = if (port != null && port > 0) ":$port" else ""
            val pathSegment = when {
                type !in setOf("https", "h3") -> ""
                path.isNullOrEmpty() -> "/dns-query"
                path.startsWith("/") -> path
                else -> "/$path"
            }
            val candidateUrl = "$type://$formattedHost$portSegment$pathSegment"
            if (!isDirectDetour) {
                rows.add(Row(Category.SING_BOX, null, candidateUrl, Status.UNSAFE))
            } else {
                val endpoint = inspect(candidateUrl, listener = null, preferH3 = false)
                rows.add(Row(Category.SING_BOX, null, endpoint.label, endpoint.status))
            }
        }
        return Profile(rows, emptyList(), true, truncated)
    }

    private fun parseSurgeConfig(cleaned: String): Profile {
        val rows = mutableListOf<Row>()
        var truncated = false
        var sawDnsDirective = false
        var currentSection = ""
        for (rawLine in cleaned.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("//") || line.startsWith(";")) {
                continue
            }
            if (line.startsWith("[") && line.endsWith("]")) {
                currentSection = line.substring(1, line.length - 1).trim().lowercase()
                continue
            }
            if (currentSection != "general") continue
            val key = line.substringBefore('=', "").trim().lowercase()
            if (key != "doh-server" && key != "dns-server" && key != "encrypted-dns-server") continue
            sawDnsDirective = true
            val rawValues = line.substringAfter('=', "").split(',')
            for (token in rawValues) {
                val candidate = token.trim()
                if (candidate.isEmpty()) continue
                if (rows.size == MAX_ROWS) {
                    truncated = true
                    break
                }
                val endpoint = inspect(candidate, listener = null, preferH3 = false)
                rows.add(Row(Category.SURGE, null, endpoint.label, endpoint.status))
            }
        }
        if (!sawDnsDirective) return absent
        return Profile(rows, emptyList(), true, truncated)
    }

    private fun scanEmbeddedEncryptedDnsRows(text: String): List<Row> {
        val cleaned = text.removePrefix("\uFEFF")
        val seen = linkedSetOf<String>()
        val rows = ArrayList<Row>()
        for (match in embeddedEncryptedDnsRegex.findAll(cleaned)) {
            if (rows.size >= MAX_ROWS) break
            val rawCandidate = match.value.trimEnd(',', ';', ')', ']', '}', '.', '\'', '"')
            val inspected = inspect(rawCandidate, listener = null, preferH3 = false)
            val selectable = inspected.label?.takeIf { inspected.status == Status.SELECTABLE } ?: continue
            if (seen.add(selectable)) {
                rows.add(Row(Category.SCANNED, null, selectable, Status.SELECTABLE))
            }
        }
        return rows
    }

    private class Endpoint(
        val status: Status,
        val label: String? = null,
        val privateDoh: Boolean = false,
        val lossy: Boolean = false,
        val privateResolver: Boolean = false,
    )

    private fun safeText(s: String): Boolean = s.length <= MAX_ENDPOINT_LENGTH &&
        s.none { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() }

    /**
     * Normalizes Mihomo/Sing-box DNS endpoint notation while rejecting proxy-detour `#` tags
     * (such as `#PROXY`), credential userinfo (`@`), and lossy query strings (`?`).
     *
     * Supported direct Mihomo `#` flags:
     * - `#DIRECT`
     * - `#h3=true` / `#h3=false` (`h3=true` promotes `https://` to `h3://`)
     * - `#ecs=<ip-or-cidr>` / `#ecs-override=true|false`
     * - `#skip-cert-verify=false`
     */
    private fun normalizePortableEndpoint(input: String, preferH3: Boolean): String? {
        if (input.any { it == '?' || it == '@' }) return null
        var forceH3 = preferH3
        val withoutFragment = if ('#' in input) {
            val base = input.substringBefore('#').trim()
            val fragment = input.substringAfter('#').trim()
            if (base.isEmpty() || fragment.isEmpty()) return null
            for (rawParam in fragment.split('&')) {
                val param = rawParam.trim()
                if (param.isEmpty()) return null
                val lowerParam = param.lowercase()
                when {
                    lowerParam == "direct" -> Unit
                    lowerParam == "h3=true" -> forceH3 = true
                    lowerParam == "h3=false" -> forceH3 = false
                    lowerParam == "ecs-override=true" || lowerParam == "ecs-override=false" -> Unit
                    lowerParam == "skip-cert-verify=false" -> Unit
                    lowerParam.startsWith("ecs=") -> {
                        val ecsVal = param.substringAfter('=').trim()
                        if (!safeEcsValueRegex.matches(ecsVal)) return null
                    }
                    else -> return null
                }
            }
            base
        } else {
            input
        }

        if (!withoutFragment.contains("://")) return withoutFragment
        val rawScheme = withoutFragment.substringBefore("://").lowercase()
        val rest = withoutFragment.substringAfter("://")
        val normalizedScheme = when (rawScheme) {
            "doh" -> "https"
            "doh3" -> "h3"
            else -> if (rawScheme.endsWith("+local")) rawScheme.removeSuffix("+local") else rawScheme
        }
        val finalScheme = if (normalizedScheme == "https" && forceH3) "h3" else normalizedScheme
        return "$finalScheme://$rest"
    }

    /** Classify a resolver from the local policy projection without making it selectable. */
    internal fun status(raw: String): Status = inspect(raw, listener = null, preferH3 = false).status

    private fun inspect(raw: Any?, listener: String?, preferH3: Boolean = false): Endpoint {
        val input = (raw as? String)?.takeIf(::safeText)?.trim()?.takeIf { it.isNotEmpty() }
            ?: return Endpoint(Status.INVALID)
        val lower = input.lowercase()
        if (lower == "system" || lower == "local" || lower.startsWith("dhcp://") ||
            lower == "system://" || lower == "local://"
        ) {
            return Endpoint(Status.LOCAL, input)
        }
        val normalized = normalizePortableEndpoint(input, preferH3)
            ?: return Endpoint(Status.UNSAFE, input)
        if (ambiguousPathEscape.containsMatchIn(normalized)) return Endpoint(Status.UNSAFE, input)
        val normalizedLower = normalized.lowercase()
        val explicit = normalized.contains("://")
        if (explicit && normalizedLower.substringBefore("://") !in portableSchemes) {
            return Endpoint(Status.UNSUPPORTED, input)
        }
        val options = try {
            SingBoxDnsServerParser.parseGroupNodeDns(normalized, "group-dns-candidate")
        } catch (_: IllegalArgumentException) {
            return Endpoint(Status.INVALID, input)
        }
        val host = options.server?.lowercase()?.trimEnd('.') ?: return Endpoint(Status.INVALID, input)
        val ip = numericAddress(host)
        if (host == "localhost" || (ip != null && ip.isLoopbackAddress)) {
            val self = options.type in setOf("udp", "tcp") && matchesListener(listener, host, ip, options.server_port ?: 53)
            return Endpoint(if (self) Status.SELF_REFERENCE else Status.LOCAL, normalized)
        }
        if (host.endsWith(".localhost") || host.endsWith(".local") ||
            (ip != null && unsafeAddress(ip))
        ) {
            return Endpoint(Status.LOCAL, normalized)
        }
        if (host.contains('%') || (ip == null && ('.' !in host || ambiguousNumericHost.matches(host)))) {
            return Endpoint(Status.UNSAFE, input)
        }
        // An empty URI path means '/' in Mihomo, but '/dns-query' in sing-box.
        // Don't silently change the request path; require a path in the candidate.
        if (options.type in setOf("https", "h3") && options.path == null) {
            return Endpoint(Status.UNSUPPORTED, input)
        }
        val public = if (ip != null) ip in publicDohAddresses else publicDohDomains.any {
            host == it || host.endsWith(".$it")
        }
        val lossyFlags = input.substringAfter('#', "").split('&').any { it.trim().startsWith("ecs", ignoreCase = true) }
        return Endpoint(Status.SELECTABLE, normalized,
            privateDoh = options.type in setOf("https", "h3") && !public && !lossyFlags,
            lossy = lossyFlags, privateResolver = !public && !lossyFlags)
    }

    private fun numericAddress(host: String): InetAddress? =
        if (InetAddresses.isInetAddress(host)) InetAddresses.forString(host) else null

    private fun unsafeAddress(ip: InetAddress): Boolean {
        if (ip.isAnyLocalAddress || ip.isLinkLocalAddress || ip.isSiteLocalAddress || ip.isMulticastAddress) return true
        val bytes = ip.address
        val first = bytes[0].toInt() and 255
        val second = bytes[1].toInt() and 255
        return if (ip is Inet4Address) {
            first == 0 || first >= 240 || (first == 100 && second in 64..127) ||
                (first == 198 && second in 18..19)
        } else {
            first in 0xfc..0xfd || InetAddresses.isCompatIPv4Address(ip as java.net.Inet6Address)
        }
    }

    private fun matchesListener(raw: String?, host: String, ip: InetAddress?, port: Int): Boolean {
        val addr = raw?.trim()?.let(listenerAddress::matchEntire) ?: return false
        if (addr.groupValues[2].toIntOrNull() != port) return false
        val bind = addr.groupValues[1].removeSurrounding("[", "]").lowercase().trimEnd('.')
        if (bind.isEmpty() || bind == host) return true
        val bindIp = numericAddress(bind) ?: return false
        if (ip == null) return false
        // A family-specific wildcard covers only the corresponding loopback addresses.
        return bindIp == ip || (bindIp.isAnyLocalAddress && (bindIp is Inet4Address) == (ip is Inet4Address))
    }
}
