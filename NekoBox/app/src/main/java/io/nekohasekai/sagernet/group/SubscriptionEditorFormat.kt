package io.nekohasekai.sagernet.group

import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.fmt.AbstractBean
import io.nekohasekai.sagernet.fmt.toUniversalLink
import io.nekohasekai.sagernet.fmt.v2ray.StandardV2RayBean
import io.nekohasekai.sagernet.fmt.v2ray.VMessBean
import io.nekohasekai.sagernet.fmt.v2ray.hasAutomaticVlessXhttpEch
import io.nekohasekai.sagernet.ktx.parseConfigNodeLinks
import java.io.StringReader
import java.nio.charset.CharacterCodingException
import kotlinx.coroutines.CancellationException
import moe.matsuri.nb4a.proxy.anytls.AnyTLSBean
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okio.utf8Size
import org.yaml.snakeyaml.DumperOptions
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor
import org.yaml.snakeyaml.error.YAMLException
import org.yaml.snakeyaml.nodes.MappingNode
import org.yaml.snakeyaml.nodes.ScalarNode
import org.yaml.snakeyaml.representer.Representer

/** Local-only editing. Node lists never contain YAML, even when a retained YAML view exists. */
internal object SubscriptionEditorFormat {
    enum class Format { LINKS, YAML, JSON }
    data class Draft(val text: String, val format: Format, val yamlContext: String? = null)

    private val mappingKey = Regex("^(?:[^\\s\\[\\]{}:]+|\"[^\"]*\"|'[^']*')\\s*:(?!//)")
    private val limit = SubscriptionConfigFileStore.MAX_CONFIG_BYTES

    /** Cheap toolbar hint while the user is typing; actual conversion always probes the full draft. */
    fun lineFormat(line: String): Format? {
        val start = line.trimStart().removePrefix("\uFEFF").trimStart()
        return when {
            start.isBlank() || start.startsWith('#') || start.startsWith('%') ||
                start == "---" || start.startsWith("--- #") -> null
            start.startsWith('{') -> Format.YAML
            ':' !in start -> null // Neither a URI scheme nor a mapping key; includes Base64 rows.
            startsWithLink(start, 0, start.length) -> Format.LINKS
            mappingKey.containsMatchIn(start) -> Format.YAML
            else -> null
        }
    }

    fun bounded(text: String): String {
        require(text.length <= limit && (text.length <= limit / 3 || text.utf8Size() <= limit)) {
            "Configuration exceeds 8 MiB"
        }
        return text
    }

    internal fun yamlLoader() = LoaderOptions().apply {
        codePointLimit = 8 * 1024 * 1024
        maxAliasesForCollections = 8
        nestingDepthLimit = 20
        setAllowRecursiveKeys(false)
        isAllowDuplicateKeys = false
    }

    private fun yaml(loader: LoaderOptions = yamlLoader()): Yaml {
        val dumper = DumperOptions().apply { defaultFlowStyle = DumperOptions.FlowStyle.BLOCK }
        return Yaml(SafeConstructor(loader), Representer(dumper), dumper, loader)
    }

    private fun significant(text: String) = text.removePrefix("\uFEFF").lineSequence().map(String::trim)
        .filter { it.isNotEmpty() && !it.startsWith('#') }

    private fun Char.asciiLetter() = this in 'a'..'z' || this in 'A'..'Z'

    private fun startsWithLink(text: String, start: Int, end: Int): Boolean {
        if (start >= end || !text[start].asciiLetter()) return false
        var i = start + 1
        while (i < end) {
            val c = text[i]
            if (c == ':') return i + 2 < end && text[i + 1] == '/' && text[i + 2] == '/'
            if (!c.asciiLetter() && c !in '0'..'9' && c != '+' && c != '.' && c != '-') return false
            i++
        }
        return false
    }

    // Validate the entire decoded shape without creating a Regex matcher and a String per row.
    private fun isLinkDocument(text: String): Boolean {
        var found = false
        var start = 0
        while (start < text.length) {
            var end = start
            while (end < text.length && text[end] != '\r' && text[end] != '\n') end++
            while (start < end && text[start].isWhitespace()) start++
            if (start < end && text[start] != '#') {
                if (!startsWithLink(text, start, end)) return false
                found = true
            }
            start = end + 1
        }
        return found
    }

    // Accept the standard and URL-safe alphabets, including mixed alphabets in legacy snapshots.
    private val base64Values = IntArray(128) { -1 }.apply {
        "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/".forEachIndexed { value, char ->
            this[char.code] = value
        }
        this['-'.code] = 62
        this['_'.code] = 63
    }

