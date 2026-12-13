package io.nekohasekai.sagernet.backup

import android.os.Parcel
import com.esotericsoftware.kryo.io.ByteBufferInput
import io.nekohasekai.sagernet.GroupOrder
import io.nekohasekai.sagernet.GroupType
import io.nekohasekai.sagernet.database.*

internal class LegacyBackupException(message: String) : IllegalArgumentException(message)

/** pre26 and baseline reuse group v2 with different layouts: only accept a fully consumed parse. */
internal object LegacyBackupCodec {
    enum class Format { UPSTREAM, PRE26, CURRENT }
    data class Group(val value: ProxyGroup, val format: Format, val dnsSnapshot: String? = null, val dnsSource: String? = null)

    fun group(bytes: ByteArray, recover: Boolean = false): Group {
        return try {
            strictGroup(bytes)
        } catch (failure: Exception) {
            if (!recover || bytes.size < Int.SIZE_BYTES) throw failure
            val input = ByteBufferInput(bytes)
            if (input.readInt() != 1) throw failure
            compactGroup(input)
        }
    }

    private fun strictGroup(bytes: ByteArray): Group {
        require(bytes.isNotEmpty()) { "Empty group payload" }
        val version = ByteBufferInput(bytes).readInt()
        // Upstream group v0 embeds Starifly's subscription v3, whose DNS/filters
        // do not have the same wire layout as NekoPro's subscription v3.
        val current = if (version > 0) runCatching {
            val input = ByteBufferInput(bytes)
            ProxyGroup().apply {
                deserializeFromBuffer(input)
                require(type in GroupType.BASIC..GroupType.SUBSCRIPTION) { "Unsupported group type" }
                require(input.position() == bytes.size) { "Trailing group payload" }
                initializeDefaultValues()
            }
        }.getOrNull() else null
        if (current != null) return Group(current, Format.CURRENT)
        val input = ByteBufferInput(bytes)
        input.readInt()
        require(version in 0..2) { "Unsupported group version" }
        var snapshot: String? = null
        var source: String? = null
        fun readSubscription(group: ProxyGroup): SubscriptionBean = subscription(input, group) { dns, origin ->
            snapshot = dns
            source = origin
        }
        val group = groupHeader(input)
        val groupTailSize = if (version == 0) 4 else 21
        if (group.type == GroupType.SUBSCRIPTION && input.limit() - input.position() != groupTailSize) {
            group.subscription = readSubscription(group)
        }
        group.order = input.readInt()
        if (version >= 1) {
            group.isSelector = input.readBoolean()
            group.frontProxy = input.readLong()
            group.landingProxy = input.readLong()
        }
        if (version >= 2 && group.type != GroupType.SUBSCRIPTION && input.readBoolean()) {
            val metadata = readSubscription(group)
            if (metadata.link.orEmpty().isNotBlank() || metadata.forceResolve == true || metadata.deduplication == true ||
                metadata.updateWhenConnectedOnly == true || !metadata.customUserAgent.isNullOrBlank() || metadata.autoUpdate == true ||
                metadata.autoUpdateDelay != 1440 || metadata.lastUpdated != 0 || !metadata.subscriptionUserinfo.isNullOrBlank() || metadata.type != 0) {
                throw LegacyBackupException("Unsupported subscription metadata on a pre26 basic group; no data was changed")
            }
        }
        require(input.position() == bytes.size) { "Invalid legacy group payload" }
        group.initializeDefaultValues()
        return Group(group, if (version == 0) Format.UPSTREAM else Format.PRE26, snapshot, source)
    }

    private fun groupHeader(input: ByteBufferInput) = ProxyGroup(id = input.readLong(), userOrder = input.readLong(),
        ungrouped = input.readBoolean(), name = input.readString(), type = input.readInt()).also {
        require(it.type in GroupType.BASIC..GroupType.SUBSCRIPTION) { "Unsupported group type" }
    }

    // Earlier MG v1 records have a five-byte tail and no front or landing profile IDs.
    // Restrict recovery to the observed subscription layout and null/empty tail markers.
    private fun compactGroup(input: ByteBufferInput): Group {
        val group = groupHeader(input)
        if (group.type == GroupType.SUBSCRIPTION) {
            val start = input.position()
            require(input.readInt() == 3) { "Unsupported compact subscription version" }
            input.setPosition(start)
            group.subscription = subscription(input, group) { _, _ -> }
        }
        require(input.limit() - input.position() == 5) { "Invalid compact group tail" }
        val order = input.readInt()
        val marker = input.readByte().toInt() and 0xff
        require(marker in 0x80..0x81) { "Unsupported compact group marker" }
        group.order = when {
            order in GroupOrder.ORIGIN..GroupOrder.CUSTOM_MANUAL -> order
            group.type == GroupType.BASIC && order in 0x80..0x81 && marker == 0x80 -> GroupOrder.ORIGIN
            else -> throw LegacyBackupException("Unsupported compact group order")
        }
        group.initializeDefaultValues()
        return Group(group, Format.PRE26)
    }

