package io.nekohasekai.sagernet.database

import com.esotericsoftware.kryo.io.ByteBufferInput
import com.esotericsoftware.kryo.io.ByteBufferOutput
import io.nekohasekai.sagernet.fmt.Serializable

class SubscriptionBean : Serializable() {

    @JvmField var type: Int? = null
    @JvmField var link: String? = null
    @JvmField var token: String? = null
    @JvmField var forceResolve: Boolean? = null
    @JvmField var deduplication: Boolean? = null
    @JvmField var updateWhenConnectedOnly: Boolean? = null
    @JvmField var customUserAgent: String? = null
    @JvmField var userAgentPresetMask: Int = -1
    @JvmField var autoUpdate: Boolean? = null
    @JvmField var autoUpdateDelay: Int? = null
    @JvmField var lastUpdated: Int? = null

    // SIP008
    @JvmField var bytesUsed: Long? = null
    @JvmField var bytesRemaining: Long? = null

    // Open Online Config
    @JvmField var username: String? = null
    @JvmField var expiryDate: Int? = null
    @JvmField var protocols: MutableList<String>? = null

    @JvmField var subscriptionUserinfo: String? = null
    @JvmField var nodeDns: String? = null
    @JvmField var autoAdoptNodeDns: Boolean? = null
    @JvmField var adoptedNodeDns: String? = null
    @JvmField var legacyFilterMode: Int = 0
    @JvmField var legacyFilterRegex: String = ""

    fun effectiveNodeDns(): String? {
        val manual = nodeDns?.trim()
        if (!manual.isNullOrEmpty()) return manual
        if (autoAdoptNodeDns == true) {
            return adoptedNodeDns?.trim()?.takeIf { it.isNotEmpty() }
        }
        return null
    }

    override fun serializeToBuffer(output: ByteBufferOutput) {
        require(userAgentPresetMask in -1..15)
        output.writeInt(if (userAgentPresetMask == -1) 4 else 5)
        output.writeInt(type ?: 0)
        output.writeString(link)
        output.writeBoolean(forceResolve ?: false)
        output.writeBoolean(deduplication ?: false)
        output.writeBoolean(updateWhenConnectedOnly ?: false)
        output.writeString(customUserAgent)
        output.writeBoolean(autoUpdate ?: false)
        output.writeInt(autoUpdateDelay ?: 1440)
        output.writeInt(lastUpdated ?: 0)
        output.writeString(subscriptionUserinfo)
        output.writeString(nodeDns)
        output.writeBoolean(autoAdoptNodeDns ?: true)
        output.writeString(adoptedNodeDns)
        output.writeInt(legacyFilterMode)
        output.writeString(legacyFilterRegex)
        if (userAgentPresetMask >= 0) output.writeInt(userAgentPresetMask)
    }

    fun serializeForShare(output: ByteBufferOutput) {
        output.writeInt(0)
        output.writeInt(type ?: 0)
        output.writeString(link)
        output.writeBoolean(forceResolve ?: false)
        output.writeBoolean(deduplication ?: false)
        output.writeBoolean(updateWhenConnectedOnly ?: false)
        // Older recipients understand only a custom UA, never a preset selection.
        output.writeString(customUserAgent.takeIf { userAgentPresetMask <= 0 })
    }

    override fun deserializeFromBuffer(input: ByteBufferInput) {
        val version = input.readInt()
        autoAdoptNodeDns = false // older private records did not opt in
        type = input.readInt()
        link = input.readString()
        forceResolve = input.readBoolean()
        deduplication = input.readBoolean()
        updateWhenConnectedOnly = input.readBoolean()
        customUserAgent = input.readString()
        // Gate optional fields strictly by version so embedded deserialization inside
        // ProxyGroup never over-reads subsequent ProxyGroup fields across record boundaries.
        if (version >= 1) {
            autoUpdate = input.readBoolean()
            autoUpdateDelay = input.readInt()
            lastUpdated = input.readInt()
            subscriptionUserinfo = input.readString()
        }
        if (version >= 2) {
            nodeDns = input.readString()
            autoAdoptNodeDns = input.readBoolean()
            val previousAdoption = input.readString()
            // v2 did not require a node-scoped policy. Keep manual DNS and discard unproven adoption.
            adoptedNodeDns = if (version >= 3) previousAdoption else ""
        }
        legacyFilterMode = if (version >= 4) input.readInt() else 0
        legacyFilterRegex = if (version >= 4) input.readString().orEmpty() else ""
        userAgentPresetMask = if (version >= 5) input.readInt().also { require(it in 0..15) } else -1
        io.nekohasekai.sagernet.group.LegacySubscriptionFilter.compile(legacyFilterMode, legacyFilterRegex)
    }