    private fun unwrap(text: String): String? {
        // Callers bound the encoded text to 8 MiB. Decode into one buffer and use its written
        // range directly: MIME line breaks otherwise force a second, trimmed byte-array copy.
        val start = if (text.startsWith('\uFEFF')) 1 else 0
        val bytes = ByteArray((text.length - start) * 3 / 4)
        var size = 0
        var bits = 0
        var pending = 0
        var padded = false
        var i = start
        while (i < text.length) {
            // Full ASCII quartets dominate both MIME and unwrapped snapshots. Leave line
            // separators, mixed whitespace, padding and short tails to the scalar path.
            if (!padded && pending == 0 && i + 4 <= text.length) {
                val a = text[i].code
                val b = text[i + 1].code
                val c = text[i + 2].code
                val d = text[i + 3].code
                if ((a or b or c or d) < base64Values.size) {
                    val group = (base64Values[a] shl 18) or (base64Values[b] shl 12) or
                        (base64Values[c] shl 6) or base64Values[d]
                    if (group >= 0) {
                        bytes[size++] = (group ushr 16).toByte()
                        bytes[size++] = (group ushr 8).toByte()
                        bytes[size++] = group.toByte()
                        i += 4
                        continue
                    }
                }
            }
            val char = text[i++]
            val value = if (char.code < base64Values.size) base64Values[char.code] else -1
            if (value < 0) {
                when (char) {
                    '\r', '\n', ' ', '\t' -> continue
                    '=' -> padded = true
                    else -> return null
                }
            } else {
                if (padded) return null
                bits = (bits shl 6) or value
                pending += 6
                if (pending >= 8) {
                    pending -= 8
                    bytes[size++] = (bits ushr pending).toByte()
                }
            }
        }
        if (pending == 6) return null // One trailing sextet cannot encode a byte.
        val plain = String(bytes, 0, size, Charsets.UTF_8)
        // The platform decoder uses a replacement character for malformed input.
        // Only that uncommon case needs a second, strict decode; a literal U+FFFD is valid.
        if ('\uFFFD' in plain) {
            try {
                bytes.decodeToString(endIndex = size, throwOnInvalidSequence = true)
            } catch (_: CharacterCodingException) {
                return null
            }
        }
        return plain.removePrefix("\uFEFF").takeIf(::isLinkDocument)
    }

    /** A known node-list cache may be replaced; an opaque source or sideband cannot. */
    internal fun storedLinks(text: String): String? {
        bounded(text)
        val plain = text.removePrefix("\uFEFF")
        if (isLinkDocument(plain)) return text
        return if (':' !in plain) unwrap(plain) else null
    }

    /** Classify the current buffer rather than assuming its original format after a paste/edit. */
    fun edited(text: String, originalFormat: Format, yamlContext: String?): Draft {
        bounded(text)
        // Without either marker no line can classify as a URI or YAML. In particular,
        // a MIME paste needs no temporary String/Regex matcher for each encoded line.
        if (looksLikeJson(text) && !hasFlowProxies(text)) return Draft(text, Format.JSON)
        val hint = if (':' in text || '{' in text) significant(text).firstNotNullOfOrNull(::lineFormat) else null
        if (hint == null) unwrap(text)?.let { return Draft(it, Format.LINKS, yamlContext) }
        return Draft(text, hint ?: originalFormat, yamlContext)
    }

    internal fun looksLikeJson(text: String): Boolean = when (text.firstOrNull { !it.isWhitespace() && it != '\uFEFF' }) {
        '{', '[' -> true
        else -> false
    }

    private fun MappingNode.hasProxyKey() = value.any { (it.keyNode as? ScalarNode)?.value == "proxies" }

    /** Detect a root `proxies` key even if a flow mapping starts with another field. */
    internal fun hasFlowProxies(text: String): Boolean {
        if (!text.contains("proxies")) return false
        return try {
            (yaml().compose(StringReader(text)) as? MappingNode)?.hasProxyKey() == true
        } catch (_: YAMLException) {
            false
        }
    }

    /** Do not rewrite ordinary YAML/URI documents on load. Never expose an opaque legacy body. */
    suspend fun open(text: String, yamlContext: String? = null, preserveJsonGraph: Boolean = false): Draft {
        bounded(text)
        val first = significant(text).firstOrNull() ?: return Draft(text, Format.LINKS, yamlContext)
        if (startsWithLink(first, 0, first.length)) return openLinks(text, yamlContext)
        // A mapping key contains a colon outside the Base64 alphabet. Avoid allocating a
        // Base64 decode buffer proportional to the document before recognizing clear YAML.
        if (!looksLikeJson(text) && lineFormat(first) == Format.YAML) return Draft(text, Format.YAML)
        unwrap(text)?.let { return openLinks(it, yamlContext) }
        // Preserve original YAML, including flow mappings, directives, and leading comments.
        if (hasFlowProxies(text.removePrefix("\uFEFF"))) return Draft(text, Format.YAML)
        val nodes = RawUpdater.validateEditableConfig(text, preserveJsonGraph = preserveJsonGraph)
        if (looksLikeJson(text)) return Draft(text, Format.JSON)
        return nodeDocument(nodes, yamlContext)
    }