    private fun subscription(input: ByteBufferInput, group: ProxyGroup, snapshot: (String?, String?) -> Unit): SubscriptionBean {
        val version = input.readInt()
        require(version in 0..5) { "Unsupported pre26 subscription version" }
        val sub = SubscriptionBean().apply {
            type = input.readInt(); link = input.readString()
            forceResolve = input.readBoolean(); deduplication = input.readBoolean()
            updateWhenConnectedOnly = input.readBoolean(); customUserAgent = input.readString()
            autoUpdate = input.readBoolean(); autoUpdateDelay = input.readInt(); lastUpdated = input.readInt()
            subscriptionUserinfo = input.readString()
        }
        if (version >= 2) {
            val mode = input.readInt()
            val regex = input.readString().orEmpty()
            val active = try {
                io.nekohasekai.sagernet.group.LegacySubscriptionFilter.compile(mode, regex)
            } catch (_: IllegalArgumentException) {
                throw LegacyBackupException("Invalid or unsupported subscription name filter")
            }
            if (active != null) {
                if (group.type != GroupType.SUBSCRIPTION) throw LegacyBackupException("Active name filter on a basic group")
                sub.legacyFilterMode = mode
                sub.legacyFilterRegex = regex
            }
        }
        if (version >= 3) group.outboundDns = input.readString()
        val direct = if (version >= 4) input.readString().orEmpty() else ""
        val privateDns = if (version >= 4) input.readString().orEmpty() else ""
        val hosts = if (version >= 4) input.readString().orEmpty() else ""
        val importedDns = if (version >= 4) input.readString().orEmpty() else ""
        val source = (if (version >= 5) input.readString() else null)?.takeIf(String::isNotBlank) ?: when {
            sub.link.orEmpty().startsWith("content://") -> "file"
            !sub.link.isNullOrBlank() -> "subscription"
            importedDns.isNotBlank() -> "file"
            else -> null
        }
        val rewriteAddress = if (version >= 5) input.readBoolean() else version == 4
        LegacyDnsBackup.apply(group, direct, privateDns, hosts, importedDns, rewriteAddress)
        snapshot(importedDns.takeIf(String::isNotBlank), source)
        return sub.apply { autoAdoptNodeDns = false; initializeDefaultValues() }
    }

    /**
     * RuleEntity is unversioned @Parcelize. Baseline, pre26 and route-port layouts differ.
     * Read known layouts fully, retain new fields by setters when present, otherwise fail closed
     * on non-empty metadata rather than silently removing a route policy.
     */
    fun rule(parcel: Parcel): RuleEntity {
        val start = parcel.dataPosition()
        var unsupported: LegacyBackupException? = null
        for (extraCount in listOf(0, 1, 6, 7)) {
            parcel.setDataPosition(start)
            val decoded = runCatching {
                val rule = RuleEntity(id = parcel.readLong(), name = requireNotNull(parcel.readString()),
                    config = requireNotNull(parcel.readString()), userOrder = parcel.readLong(),
                    enabled = parcel.readInt().also { require(it in 0..1) } == 1,
                    domains = requireNotNull(parcel.readString()), ip = requireNotNull(parcel.readString()),
                    port = requireNotNull(parcel.readString()), sourcePort = requireNotNull(parcel.readString()),
                    network = requireNotNull(parcel.readString()), source = requireNotNull(parcel.readString()),
                    protocol = requireNotNull(parcel.readString()))
                val ruleset = if (extraCount == 1 || extraCount == 7) requireNotNull(parcel.readString()) else ""
                if (extraCount >= 6) {
                    rule.builtinKey = requireNotNull(parcel.readString())
                    rule.sourceUrl = requireNotNull(parcel.readString())
                    rule.subscriptionState = requireNotNull(parcel.readString())
                    rule.lastUpdateError = requireNotNull(parcel.readString())
                    rule.cachedRuleCount = parcel.readInt()
                    rule.skippedRuleCount = parcel.readInt()
                }
                rule.outbound = parcel.readLong()
                val size = parcel.readInt()
                require(size in 0..100000 && size <= parcel.dataAvail() / 4) { "Invalid package count" }
                rule.packages = (0 until size).map { requireNotNull(parcel.readString()) }.toSet()
                val restoredRuleSets = if (extraCount == 6 && parcel.dataAvail() > 0) {
                    requireNotNull(parcel.readString())
                } else ruleset
                require(parcel.dataAvail() == 0) { "Trailing rule payload" }
                if (restoredRuleSets.isNotBlank()) {
                    try {
                        io.nekohasekai.sagernet.fmt.LegacyRouteRuleSets.parse(restoredRuleSets)
                    } catch (_: IllegalArgumentException) {
                        throw LegacyBackupException("Invalid or unsupported remote rule set; HTTPS is required")
                    }
                    rule.legacyRuleSets = restoredRuleSets
                }
                rule
            }
            if (decoded.isSuccess) return decoded.getOrThrow()
            unsupported = (decoded.exceptionOrNull() as? LegacyBackupException) ?: unsupported
        }
        throw unsupported ?: IllegalArgumentException("Unsupported or corrupt rule parcel; no data was changed")
    }
}
