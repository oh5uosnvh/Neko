package io.nekohasekai.sagernet.group

/** Raw Clash fields, separate from the lossy/safety-checked runtime DNS and Hosts projections. */
internal class GroupYamlSidebands private constructor(
    val dns: Map<*, *>? = null,
    val hosts: Map<*, *>? = null,
) {
    fun merged(incoming: GroupYamlSidebands): GroupYamlSidebands {
        val mergedDns = merge(dns, incoming.dns)?.toMutableMap()
        if (mergedDns != null) {
            // A present proxy resolver list replaces the old chain, including an explicit empty list.
            if (incoming.dns?.containsKey("proxy-server-nameserver") == true) {
                mergedDns["proxy-server-nameserver"] = incoming.dns["proxy-server-nameserver"]
            }
            // These are maps of selectors, not a single configuration scalar. Never flatten the
            // chains or replace an ordered list with a union of different providers' endpoints.
            for (key in listOf(GroupDnsPolicy.POLICY, GroupDnsPolicy.SERVER_POLICY)) {
                val old = dns?.get(key) as? Map<*, *>
                val fresh = incoming.dns?.get(key) as? Map<*, *>
                if (old != null && !fresh.isNullOrEmpty()) {
                    val selectors = merge(old, fresh).orEmpty()
                    mergedDns[key] = linkedMapOf<Any?, Any?>().apply {
                        fresh.keys.forEach { put(it, selectors[it]) }
                        selectors.forEach { (selector, endpoints) -> if (selector !in this) put(selector, endpoints) }
                    }
                }
                else if (old != null && fresh == null) mergedDns[key] = old
            }
        }
        return GroupYamlSidebands(mergedDns, merge(hosts, incoming.hosts, canonicalizeHosts = true))
    }

    /** An appended document can add settings, but must not change a previous file's DNS or Hosts. */
    fun mergeForAppend(incoming: GroupYamlSidebands): GroupYamlSidebands = merged(incoming).also { result ->
        fun retains(old: Map<*, *>?, next: Map<*, *>?): Boolean = old.orEmpty().all { (key, value) ->
            next != null && key in next && if (value is Map<*, *>) {
                next[key] is Map<*, *> && retains(value, next[key] as Map<*, *>)
            } else next[key] == value
        }
        require(retains(dns, result.dns) && retains(hosts, result.hosts)) { "Conflicting imported DNS or Hosts" }
    }

    fun withoutOverrides(doh: String?, hosts: String?) = GroupYamlSidebands(
        dns.takeIf { doh == null }, this.hosts.takeIf { hosts == null },
    )

    fun withFallback(legacy: GroupYamlSidebands) = GroupYamlSidebands(dns ?: legacy.dns, hosts ?: legacy.hosts)

    /** A null map value is an explicit removal, unlike an absent key. */
    fun yamlOverrides(dohOverride: String?, hostsOverride: String?): Map<String, Any?> = buildMap {
        when {
            dohOverride == null -> dns?.let { put("dns", it) }
            dohOverride.isBlank() -> put("dns", null)
            else -> {
                val override = if (GroupDnsPolicy.isYaml(dohOverride)) {
                    GroupDnsPolicy.parse(dohOverride).toEditorText().let(GroupHosts::loadDocument)
                } else mapOf("proxy-server-nameserver" to dohOverride.lineSequence().map(String::trim).filter(String::isNotEmpty).toList())
                val effective = linkedMapOf<Any?, Any?>().apply {
                    dns?.let(::putAll)
                    // An edited policy replaces its selectors; retain independent Mihomo DNS metadata.
                    remove(GroupDnsPolicy.POLICY)
                    remove(GroupDnsPolicy.SERVER_POLICY)
                    remove("proxy-server-nameserver")
                    putAll(override)
                    put("enable", true)
                }
                put("dns", effective)
            }
        }
        when {
            hostsOverride == null -> hosts?.let { put("hosts", it) }
            hostsOverride.isBlank() -> put("hosts", null)
            else -> put("hosts", GroupHosts.parseHosts(hostsOverride).mapValues { (_, values) -> values.singleOrNull() ?: values })
        }
    }

    fun dnsProjection(nodes: Collection<String>): ClashDnsCandidates.Profile? = dns?.let {
        ClashDnsCandidates.parseImportedYamlDns(it, nodes)
    }

    fun hostsProjection(forRuntime: Boolean = false): Map<String, List<String>> {
        if (forRuntime && dns?.get("use-hosts") == false) return emptyMap()
        return hosts?.let {
            runCatching { GroupHosts.parseHosts(GroupHosts.dump(mapOf("hosts" to it))) }.getOrDefault(emptyMap())
        }.orEmpty()
    }

    companion object {
        val Empty = GroupYamlSidebands()

        /** A group row must fit Android's SQLite cursor window, even alongside a subscription BLOB. */
        private const val MAX_FIELD_BYTES = 256 * 1024

        fun fromLegacySnapshot(hostsSidecar: String?, snapshot: String?, allowFragment: Boolean): GroupYamlSidebands =
            read(hostsSidecar, allowFragment = true).merged(read(snapshot, allowFragment))

        fun read(source: String?, allowFragment: Boolean = false): GroupYamlSidebands {
            val text = source?.removePrefix("\uFEFF") ?: return Empty
            // MIME Base64 may spell "dns" or "hosts" by chance, but it cannot contain a YAML
            // mapping separator. Do not feed a multi-MiB encoded scalar to SnakeYAML on open.
            if (text.length > SubscriptionConfigFileStore.MAX_CONFIG_BYTES || ':' !in text ||
                "dns" !in text && "hosts" !in text) return Empty
            val root = runCatching { GroupHosts.loadDocument(text) }.getOrNull() ?: return Empty
            return fromDocument(text, root, allowFragment)
        }

        internal fun fromDocument(text: String, root: Map<*, *>, allowFragment: Boolean = false): GroupYamlSidebands {
            val clash = root["proxies"] is List<*> || root["proxy-providers"] is Map<*, *>
            if (!clash && !(allowFragment && root.keys.all { it == "dns" || it == "hosts" })) return Empty
            val dns = nonEmptyMapping(root["dns"])?.takeUnless { GroupYamlDocument.hasTemplateDns(text, it) }
            return GroupYamlSidebands(dns, nonEmptyMapping(root["hosts"]))
        }

        fun stored(dns: String?, hosts: String?): GroupYamlSidebands = GroupYamlSidebands(
            dns?.let { runCatching { GroupHosts.loadDocument(it) }.getOrNull() },
            hosts?.let { runCatching { GroupHosts.loadDocument(it) }.getOrNull() },
        )

        fun serialize(field: Map<*, *>?): String? = field?.let(GroupHosts::dump)?.also {
            require(it.length <= MAX_FIELD_BYTES && it.encodeToByteArray().size <= MAX_FIELD_BYTES) {
                "Imported DNS or Hosts exceeds the group storage limit"
            }
        }

        private fun nonEmptyMapping(value: Any?): Map<*, *>? = (value as? Map<*, *>)?.takeIf { it.isNotEmpty() }

        private fun merge(old: Map<*, *>?, fresh: Map<*, *>?, canonicalizeHosts: Boolean = false): Map<*, *>? {
            if (old.isNullOrEmpty()) return fresh
            if (fresh.isNullOrEmpty()) return old
            val merged = linkedMapOf<Any?, Any?>().apply { putAll(old) }
            val oldKeys = if (canonicalizeHosts) old.keys.mapNotNull { key ->
                runCatching { GroupHosts.hostsPattern(key) to key }.getOrNull()
            }.toMap() else emptyMap()
            for ((key, value) in fresh) {
                // An empty collection / absent scalar does not delete the corresponding setting.
                if (value == null || value is Map<*, *> && value.isEmpty() || value is List<*> && value.isEmpty()) {
                    if (key !in merged) merged[key] = value
                    continue
                }
                val target = if (canonicalizeHosts) {
                    runCatching { oldKeys[GroupHosts.hostsPattern(key)] }.getOrNull() ?: key
                } else key
                merged[target] = value
            }
            return merged
        }
    }
}
