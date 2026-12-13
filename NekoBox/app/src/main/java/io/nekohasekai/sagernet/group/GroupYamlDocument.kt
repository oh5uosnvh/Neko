package io.nekohasekai.sagernet.group

import java.io.StringReader
import java.util.IdentityHashMap
import okio.ByteString.Companion.decodeBase64
import okio.ByteString.Companion.encodeUtf8
import org.yaml.snakeyaml.DumperOptions
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor
import org.yaml.snakeyaml.error.YAMLException
import org.yaml.snakeyaml.nodes.MappingNode
import org.yaml.snakeyaml.nodes.Node
import org.yaml.snakeyaml.nodes.ScalarNode
import org.yaml.snakeyaml.nodes.SequenceNode
import org.yaml.snakeyaml.nodes.Tag
import org.yaml.snakeyaml.representer.Representer

internal object GroupYamlDocument {
    private val reservedNames = setOf("DIRECT", "REJECT", "REJECT-DROP", "PASS", "PASS-RULE", "COMPATIBLE", "GLOBAL")
    private val numberedName = Regex("(?:\\s[0-9]+|^[0-9]+-.*)$")
    private const val scheme = "[a-zA-Z][a-zA-Z0-9+.-]*://"
    private val linkStart = Regex("^$scheme")
    private val linkSeparator = Regex("\\s+(?=$scheme)")

    fun linkScheme(text: String): String? = linkStart.find(text)?.value?.dropLast(3)?.lowercase()

    /** Inspect nodes without constructing values. Only the original text is written to the file. */
    fun originalClashYaml(source: String): String? {
        val root = try {
            Yaml(sourceLoader()).compose(StringReader(source.removePrefix("\uFEFF"))) as? MappingNode
        } catch (_: YAMLException) {
            null
        } ?: return null
        return source.takeIf { hasClashFields(root) }
    }

    private fun hasClashFields(root: MappingNode): Boolean {
        // A merge may alias its own mapping. Visit each node once by identity.
        val seen = IdentityHashMap<Node, Boolean>()
        val pending = ArrayDeque<Node>().apply { add(root) }
        while (pending.isNotEmpty()) {
            val node = pending.removeLast()
            if (seen.put(node, true) != null) continue
            when (node) {
                is MappingNode -> for (entry in node.value) {
                    val key = entry.keyNode
                    val value = entry.valueNode
                    when ((key as? ScalarNode)?.value) {
                        "proxies", "proxy-groups" -> if (value is SequenceNode) return true
                        "proxy-providers" -> if (value is MappingNode) return true
                        // Merges can supply Clash declarations at the root.
                        else -> if (key.tag == Tag.MERGE) pending.add(value)
                    }
                }
                is SequenceNode -> pending.addAll(node.value)
            }
        }
        return false
    }

    private fun sourceLoader() = LoaderOptions().apply {
        codePointLimit = 8 * 1024 * 1024
        nestingDepthLimit = 40
        maxAliasesForCollections = 50
    }

    /** A stored link feed can be plain text or wrapped in standard / URL-safe Base64. */
    fun sourceLinks(source: String): Sequence<String>? {
        fun lines(text: String) = text.removePrefix("\uFEFF").lineSequence().map(String::trim)
            .filter { it.isNotEmpty() && !it.startsWith('#') }

        val direct = lines(source)
        val first = direct.firstOrNull() ?: return null
        if (linkStart.containsMatchIn(first)) return direct.flatMap { it.splitToSequence(linkSeparator) }
        val decoded = source.removePrefix("\uFEFF").decodeBase64()?.utf8() ?: return null
        val wrapped = lines(decoded)
        if (!linkStart.containsMatchIn(wrapped.firstOrNull().orEmpty())) return null
        return wrapped.flatMap { it.splitToSequence(linkSeparator) }
    }

