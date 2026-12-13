package io.nekohasekai.sagernet.group

import com.esotericsoftware.kryo.io.ByteBufferOutput
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import io.nekohasekai.sagernet.GroupType
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.fmt.tuic.TuicBean
import io.nekohasekai.sagernet.fmt.v2ray.StandardV2RayBean
import io.nekohasekai.sagernet.fmt.v2ray.VMessBean
import io.nekohasekai.sagernet.ktx.checkingReader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import moe.matsuri.nb4a.proxy.config.ConfigBean
import moe.matsuri.nb4a.proxy.xhttp.XhttpBean
import moe.matsuri.nb4a.proxy.xhttp.toNativeXhttpOrNull
import java.io.OutputStream
import java.security.MessageDigest

internal object DuplicateGroupScanner {
    data class Match(val primary: Member, val duplicates: List<Member>)
    data class Member(val id: Long, val name: String, val count: Int)

    /** Run on a worker dispatcher: [readProfiles] is a blocking local DAO read, once per group. */
    suspend fun scan(groups: List<ProxyGroup>, readProfiles: (Long) -> List<ProxyEntity>): List<Match> {
        val context = currentCoroutineContext()
        val checkpoint = { context.ensureActive() }
        checkpoint()
        if (groups.size < 2) return emptyList()

        val fingerprints = Fingerprints(checkpoint)
        val snapshots = ArrayList<Snapshot>(groups.size)
        val seen = HashSet<Long>()
        for (group in groups) {
            checkpoint()
            if (!seen.add(group.id)) continue
            val profiles = readProfiles(group.id)
            checkpoint()
            snapshots += snapshot(group, profiles, fingerprints, checkpoint)
        }
        snapshots.sortWith(compareByDescending<Snapshot> { it.nodes != null }
            .thenByDescending { it.member.count }.thenBy { it.order }.thenBy { it.member.id })

        val urlCounts = HashMap<String, Int>()
        for (group in snapshots) {
            checkpoint()
            group.url?.let { urlCounts[it] = (urlCounts[it] ?: 0) + 1 }
        }
        // Reserve the best member of every repeated URL before considering contents. Otherwise
        // a larger group with a different URL could consume the only representative of a URL
        // family. Only representatives enter the indexes; no duplicate can bridge two groups.
        val urlIndex = HashMap<String, Cluster>()
        val nodeIndex = HashMap<DialScope, MutableMap<Fingerprint, MutableList<Cluster>>>()
        val primaries = ArrayList<Cluster>()
        for (group in snapshots) {
            checkpoint()
            val urlFamily = group.url?.takeIf { (urlCounts[it] ?: 0) > 1 }
            val nodes = group.nodes
            val postings = nodes?.let { nodeIndex.getOrPut(group.scope) { HashMap() } }
            val primary = if (urlFamily != null) urlIndex[urlFamily]
                else if (nodes != null && postings != null) bestSuperset(nodes, postings, checkpoint) else null
            if (primary != null) {
                primary.duplicates += group.member
            } else {
                val cluster = Cluster(group)
                primaries += cluster
                urlFamily?.let { urlIndex[it] = cluster }
                if (nodes != null && postings != null) for (key in nodes.keys) {
                    checkpoint()
                    postings.getOrPut(key) { ArrayList() }.add(cluster)
                }
            }
        }
        return primaries.mapNotNull {
            checkpoint()
            if (it.duplicates.isEmpty()) null else Match(it.group.member, it.duplicates)
        }.also { checkpoint() }
    }

    private fun snapshot(
        group: ProxyGroup,
        profiles: List<ProxyEntity>,
        fingerprints: Fingerprints,
        checkpoint: () -> Unit,
    ): Snapshot {
        val member = Member(group.id, group.displayName(), profiles.size)
        val url = if (group.type == GroupType.SUBSCRIPTION) group.subscription?.link?.trim()?.takeIf(String::isNotEmpty) else null
        val nodes = if (profiles.isEmpty() || group.frontProxy > 0 || group.landingProxy > 0) null else {
            val counts = HashMap<Fingerprint, Int>()
            for (profile in profiles) {
                checkpoint()
                val key = fingerprints.of(profile)
                if (key == null) {
                    // An opaque member invalidates the entire multiset, not just that row.
                    return Snapshot(member, group.userOrder, url, DialScope.Empty, null)
                }
                counts[key] = (counts[key] ?: 0) + 1
            }
            counts
        }
        // Keep persisted dial context in the comparison; never open a subscription snapshot,
        // resolve a hostname, or follow a reference beyond the supplied local profile reads.
        val scope = if (nodes == null) DialScope.Empty else DialScope(
            resolvers = group.effectiveNodeDnsList(),
            hosts = group.hostsOverride ?: group.importedHostsYaml,
            doh = if (group.dohEnabled) group.dohOverride ?: group.importedDnsYaml?.takeIf { group.manualNodeDns() == null } else null,
            directDns = group.directDnsOverride?.takeUnless(String::isBlank),
            applyHosts = group.applyHosts,
            rewriteHosts = group.rewriteHosts,
        )
        return Snapshot(member, group.userOrder, url, scope, nodes)
    }

    private fun bestSuperset(
        nodes: Map<Fingerprint, Int>,
        postings: Map<Fingerprint, List<Cluster>>,
        checkpoint: () -> Unit,
    ): Cluster? {
        // Every superset must occur in every posting. Start with the shortest one, then
        // check all multiplicities; avoid a dense group-by-group matrix or pairwise graph.
        var candidates: List<Cluster>? = null
        for (key in nodes.keys) {
            checkpoint()
            val posting = postings[key] ?: return null
            if (posting.size < (candidates?.size ?: Int.MAX_VALUE)) candidates = posting
        }
        for (candidate in candidates.orEmpty()) {
            checkpoint()
            val other = checkNotNull(candidate.group.nodes)
            if (other.size >= nodes.size && nodes.all { (key, count) ->
                    checkpoint()
                    (other[key] ?: 0) >= count
                }) return candidate
        }
        return null
    }

