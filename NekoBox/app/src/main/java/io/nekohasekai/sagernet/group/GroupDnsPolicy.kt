package io.nekohasekai.sagernet.group

import moe.matsuri.nb4a.SingBoxDnsServerParser

/** Scoped pre26 policy, independent of the legacy line-per-endpoint group DNS override. */
internal class GroupDnsPolicy(
    val rules: Map<String, List<String>> = emptyMap(),
    val serverRules: Map<String, List<String>> = emptyMap(),
    val servers: List<String> = emptyList(),
    val bootstrap: List<String> = emptyList(),
) {
    val isEmpty: Boolean get() = rules.isEmpty() && serverRules.isEmpty() && servers.isEmpty()

    fun matchesNode(address: String): Boolean = if (GroupHosts.isIp(address)) false else {
        val host = runCatching { GroupHosts.domain(address) }.getOrNull()
        host != null && (servers.isNotEmpty() || GroupHosts.bestMatch(serverRules, host) != null ||
            GroupHosts.bestMatch(rules, host) != null)
    }

    fun toEditorText(): String = if (isEmpty && bootstrap.isEmpty()) "" else GroupHosts.dump(linkedMapOf<String, Any>().apply {
        if (rules.isNotEmpty()) put(POLICY, rules)
        if (serverRules.isNotEmpty()) put(SERVER_POLICY, serverRules)
        if (servers.isNotEmpty()) put(SERVERS, servers)
        if (bootstrap.isNotEmpty()) put(BOOTSTRAP, bootstrap)
    }).trimEnd()

    companion object {
        const val POLICY = "nameserver-policy"
        const val SERVER_POLICY = "proxy-server-nameserver-policy"
        private const val SERVERS = "proxy-server-nameserver"
        private const val BOOTSTRAP = "default-nameserver"
        private const val MAX_ENTRIES = 4096
        const val MAX_SERVERS = 16

        val Empty = GroupDnsPolicy()
        private val editorFields = setOf(POLICY, SERVER_POLICY, SERVERS, BOOTSTRAP)
        // Distinguish domain mappings from https://, bare IPv6, and server:port lines.
        private val mappingStart = Regex("^\\s*(?:['\"]|[{}]|[^:/\\s]+\\s*:(?:\\s|$|\\{|\\[))")

        fun isYaml(text: String): Boolean = text.removePrefix("\uFEFF").lineSequence()
            .map(String::trimStart).firstOrNull { it.isNotBlank() && !it.startsWith('#') }
            ?.let { it.startsWith("---") || mappingStart.containsMatchIn(it) } == true

        fun parse(text: String): GroupDnsPolicy {
            val root = editorDocument(text.removePrefix("\uFEFF"))
            val dns = when {
                "dns" in root -> mapping(root["dns"])
                root.keys.any { it in editorFields } -> root
                else -> mapOf(POLICY to root)
            }
            if (dns["enable"] == false) return Empty
            return GroupDnsPolicy(
                dns[POLICY]?.let(::readRules).orEmpty(),
                dns[SERVER_POLICY]?.let(::readRules).orEmpty(),
                dns[SERVERS]?.let(::readEndpoints).orEmpty(),
                dns[BOOTSTRAP]?.let(::readEndpoints).orEmpty(),
            )
        }

        /** Detect only explicit domain rules from the local YAML. */
        fun fromLocalHeader(dns: Map<*, *>): GroupDnsPolicy {
            if (dns["enable"] == false) return Empty
            // Dropping a malformed rule or endpoint can change the resolver for a domain.
            val rules = runCatching { dns[POLICY]?.let(::readRules).orEmpty() }.getOrDefault(emptyMap())
            return GroupDnsPolicy(rules = rules)
        }

        private fun readRules(value: Any): Map<String, List<String>> = linkedMapOf<String, List<String>>().apply {
            for ((raw, endpoints) in mapping(value)) {
                val pattern = GroupHosts.pattern(raw)
                require(pattern !in this && endpoints != null)
                put(pattern, readEndpoints(endpoints))
            }
        }

        private fun mapping(value: Any?): Map<*, *> =
            (value as? Map<*, *>)?.takeIf { it.size <= MAX_ENTRIES } ?: throw IllegalArgumentException()

        private fun readEndpoints(value: Any): List<String> {
            val entries = value as? List<*> ?: listOf(value)
            require(entries.size in 1..MAX_SERVERS)
            return entries.map(::endpoint)
        }

        private fun endpoint(raw: Any?): String {
            val text = (raw as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: throw IllegalArgumentException()
            SingBoxDnsServerParser.parseGroupNodeDns(text, "group-policy-validate")
            return text
        }

        /** pre26 accepts indented flat mappings and comma lists as well as strict YAML. */
        private fun editorDocument(text: String): Map<*, *> {
            val flat = linkedMapOf<String, Any?>()
            for (line in text.lineSequence()) {
                val row = line.trim()
                if (row.isEmpty() || row.startsWith('#')) continue
                val colon = editorColon(row)
                if (colon < 1 || row.substring(colon + 1).isBlank()) return GroupHosts.loadDocument(text)
                val rawKey = row.substring(0, colon).trim()
                val key = try {
                    val keyValue = if (rawKey.startsWith('\'') || rawKey.startsWith('"')) {
                        GroupHosts.loadDocument("key: $rawKey")["key"]
                    } else rawKey
                    GroupHosts.pattern(keyValue)
                } catch (_: IllegalArgumentException) {
                    return GroupHosts.loadDocument(text)
                }
                val rawValue = row.substring(colon + 1).trim()
                val value = try {
                    val parsed = GroupHosts.loadDocument("value: $rawValue")["value"]
                    if (parsed is String && ',' in rawValue && runCatching { endpoint(parsed) }.isFailure) {
                        GroupHosts.loadDocument("value: [$rawValue]")["value"]
                    } else parsed
                } catch (_: IllegalArgumentException) {
                    if (',' !in rawValue) return GroupHosts.loadDocument(text)
                    GroupHosts.loadDocument("value: [$rawValue]")["value"]
                }
                require(key !in flat && flat.size < MAX_ENTRIES)
                flat[key] = value
            }
            return flat.ifEmpty { return GroupHosts.loadDocument(text) }
        }

        private fun editorColon(text: String): Int {
            var quote = '\u0000'
            var index = 0
            while (index < text.length) {
                val ch = text[index++]
                if (quote != '\u0000') {
                    if ((ch == '\\' && quote == '"') || (ch == '\'' && quote == ch && text.getOrNull(index) == ch)) {
                        index++
                    } else if (quote == ch) quote = '\u0000'
                } else if (ch == '\'' || ch == '"') {
                    quote = ch
                } else if (ch == ':' && (index == text.length || text[index].isWhitespace())) {
                    return index - 1
                }
            }
            return -1
        }
    }
}