    fun render(
        template: String?, generated: List<Map<String, Any?>>, editor: Boolean = false,
        retainedFields: Map<*, *> = emptyMap<Any?, Any?>(),
        sidebandOverrides: Map<String, Any?> = emptyMap(),
        visibleGroupOnly: Boolean = false,
    ): String {
        val config = readTemplate(template)
        val nodes = if (visibleGroupOnly) emptyList() else config.objects("proxies")
        val groups = config.objects("proxy-groups")
        if (editor) {
            // Unlike a standalone export, the editor can apply this text back to the group.
            // Never add template nodes or rename user nodes behind its back.
            check(nodes.isEmpty()) { "The editor requires an empty template proxies slot" }
            config["proxies"] = generated
            for (key in listOf("dns", "hosts")) {
                if (retainedFields.containsKey(key)) config[key] = retainedFields[key]
            }
        } else {
            val names = reservedNames + nodes.mapNotNull { it["name"] as? String } +
                groups.mapNotNull { it["name"] as? String }
            val unique = uniqueNames(generated.map { it.getValue("name") as String }, names)
            config["proxies"] = nodes + generated.mapIndexed { index, proxy ->
                proxy.toMutableMap().apply { put("name", unique[index]) }
            }
        }

        val allowed = if (visibleGroupOnly) {
            config.remove("proxy-providers")
            reservedNames + groups.mapNotNull { it["name"] as? String } +
                (config["proxies"] as? List<*>).orEmpty().mapNotNull { (it as? Map<*, *>)?.get("name") as? String }
        } else null
        val exportedNames = (config["proxies"] as? List<*>).orEmpty()
            .mapNotNull { (it as? Map<*, *>)?.get("name") as? String }
        for (group in groups) {
            if (allowed != null) {
                val members = group["proxies"] as? List<*>
                if (members != null) group["proxies"] = members.filter { it in allowed }
                group.remove("use")
                group.remove("include-all-providers")
                if (group.remove("include-all") == true) group["include-all-proxies"] = true
            }
            val slot = group.isEmptyList("proxies") && group.isEmptyList("use") &&
                listOf("include-all", "include-all-proxies", "include-all-providers").none(group::containsKey)
            // Leave filtered and provider-backed groups to Mihomo's own expansion semantics.
            val canExpand = !editor && (group["proxies"] == null || group["proxies"] is List<*>) &&
                group.isEmptyList("use") &&
                listOf("include-all", "include-all-providers").none { group[it] == true } &&
                listOf("filter", "exclude-filter", "exclude-type").none { (group[it] as? String)?.isNotEmpty() == true }
            if (canExpand && (slot || group["include-all-proxies"] == true)) {
                val members = (group["proxies"] as? List<*>).orEmpty()
                group["proxies"] = members + exportedNames
                group.remove("include-all-proxies")
            } else if (slot) {
                group["include-all-proxies"] = true
            }
        }
        // Template DNS is portable configuration, not evidence of an imported group policy.
        // Do not label retained or explicitly supplied DNS as template data (even if equal).
        val templateDns = editor && "dns" !in retainedFields && "dns" !in sidebandOverrides
        if (editor && "hosts" !in retainedFields) config.remove("hosts")
        applySidebands(config, sidebandOverrides)
        if (editor) putDnsBeforeProxies(config)
        return dump(config, templateDns)
    }

    private const val TEMPLATE_DNS = "# NekoBox editor template DNS: "

    private fun dnsFingerprint(dns: Map<*, *>) = GroupHosts.dump(dns).encodeUtf8().sha256().hex()

    // Persist the origin without adding a Mihomo key or depending on the current template.
    // A real edit to the DNS mapping invalidates the marker; node-only edits do not.
    fun hasTemplateDns(source: String, dns: Any?): Boolean = dns is Map<*, *> &&
        source.removePrefix("\uFEFF").take(TEMPLATE_DNS.length + 65).lineSequence().first().let {
            it.startsWith(TEMPLATE_DNS) && it.removePrefix(TEMPLATE_DNS) == dnsFingerprint(dns)
        }

    fun dump(root: Map<*, *>, templateDns: Boolean): String {
        val dns = root["dns"] as? Map<*, *>
        val header = if (templateDns && dns != null) "$TEMPLATE_DNS${dnsFingerprint(dns)}\n" else ""
        return header + GroupHosts.dump(root)
    }