    // Ordinary links can contain vendor-specific parameters we cannot regenerate. Only migrate
    // documents containing a legacy envelope, and keep all other records verbatim when possible.
    private val commentOrEnvelope = Regex("""(?im)^[^\S\r\n]*#[^\r\n]*|(?<!\S)(sn://\S+)""")

    // The alphabetic prefix is case-insensitive. Search the literal suffix with String.indexOf
    // so ordinary multi-MiB documents need no case folding at each character.
    private fun hasEnvelopePrefix(text: String, suffix: String): Boolean {
        var i = text.indexOf(suffix)
        while (i >= 0) {
            if (i > 0 && text[i - 1].equals('s', ignoreCase = true)) return true
            i = text.indexOf(suffix, i + suffix.length)
        }
        return false
    }

    /** Open an already bounded link document (including decoded [storedLinks] results). */
    internal suspend fun openLinks(text: String, retained: String?): Draft {
        val draft = Draft(text, Format.LINKS, retained)
        if (!hasEnvelopePrefix(text, "n://") && !hasEnvelopePrefix(text, "N://")) return draft
        val plain = text.removePrefix("\uFEFF")
        var copied = 0
        val result = StringBuilder()
        for (match in commentOrEnvelope.findAll(plain)) {
            if (match.groups[1] == null) continue
            val node = readLinks(match.value).single()
            val link = checkedLink(node) ?: return Draft(writeYaml(readLinks(plain), retained), Format.YAML)
            result.append(plain, copied, match.range.first).append(link)
            require(result.length <= limit)
            copied = match.range.last + 1
        }
        if (copied == 0) return draft
        result.append(plain, copied, plain.length)
        // Reject mixed/malformed tails atomically; never manufacture a usable prefix.
        val normalized = bounded(result.toString())
        readLinks(normalized)
        return draft.copy(text = normalized)
    }

    internal suspend fun nodeDocument(nodes: List<AbstractBean>, retained: String? = null): Draft = try {
        Draft(writeLinks(nodes), Format.LINKS, retained)
    } catch (_: UnsupportedConversion) {
        Draft(writeYaml(nodes, retained), Format.YAML)
    }

    internal class UnsupportedConversion(val count: Int) :
        IllegalArgumentException("No lossless node link for node(s)")

    suspend fun convert(
        draft: Draft, sidebandOverrides: Map<String, Any?> = emptyMap(), readTemplate: () -> String,
    ): Draft = when (draft.format) {
        Format.JSON -> error("Native JSON is edited as a complete document")
        Format.YAML -> {
            val source = readYaml(draft.text)
            Draft(writeLinks(source.nodes), Format.LINKS,
                bounded(GroupYamlDocument.overlaySidebands(draft.text, sidebandOverrides.filterValues { it == null })))
        }
        Format.LINKS -> {
            val nodes = readLinks(draft.text)
            Draft(writeYaml(nodes, draft.yamlContext, readTemplate, sidebandOverrides), Format.YAML)
        }
    }

    /** Strictly validate the edited face; for links rebuild retained YAML against the current nodes. */
    suspend fun prepare(draft: Draft, sidebandOverrides: Map<String, Any?> = emptyMap()): Draft = when (draft.format) {
        Format.JSON -> draft.also { RawUpdater.validateEditableConfig(it.text, preserveJsonGraph = true) }
        Format.YAML -> draft.copy(text = bounded(GroupYamlDocument.overlaySidebands(draft.text, sidebandOverrides)))
            .also { readYaml(it.text) }
        Format.LINKS -> {
            val normalized = openLinks(draft.text, draft.yamlContext)
            if (normalized.format == Format.YAML) prepare(normalized, sidebandOverrides) else {
                val nodes = readLinks(normalized.text)
                normalized.copy(yamlContext = draft.yamlContext?.let {
                    writeYaml(nodes, it, sidebandOverrides = sidebandOverrides, keepSettingsOnly = true)
                        .takeUnless { yaml -> yaml.trim() == "{}" }
                })
            }
        }
    }