    private data class DialScope(
        val resolvers: List<String> = emptyList(),
        val hosts: String? = null,
        val doh: String? = null,
        val directDns: String? = null,
        val applyHosts: Boolean = true,
        val rewriteHosts: Boolean = false,
    ) {
        companion object { val Empty = DialScope() }
    }

    private data class Snapshot(
        val member: Member,
        val order: Long,
        val url: String?,
        val scope: DialScope,
        val nodes: Map<Fingerprint, Int>?,
    )

    private class Cluster(val group: Snapshot) {
        val duplicates = ArrayList<Member>()
    }

    private class Fingerprint(private val bytes: ByteArray) {
        private val hash = bytes.contentHashCode()
        override fun hashCode() = hash
        override fun equals(other: Any?) = other is Fingerprint && bytes.contentEquals(other.bytes)
    }

    private class Fingerprints(private val checkpoint: () -> Unit) {
        private val digest = MessageDigest.getInstance("SHA-256")
        // Reuse one bounded buffer for the scan. Only digests are retained per node, not
        // serialized credentials or the DAO's profile lists (which are read one at a time).
        private val output = ByteBufferOutput(object : OutputStream() {
            override fun write(b: Int) { checkpoint(); digest.update(b.toByte()) }
            override fun write(b: ByteArray, off: Int, len: Int) { checkpoint(); digest.update(b, off, len) }
        })

        fun of(profile: ProxyEntity): Fingerprint? = try {
            writeProfile(profile)
        } catch (e: CancellationException) {
            throw e
        } catch (_: RuntimeException) {
            // Invalid legacy/missing bean or malformed JSON: no content evidence. Do not
            // log data-bearing exception text. DAO failures are outside this catch.
            null
        }

        private fun writeProfile(profile: ProxyEntity): Fingerprint? {
            val bean = when (profile.type) {
                ProxyEntity.TYPE_CHAIN, ProxyEntity.TYPE_NEKO -> return null
                ProxyEntity.TYPE_CONFIG -> profile.configBean?.let { it.toNativeXhttpOrNull() ?: it } ?: return null
                ProxyEntity.TYPE_VMESS -> profile.vmessBean?.let { bean ->
                    if (bean.alterId == -2 || (bean.isX365 && bean.alterId != -1)) bean.clone() else bean
                } ?: return null
                else -> profile.requireBean()
            }
            if (!standalone(bean.customOutboundJson) || !standalone(bean.customConfigJson)) return null
            if (bean is XhttpBean && !standalone(bean.outboundExtraJson)) return null
            if (bean is StandardV2RayBean && bean.type == "xhttp" && !standalone(bean.xhttpExtra)) return null
            if (bean is TuicBean && !standalone(bean.customJSON)) return null

            output.reset()
            digest.reset()
            output.writeString(bean.javaClass.name)
            if (bean is ConfigBean) {
                // Opaque full graphs and selector/reference outbounds cannot be proved equal.
                if (bean.type != 1) return null
                val json = readObject(bean.config.orEmpty())
                val type = json["type"]?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
                if (type.isNullOrBlank() || type in nonNodeTypes || !standalone(json)) return null
                if (json["server"]?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString.isNullOrBlank()) return null
                val port = json["server_port"]?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asString?.toIntOrNull()
                if (port == null || port !in 1..65535) return null
                json.remove("tag") // ConfigBuilder replaces the raw outbound's display tag.
                output.writeString(json.toString())
            } else {
                // Room supplies initialized beans. Protocol serialization covers the effective
                // transport/TLS branch and credentials without including AbstractBean.name.
                val port = bean.serverPort ?: return null
                if (bean.serverAddress.isNullOrBlank() || port !in 1..65535) return null
                bean.serialize(output)
            }
            output.writeString(bean.customOutboundJson.orEmpty())
            output.writeString(bean.customConfigJson.orEmpty())
            output.writeString(bean.mappedOriginalAddress)
            output.writeString(bean.mappedTargetAddress)
            output.writeString(bean.mappedIdentityFields)
            output.flush()
            return Fingerprint(digest.digest())
        }

        private fun readObject(value: String): JsonObject =
            checkingReader(value, checkpoint).use(JsonParser::parseReader).asJsonObject

        private fun standalone(value: String?): Boolean = value.isNullOrBlank() || standalone(readObject(value))

        private fun standalone(root: JsonObject): Boolean {
            // With only this group snapshot, tags cannot reliably identify their targets.
            val pending = ArrayDeque<JsonElement>()
            pending.add(root)
            while (pending.isNotEmpty()) {
                checkpoint()
                val item = pending.removeLast()
                if (item.isJsonObject) {
                    for ((key, value) in item.asJsonObject.entrySet()) {
                        if (key in referenceKeys && !value.isJsonNull &&
                            !(value.isJsonPrimitive && value.asJsonPrimitive.isString && value.asString.isBlank())) return false
                        if (value.isJsonObject || value.isJsonArray) pending.add(value)
                    }
                } else if (item.isJsonArray) {
                    for (value in item.asJsonArray) if (value.isJsonObject || value.isJsonArray) pending.add(value)
                }
            }
            return true
        }
    }

    private val nonNodeTypes = setOf("direct", "block", "dns", "selector", "urltest")
    private val referenceKeys = setOf("detour", "download_detour", "domain_resolver", "default_domain_resolver", "outbounds", "outbound", "rule_set")
}