    fun overlaySidebands(source: String, sidebands: Map<String, Any?>): String {
        if (sidebands.isEmpty()) return source
        val cleaned = source.removePrefix("\uFEFF")
        val root = GroupHosts.loadDocument(cleaned)
        val templateDns = hasTemplateDns(cleaned, root["dns"])
        val keys = root.keys.toList()
        val dnsAfterProxies = sidebands["dns"] != null && "proxies" in root &&
            keys.indexOf("dns") > keys.indexOf("proxies")
        if (!(templateDns && "dns" in sidebands) && !dnsAfterProxies &&
            sidebands.all { (key, value) -> if (value == null) key !in root else orderedEquals(root[key], value) }
        ) return source
        return dump(root.toMutableMap().also { applySidebands(it, sidebands) }, templateDns && "dns" !in sidebands)
    }

    private fun orderedEquals(old: Any?, new: Any?): Boolean = when {
        old is Map<*, *> && new is Map<*, *> -> old.size == new.size &&
            old.entries.zip(new.entries).all { (a, b) -> a.key == b.key && orderedEquals(a.value, b.value) }
        old is List<*> && new is List<*> -> old.size == new.size && old.indices.all { orderedEquals(old[it], new[it]) }
        else -> old == new
    }

    internal fun <K> applySidebands(config: MutableMap<K, Any?>, sidebands: Map<String, Any?>) {
        for ((key, value) in sidebands) {
            @Suppress("UNCHECKED_CAST") // YAML root keys can be heterogeneous, sideband keys are always strings.
            val field = key as K
            if (value == null) config.remove(field) else config[field] = value
        }
        if (sidebands["dns"] != null) putDnsBeforeProxies(config)
    }

    /** Keep new/explicitly overlaid editor DNS above the node-list boundary. */
    internal fun <K> putDnsBeforeProxies(root: MutableMap<K, Any?>) {
        val keys = root.keys.toList()
        val dns = keys.indexOfFirst { it == "dns" }
        val proxies = keys.indexOfFirst { it == "proxies" }
        if (proxies < 0 || dns <= proxies) return
        val reordered = linkedMapOf<K, Any?>()
        for ((key, value) in root) {
            if (key == "proxies") reordered[keys[dns]] = root[keys[dns]]
            if (key != "dns") reordered[key] = value
        }
        root.clear()
        root.putAll(reordered)
    }

    private fun Map<Any?, Any?>.isEmptyList(key: String) = when (val value = this[key]) {
        null -> true
        is List<*> -> value.isEmpty()
        else -> false
    }

    private fun readTemplate(template: String?): MutableMap<String, Any?> {
        if (template == null) return linkedMapOf()
        val loader = LoaderOptions().apply {
            codePointLimit = 256 * 1024
            nestingDepthLimit = 20
            maxAliasesForCollections = 0
            isAllowDuplicateKeys = false
        }
        val dumper = DumperOptions()
        val root = try {
            Yaml(SafeConstructor(loader), Representer(dumper), dumper, loader)
                .load<Any?>(template.removePrefix("\uFEFF")) as? Map<*, *>
        } catch (_: YAMLException) {
            null
        } ?: error("Invalid YAML export template")
        val config = linkedMapOf<String, Any?>()
        root.forEach { (key, value) ->
            check(key is String && key.isNotBlank()) { "Invalid YAML export template key" }
            config[key] = value
        }
        return config
    }

    private fun MutableMap<String, Any?>.objects(key: String): List<MutableMap<Any?, Any?>> {
        val value = this[key] ?: return emptyList()
        check(value is List<*>) { "Invalid YAML export template list" }
        return value.map {
            check(it is Map<*, *>) { "Invalid YAML export template entry" }
            it.toMutableMap()
        }.also { this[key] = it }
    }

    private fun uniqueNames(baseNames: List<String>, reserved: Set<String>): List<String> {
        val counts = baseNames.groupingBy { it }.eachCount()
        val used = reserved.toMutableSet().apply { addAll(counts.keys) }
        val next = mutableMapOf<String, Int>()
        return baseNames.map { base ->
            if (counts.getValue(base) == 1 && base !in reserved) return@map base
            var index = next[base] ?: 1
            val numbered = numberedName.containsMatchIn(base)
            var candidate: String
            do {
                candidate = if (numbered) "$index-$base" else "$base ${index.toString().padStart(2, '0')}"
                index++
            } while (!used.add(candidate))
            next[base] = index
            candidate
        }
    }
}