    /** Refresh the view without regenerating nodes or flattening ordered YAML policies. */
    fun overlay(draft: Draft, sidebands: Map<String, Any?>): Draft = when (draft.format) {
        Format.JSON -> draft
        Format.YAML -> draft.copy(text = bounded(GroupYamlDocument.overlaySidebands(draft.text, sidebands)))
        Format.LINKS -> draft.copy(yamlContext = (draft.yamlContext?.let { GroupYamlDocument.overlaySidebands(it, sidebands) }
            ?: GroupHosts.dump(sidebands.filterValues { it != null })).takeUnless { it.trim() == "{}" }?.let(::bounded))
    }

    private suspend fun readLinks(text: String): List<AbstractBean> {
        bounded(text)
        return parseConfigNodeLinks(text.removePrefix("\uFEFF")).also { check(it.isNotEmpty()) }
    }

    private data class YamlSource(val rows: List<*>, val nodes: List<AbstractBean>)

    private suspend fun readYaml(text: String): YamlSource {
        bounded(text)
        val root = yaml().load<Any?>(text.removePrefix("\uFEFF")) as? Map<*, *> ?: error("Expected YAML mapping")
        val rows = root["proxies"] as? List<*> ?: error("Missing YAML proxies")
        val nodes = RawUpdater.validateEditableConfig(text)
        // The subscription importer tolerates some explicitly unsupported YAML types. An editor
        // conversion must instead leave the document intact rather than silently omit those nodes.
        if (rows.size != nodes.size) throw UnsupportedConversion(rows.size - nodes.size)
        return YamlSource(rows, nodes)
    }

    private fun normalizeAlpn(text: String?) = text.orEmpty().split(',', '\n', '\r')
        .map(String::trim).filter(String::isNotEmpty).joinToString(",")

    private fun AbstractBean.normalizedForComparison(): AbstractBean = when (this) {
        is AnyTLSBean -> (clone() as AnyTLSBean).apply {
            alpn = normalizeAlpn(alpn)
            // Both represent the same default handshake in the AnyTLS outbound.
            utlsFingerprint = utlsFingerprint?.trim().orEmpty().ifEmpty { "chrome" }
        }
        is StandardV2RayBean -> (clone() as StandardV2RayBean).apply {
            alpn = normalizeAlpn(alpn)
            if (this is VMessBean && isVLESS && vlessEncryption.isNullOrEmpty()) vlessEncryption = "none"
        }
        else -> this
    }

    internal fun sameNode(a: AbstractBean, b: AbstractBean): Boolean = a.name == b.name &&
        (a == b || a.javaClass == b.javaClass && a.normalizedForComparison() == b.normalizedForComparison())

    internal fun standardLink(entity: ProxyEntity): String? = exportNodeLink(entity, allowNekoEch = false)

    private fun exportNodeLink(entity: ProxyEntity, allowNekoEch: Boolean): String? {
        val nekoEch = allowNekoEch && (entity.requireBean() as? StandardV2RayBean)?.hasAutomaticVlessXhttpEch() == true
        if (!entity.haveLink() || (!nekoEch && !entity.haveStandardLink())) return null
        // Reuse the same public node-link encoder used by clipboard/file exports. The round-trip
        // check below rejects any encoder projection that would silently discard editor state.
        val link = entity.exportLink(false, null, allowNekoEch)
        return link.takeIf {
            startsWithLink(it, 0, it.length) && '\r' !in it && '\n' !in it &&
                !it.startsWith("sn://", ignoreCase = true)
        }
    }

    /** Generated native envelopes and explicit ECH extensions need a compatibility notice. */
    internal fun hasNekoSpecificLink(text: String): Boolean = text.lineSequence().any { line ->
        line.startsWith("sn://") || line.startsWith("vless://") && line.contains("neko-ech=auto") &&
            line.substringBefore('#').substringAfter('?', "").splitToSequence('&').any { it == "neko-ech=auto" }
    }

