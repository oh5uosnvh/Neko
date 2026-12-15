package io.nekohasekai.sagernet.ui

import com.google.gson.JsonParser
import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import io.nekohasekai.sagernet.group.ClashDnsCandidates
import io.nekohasekai.sagernet.group.GroupDnsPolicy
import io.nekohasekai.sagernet.group.GroupHosts
import io.nekohasekai.sagernet.group.GroupYamlSidebands
import io.nekohasekai.sagernet.group.SubscriptionConfigFileStore
import io.nekohasekai.sagernet.group.StoredSubscriptionConfig
import io.nekohasekai.sagernet.group.SubscriptionEditorFormat.Format
import java.io.StringReader
import org.yaml.snakeyaml.DumperOptions
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor
import org.yaml.snakeyaml.representer.Representer

/** DNS candidates come only from the active local YAML view, never from a union of sources. */
internal fun GroupDnsPolicy.localDnsCandidates(): ClashDnsCandidates.Profile? {
    if (rules.isEmpty()) return null
    val rows = rules.flatMap { (pattern, chain) ->
        chain.map { endpoint -> ClashDnsCandidates.Row(ClashDnsCandidates.Category.POLICY, pattern, endpoint,
            ClashDnsCandidates.status(endpoint)) }
    }
    val selectableRules = rules.mapValues { (_, chain) -> chain.filter {
        ClashDnsCandidates.status(it) == ClashDnsCandidates.Status.SELECTABLE
    } }.filterValues { it.isNotEmpty() }
    return ClashDnsCandidates.Profile(rows, emptyList(), hasDns = true, truncated = false,
        smart = rows.mapNotNull { it.selectable }.distinct(), privatePolicy = GroupDnsPolicy(rules = selectableRules))
}
/** Local Clash/Mihomo document, or the settings-only sidecar of an open links editor. */
internal class LocalGroupDnsSource private constructor(val text: String, val inlineNodes: List<String>,
                                                       private val dns: Map<*, *>?, val sidebands: GroupYamlSidebands) {
    fun matchingHosts(nodeAddresses: () -> Collection<String>): Boolean {
        val mappings = sidebands.hostsProjection(forRuntime = true)
        return mappings.isNotEmpty() && GroupHosts.nodeRelevantHosts(mappings, nodeAddresses()).isNotEmpty()
    }
    fun dnsCandidates(nodeAddresses: Collection<String> = inlineNodes): ClashDnsCandidates.Profile? = dns?.let {
        ClashDnsCandidates.inspectLocalDns(it, nodeAddresses).takeIf { profile -> profile.rows.isNotEmpty() }
    }

    fun matchingDnsPolicy(nodeAddresses: () -> Collection<String>): ClashDnsCandidates.Profile? {
        val section = dns ?: return null
        if (section["enable"] == false || listOf(GroupDnsPolicy.POLICY, GroupDnsPolicy.SERVER_POLICY)
                .none { (section[it] as? Map<*, *>)?.isNotEmpty() == true }) return null
        return dnsCandidates(nodeAddresses())
    }

    /** Keep the candidate source separate from the manager's effective YAML overlay. */
    class EditorDnsBaseline(raw: LocalGroupDnsSource?, rendered: LocalGroupDnsSource?) {
        private val sourceDns = raw?.dns
        private val renderedDns = rendered?.dns

        fun candidates(visible: LocalGroupDnsSource?): LocalGroupDnsSource? {
            if (visible == null || visible.dns != renderedDns) return visible
            return LocalGroupDnsSource(visible.text, visible.inlineNodes, sourceDns, visible.sidebands)
        }
    }

    companion object {
        /** Prefer the real retained YAML view, not a DNS/Hosts sideband extracted from it. */
        fun fromSnapshot(snapshot: StoredSubscriptionConfig?): LocalGroupDnsSource? =
            snapshot?.let { parse(it.editorYaml) ?: parse(it.content) }

        // A links editor owns two separate buffers. Never inspect node URIs as YAML,
        // and never consult another snapshot when its retained settings are absent.
        fun forEditor(format: Format, retained: String?, visibleText: () -> String): LocalGroupDnsSource? = when (format) {
            Format.LINKS -> parse(retained, allowFragment = true)
            Format.YAML -> parse(visibleText())
            Format.JSON -> null
        }

        fun parse(source: String?): LocalGroupDnsSource? = parse(source, allowFragment = false)

        private fun parse(source: String?, allowFragment: Boolean): LocalGroupDnsSource? {
            val text = source?.removePrefix("\uFEFF") ?: return null
            if (text.length > SubscriptionConfigFileStore.MAX_CONFIG_BYTES ||
                !allowFragment && !("proxies" in text || "proxy-providers" in text)) return null
            if (text.firstOrNull { !it.isWhitespace() } == '{' && isJsonObject(text)) return null
            val options = LoaderOptions().apply {
                isAllowDuplicateKeys = false
                setAllowRecursiveKeys(false)
                maxAliasesForCollections = 8
                nestingDepthLimit = 20
                codePointLimit = SubscriptionConfigFileStore.MAX_CONFIG_BYTES
            }
            val root = try {
                val dumper = DumperOptions()
                Yaml(SafeConstructor(options), Representer(dumper), dumper, options).load<Any?>(text) as? Map<*, *>
            } catch (_: RuntimeException) {
                null
            } catch (_: StackOverflowError) {
                null
            } ?: return null
            val proxies = root["proxies"] as? List<*>
            val rows = proxies.orEmpty().filterIsInstance<Map<*, *>>()
            val providers = root["proxy-providers"] as? Map<*, *>
            val hasProxy = rows.any { row -> (row["type"] as? String)?.isNotBlank() == true ||
                (row["server"] as? String)?.isNotBlank() == true }
            val hasProvider = providers?.values?.any { it is Map<*, *> && it.isNotEmpty() } == true
            val sidebands = GroupYamlSidebands.fromDocument(text, root, allowFragment)
            if (!hasProxy && !hasProvider && !(allowFragment && root.keys.all { it == "dns" || it == "hosts" } &&
                    (sidebands.dns != null || sidebands.hosts != null))) return null
            val addresses = rows.mapNotNull { (it["server"] as? String)?.takeIf(String::isNotBlank) }
            return LocalGroupDnsSource(source, addresses, sidebands.dns, sidebands)
        }

        private fun isJsonObject(text: String): Boolean = try {
            JsonReader(StringReader(text)).use { reader ->
                reader.strictness = Strictness.STRICT
                JsonParser.parseReader(reader).isJsonObject && reader.peek() == JsonToken.END_DOCUMENT
            }
        } catch (_: Exception) {
            false
        } catch (_: StackOverflowError) {
            false
        }
    }
}