    fun deserializeFromShare(input: ByteBufferInput) {
        val version = input.readInt()
        userAgentPresetMask = -1
        type = input.readInt()
        link = input.readString()
        forceResolve = input.readBoolean()
        deduplication = input.readBoolean()
        updateWhenConnectedOnly = input.readBoolean()
        customUserAgent = input.readString()
    }

    override fun initializeDefaultValues() {
        if (type == null) type = 0
        if (link == null) link = ""
        if (token == null) token = ""
        if (forceResolve == null) forceResolve = false
        if (deduplication == null) deduplication = false
        if (updateWhenConnectedOnly == null) updateWhenConnectedOnly = false
        if (customUserAgent == null) customUserAgent = ""
        if (autoUpdate == null) autoUpdate = false
        if (autoUpdateDelay == null) autoUpdateDelay = 1440
        if (lastUpdated == null) lastUpdated = 0
        if (bytesUsed == null) bytesUsed = 0L
        if (bytesRemaining == null) bytesRemaining = 0L
        if (username == null) username = ""
        if (expiryDate == null) expiryDate = 0
        if (protocols == null) protocols = mutableListOf()
        if (nodeDns == null) nodeDns = ""
        if (autoAdoptNodeDns == null) autoAdoptNodeDns = true
        if (adoptedNodeDns == null) adoptedNodeDns = ""
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is SubscriptionBean) return false
        return type == other.type &&
            link == other.link &&
            token == other.token &&
            forceResolve == other.forceResolve &&
            deduplication == other.deduplication &&
            updateWhenConnectedOnly == other.updateWhenConnectedOnly &&
            customUserAgent == other.customUserAgent &&
            userAgentPresetMask == other.userAgentPresetMask &&
            autoUpdate == other.autoUpdate &&
            autoUpdateDelay == other.autoUpdateDelay &&
            lastUpdated == other.lastUpdated &&
            bytesUsed == other.bytesUsed &&
            bytesRemaining == other.bytesRemaining &&
            username == other.username &&
            expiryDate == other.expiryDate &&
            protocols == other.protocols &&
            nodeDns == other.nodeDns &&
            autoAdoptNodeDns == other.autoAdoptNodeDns &&
            adoptedNodeDns == other.adoptedNodeDns &&
            legacyFilterMode == other.legacyFilterMode && legacyFilterRegex == other.legacyFilterRegex
    }

    override fun hashCode(): Int {
        var result = type?.hashCode() ?: 0
        result = 31 * result + (link?.hashCode() ?: 0)
        result = 31 * result + (token?.hashCode() ?: 0)
        result = 31 * result + (forceResolve?.hashCode() ?: 0)
        result = 31 * result + (deduplication?.hashCode() ?: 0)
        result = 31 * result + (updateWhenConnectedOnly?.hashCode() ?: 0)
        result = 31 * result + (customUserAgent?.hashCode() ?: 0)
        result = 31 * result + userAgentPresetMask
        result = 31 * result + (autoUpdate?.hashCode() ?: 0)
        result = 31 * result + (autoUpdateDelay?.hashCode() ?: 0)
        result = 31 * result + (lastUpdated?.hashCode() ?: 0)
        result = 31 * result + (bytesUsed?.hashCode() ?: 0)
        result = 31 * result + (bytesRemaining?.hashCode() ?: 0)
        result = 31 * result + (username?.hashCode() ?: 0)
        result = 31 * result + (expiryDate?.hashCode() ?: 0)
        result = 31 * result + (protocols?.hashCode() ?: 0)
        result = 31 * result + (nodeDns?.hashCode() ?: 0)
        result = 31 * result + (autoAdoptNodeDns?.hashCode() ?: 0)
        result = 31 * result + (adoptedNodeDns?.hashCode() ?: 0)
        result = 31 * result + legacyFilterMode
        result = 31 * result + legacyFilterRegex.hashCode()
        return result
    }

    companion object {
        @JvmField val CREATOR = object : CREATOR<SubscriptionBean>() {
            override fun newInstance() = SubscriptionBean()
            override fun newArray(size: Int) = arrayOfNulls<SubscriptionBean>(size)
        }
    }
}