    private suspend fun checkedLink(node: AbstractBean): String? = try {
        exportNodeLink(ProxyEntity().putBean(node), allowNekoEch = true)?.takeIf {
            parseConfigNodeLinks(it).singleOrNull()?.let { parsed -> sameNode(node, parsed) } == true
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    private suspend fun writeLinks(nodes: List<AbstractBean>): String = buildString {
        var bytes = 0L
        var unsupported = 0
        for (node in nodes) {
            currentCoroutineContext().ensureActive()
            val link = checkedLink(node)
            if (link == null) {
                unsupported++
                continue
            }
            bytes += link.utf8Size() + 1L
            require(bytes <= limit)
            appendLine(link)
        }
        if (unsupported != 0) throw UnsupportedConversion(unsupported)
    }

    private suspend fun writeYaml(
        nodes: List<AbstractBean>, retained: String?, readTemplate: (() -> String)? = null,
        sidebandOverrides: Map<String, Any?> = emptyMap(), keepSettingsOnly: Boolean = false,
    ): String {
        val retainedRoot = retained?.let {
            bounded(it)
            yaml().load<Any?>(it.removePrefix("\uFEFF")) as? Map<*, *> ?: error("Expected retained YAML mapping")
        }
        val fragment = retainedRoot?.takeIf { it.isNotEmpty() && it.keys.all { key -> key == "dns" || key == "hosts" } }
        // A settings-only sidecar owns no nodes. Saving the link face must not turn it
        // into a second node document (some link types have no portable YAML row).
        if (keepSettingsOnly && fragment != null) return bounded(GroupYamlDocument.overlaySidebands(checkNotNull(retained), sidebandOverrides))
        val previous = if (retained != null && fragment == null) readYaml(retained) else null
        if (retained != null && previous != null && previous.nodes.size == nodes.size &&
            previous.nodes.indices.all { sameNode(previous.nodes[it], nodes[it]) }
        ) return bounded(GroupYamlDocument.overlaySidebands(retained, sidebandOverrides))

        // Keep provider-specific YAML options on unchanged nodes, even after reordering the links.
        val oldRows = mutableMapOf<Pair<String?, AbstractBean>, ArrayDeque<Any?>>()
        previous?.nodes?.forEachIndexed { index, node ->
            currentCoroutineContext().ensureActive()
            oldRows.getOrPut(node.name to node.normalizedForComparison()) { ArrayDeque() }.addLast(previous.rows[index])
        }
        val proxies = nodes.map { node ->
            currentCoroutineContext().ensureActive()
            @Suppress("UNCHECKED_CAST") // All retained rows passed the strict Clash importer.
            (oldRows[node.name to node.normalizedForComparison()]?.removeFirstOrNull() as? Map<String, Any?>)
                ?: yamlRow(node)
        }
        val result = bounded(if (previous == null && readTemplate != null) {
            GroupYamlDocument.render(readTemplate(), proxies, editor = true, retainedFields = fragment.orEmpty(),
                sidebandOverrides = sidebandOverrides)
        } else {
            // Replace the existing slot without moving DNS across the header boundary. A
            // retained sideband-only fragment gets its proxies appended after its settings.
            val root = linkedMapOf<Any?, Any?>().apply { retainedRoot?.let(::putAll) }
            root["proxies"] = proxies
            val templateDns = retained != null && "dns" !in sidebandOverrides &&
                GroupYamlDocument.hasTemplateDns(retained, root["dns"])
            GroupYamlDocument.applySidebands(root, sidebandOverrides)
            GroupYamlDocument.dump(root, templateDns)
        })
        val roundTrip = readYaml(result).nodes
        check(nodes.size == roundTrip.size && nodes.indices.all { sameNode(nodes[it], roundTrip[it]) }) {
            "Nodes changed during YAML conversion"
        }
        return result
    }

    private suspend fun yamlRow(node: AbstractBean): Map<String, Any> {
        // Use portable Clash fields when possible; the local raw record is the lossless fallback
        // for Ninja/Oppa, uncommon transports, and otherwise unrepresentable connection options.
        val native = GroupYamlExport.convertLocal(node)?.apply {
            put("name", node.name.orEmpty())
            // Preserve implicit SNI in the editor without changing public YAML export defaults.
            if (node is StandardV2RayBean && node.hasAutomaticVlessXhttpEch() && node.sni.isNullOrBlank()) {
                remove("servername")
            }
        }
        if (native != null) {
            val parsed = try {
                RawUpdater.validateEditableConfig(bounded(yaml().dump(mapOf("proxies" to listOf(native))))).singleOrNull()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (parsed != null && sameNode(node, parsed)) return native
        }
        return linkedMapOf("name" to node.name.orEmpty(), "type" to "nekopro", "uri" to node.toUniversalLink())
    }
}

/** Normalized explicit DNS at editor open/save; null means do not touch the existing group choice. */
internal object SubscriptionEditorDns {
    fun text(draft: SubscriptionEditorFormat.Draft): String =
        (if (draft.format == SubscriptionEditorFormat.Format.YAML) draft.text else draft.yamlContext)
            ?.takeIf { "dns" in it }
            ?.let { LocalDnsHeader.inspect(it).toEditorText() }.orEmpty()

    fun change(initial: String, draft: SubscriptionEditorFormat.Draft): String? = text(draft).takeIf { it != initial }
}
