package io.nekohasekai.sagernet.backup

import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.group.GroupDnsPolicy
import io.nekohasekai.sagernet.group.GroupHosts
import moe.matsuri.nb4a.SingBoxDnsServerParser

/** Migrate the representable subset of the pre26 DNS editors and normalized import snapshots. */
internal object LegacyDnsBackup {
    private const val NODE = "proxy-server-nameserver"
    private const val DIRECT = "direct-nameserver"
    private const val BOOTSTRAP = "default-nameserver"
    private val scopedKeys = setOf(GroupDnsPolicy.POLICY, GroupDnsPolicy.SERVER_POLICY, NODE, BOOTSTRAP)

    fun apply(group: ProxyGroup, direct: String, privateDns: String, hosts: String, imported: String, rewrite: Boolean) {
        fun unsupported(field: String): Nothing = throw LegacyBackupException("Unsupported pre26 DNS $field; no data was changed")
        fun document(text: String, field: String): Map<*, *> = try {
            GroupHosts.loadDocument(text)
        } catch (_: IllegalArgumentException) {
            unsupported(field)
        }
        fun endpoints(value: Any?, field: String): List<String> {
            val values = when (value) {
                null -> return emptyList()
                is String -> listOf(value)
                is List<*> -> value
                else -> unsupported(field)
            }
            if (values.size !in 1..16) unsupported(field)
            return values.map {
                (it as? String)?.trim()?.takeIf(String::isNotEmpty) ?: unsupported(field)
            }.distinct()
        }
        fun editorList(text: String, field: String) = if (text.isBlank() || text.trim() == "{}") emptyList()
            else endpoints(text.trim().split(Regex("[\\r\\n,]+")), field)

        val snapshot = document(imported, "snapshot")
        if (snapshot.keys.any { it != "hosts" && it != "dns" }) unsupported("snapshot fields")
        val dns = if (snapshot.containsKey("dns")) snapshot["dns"] as? Map<*, *> ?: unsupported("snapshot") else emptyMap<Any, Any>()
        val custom = document(privateDns, "domain policy")
        val flatPrivate = custom.keys.none { it == "dns" || it in scopedKeys }
        val privateFields = when {
            custom.containsKey("dns") -> {
                if (custom.size != 1) unsupported("domain policy")
                custom["dns"] as? Map<*, *> ?: unsupported("domain policy")
            }
            flatPrivate -> emptyMap<Any, Any>()
            else -> custom
        }
        if (privateFields.keys.any { it !in scopedKeys } ||
            (flatPrivate && custom.keys.any { it == DIRECT || it in setOf("enable", "listen", "nameserver", "use-hosts") })) {
            unsupported("domain or bootstrap policy")
        }
        if (dns.keys.any { it !in scopedKeys && it != DIRECT }) unsupported("snapshot DNS fields")
        if (dns.values.any { it == null } || privateFields.values.any { it == null }) unsupported("empty DNS field")

        fun policy(text: String, field: String) = try {
            GroupDnsPolicy.parse(text)
        } catch (_: IllegalArgumentException) {
            unsupported(field)
        }
        val inherited = policy(GroupHosts.dump(mapOf("dns" to dns - DIRECT)), "snapshot domain policy")
        val explicit = policy(privateDns, "domain policy")
        val manual = editorList(group.outboundDns.orEmpty(), "node resolver")
        val importedNode = inherited.servers.distinct()
        val privateNode = explicit.servers.distinct()
        val node = when {
            manual.isNotEmpty() -> manual
            privateFields.containsKey(NODE) -> privateNode
            else -> importedNode
        }
        // pre26 independently stores the snapshot and editor. Do not replace a masked
        // nonempty policy when the target cannot restore both layers on subsequent edits.
        val rules = if (privateDns.isNotBlank()) explicit.rules else inherited.rules
        val serverRules = if (privateDns.isNotBlank()) explicit.serverRules else inherited.serverRules
        val bootstrap = explicit.bootstrap.ifEmpty { inherited.bootstrap }
        if ((inherited.rules.isNotEmpty() && inherited.rules != rules) ||
            (inherited.serverRules.isNotEmpty() && inherited.serverRules != serverRules) ||
            (inherited.bootstrap.isNotEmpty() && inherited.bootstrap != bootstrap)) unsupported("overlapping policy overrides")
        if (bootstrap.isNotEmpty() && rules.isEmpty() && serverRules.isEmpty() && node.isEmpty()) unsupported("standalone bootstrap")
        // The standalone manual slot uses dns-direct for endpoint hostnames. Only the
        // scoped policy slot can associate the fallback list with its own bootstrap.
        if (bootstrap.isNotEmpty() && manual.isNotEmpty()) unsupported("manual resolver with scoped bootstrap")
        val manualDirect = editorList(direct, "direct resolver")
        val importedDirect = endpoints(dns[DIRECT], "snapshot direct resolver")
        val effectiveDirect = manualDirect.ifEmpty { importedDirect }
        // A single current slot cannot preserve two different settings from the source archive.
        if (listOf(importedNode, privateNode).any { it.isNotEmpty() && it != node } ||
            (importedDirect.isNotEmpty() && importedDirect != effectiveDirect)) unsupported("overlapping resolver overrides")
        try {
            node.forEach { SingBoxDnsServerParser.parseGroupNodeDns(it, "backup") }
            effectiveDirect.forEach {
                require(it.none { ch -> ch in "?#@" })
                SingBoxDnsServerParser.parse(it, "backup", strict = true)
            }
        } catch (_: Exception) {
            unsupported("resolver endpoint")
        }
        val inheritedHosts = snapshot["hosts"]?.let { GroupHosts.dump(it) }
        try {
            if (hosts.isNotBlank() && inheritedHosts != null &&
                GroupHosts.parseHosts(hosts) != GroupHosts.parseHosts(inheritedHosts)) unsupported("overlapping Hosts overrides")
            group.hostsOverride = hosts.takeIf(String::isNotBlank) ?: inheritedHosts
            group.hostsOverride?.let(GroupHosts::parseHosts)
        } catch (error: LegacyBackupException) {
            throw error
        } catch (_: IllegalArgumentException) {
            unsupported("Hosts mapping")
        }
        group.outboundDns = node.takeIf { manual.isNotEmpty() }?.joinToString("\n")
        group.dohOverride = if (rules.isNotEmpty() || serverRules.isNotEmpty() || bootstrap.isNotEmpty()) {
            GroupDnsPolicy(rules, serverRules, node.takeIf { manual.isEmpty() }.orEmpty(), bootstrap).toEditorText()
        } else node.takeIf { manual.isEmpty() && it.isNotEmpty() }?.joinToString("\n")
        group.directDnsOverride = effectiveDirect.takeIf(List<String>::isNotEmpty)?.joinToString("\n")
        group.rewriteHosts = rewrite
    }
}
