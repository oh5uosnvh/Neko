package io.nekohasekai.sagernet.database

import androidx.room.*
import com.esotericsoftware.kryo.io.ByteBufferInput
import com.esotericsoftware.kryo.io.ByteBufferOutput
import io.nekohasekai.sagernet.GroupOrder
import io.nekohasekai.sagernet.GroupType
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.fmt.Serializable
import io.nekohasekai.sagernet.group.GroupDnsPolicy
import io.nekohasekai.sagernet.ktx.app
import io.nekohasekai.sagernet.ktx.applyDefaultValues

@Entity(tableName = "proxy_groups")
data class ProxyGroup(
    @PrimaryKey(autoGenerate = true) var id: Long = 0L,
    var userOrder: Long = 0L,
    var ungrouped: Boolean = false,
    var name: String? = null,
    var type: Int = GroupType.BASIC,
    var subscription: SubscriptionBean? = null,
    var order: Int = GroupOrder.ORIGIN,
    var isSelector: Boolean = false,
    var frontProxy: Long = -1L,
    var landingProxy: Long = -1L,
    // 本组所有内置节点共用的手填入口 DNS。旧订阅将手填值存于 SubscriptionBean；读取时兼容。
    var outboundDns: String? = null,
    // null inherits subscription hosts; blank explicitly clears them. Private backup only.
    var hostsOverride: String? = null,
    @ColumnInfo(defaultValue = "1") var applyHosts: Boolean = true,
    var directDnsOverride: String? = null,
    var dohOverride: String? = null,
    @ColumnInfo(defaultValue = "1") var dohEnabled: Boolean = true,
    @ColumnInfo(defaultValue = "0") var rewriteHosts: Boolean = false,
    var connectionTestOverride: String? = null,
    // Original YAML fields, independently persisted even when a manual override masks them.
    var importedDnsYaml: String? = null,
    var importedHostsYaml: String? = null,
    @ColumnInfo(defaultValue = "0") var subscriptionFilterMode: Int = 0,
    @ColumnInfo(defaultValue = "") var subscriptionFilterIncludePattern: String = "",
    @ColumnInfo(defaultValue = "") var subscriptionFilterExcludePattern: String = "",
    @ColumnInfo(defaultValue = "0") var configurationFilterMode: Int = 0,
    @ColumnInfo(defaultValue = "") var configurationFilterIncludePattern: String = "",
    @ColumnInfo(defaultValue = "") var configurationFilterExcludePattern: String = "",
) : Serializable() {

    fun nodeFilter(scope: io.nekohasekai.sagernet.group.GroupNodeFilterScope) = when (scope) {
        io.nekohasekai.sagernet.group.GroupNodeFilterScope.SUBSCRIPTION -> io.nekohasekai.sagernet.group.GroupNodeFilter(
            io.nekohasekai.sagernet.group.GroupNodeFilterMode.fromCode(subscriptionFilterMode),
            subscriptionFilterIncludePattern, subscriptionFilterExcludePattern,
        )
        io.nekohasekai.sagernet.group.GroupNodeFilterScope.CONFIGURATION -> io.nekohasekai.sagernet.group.GroupNodeFilter(
            io.nekohasekai.sagernet.group.GroupNodeFilterMode.fromCode(configurationFilterMode),
            configurationFilterIncludePattern, configurationFilterExcludePattern,
        )
    }

    fun setNodeFilter(scope: io.nekohasekai.sagernet.group.GroupNodeFilterScope, filter: io.nekohasekai.sagernet.group.GroupNodeFilter) {
        filter.validate()
        when (scope) {
            io.nekohasekai.sagernet.group.GroupNodeFilterScope.SUBSCRIPTION -> {
                subscriptionFilterMode = filter.mode.code
                subscriptionFilterIncludePattern = filter.includePattern
                subscriptionFilterExcludePattern = filter.excludePattern
            }
            io.nekohasekai.sagernet.group.GroupNodeFilterScope.CONFIGURATION -> {
                configurationFilterMode = filter.mode.code
                configurationFilterIncludePattern = filter.includePattern
                configurationFilterExcludePattern = filter.excludePattern
            }
        }
    }

    @Transient
    var export = false

    /** 返回组级手填 DNS；未编辑的旧订阅仍可使用原来的手填值。 */
    fun manualNodeDns(): String? = if (dohOverride?.isBlank() == true) null else
        outboundDns?.trim()?.takeIf { it.isNotEmpty() }
            ?: subscription?.nodeDns?.trim()?.takeIf { type == GroupType.SUBSCRIPTION && it.isNotEmpty() }

    /** 保存组级 DNS，清掉旧字段，避免用户清空输入后又意外恢复旧值。 */
    fun saveManualNodeDns(value: String) {
        outboundDns = value.trim().takeIf { it.isNotEmpty() }
        subscription?.nodeDns = ""
        // A newly entered manual resolver is an explicit choice after a manager clear.
        if (outboundDns != null && dohOverride?.isBlank() == true) dohOverride = null
    }

    /** 返回拨号时使用的解析器列表（每行一个端点）；手填优先，自动采纳仅对订阅组有效。 */
    fun effectiveNodeDnsList(): List<String> = effectiveNodeDnsList { emptyList() }

    internal fun effectiveNodeDnsList(importedPolicy: () -> List<String>): List<String> {
        if (type == GroupType.BASIC && dohEnabled && dohOverride == null && manualNodeDns() == null) {
            return importedPolicy()
        }
        val configured = manualNodeDns() ?: if (dohEnabled) {
            dohOverride ?: subscription?.takeIf { type == GroupType.SUBSCRIPTION }?.effectiveNodeDns()
        } else null
        return configured?.takeUnless(GroupDnsPolicy::isYaml)?.lineSequence()
            ?.map(String::trim)?.filter(String::isNotEmpty)?.toList().orEmpty()
    }

    internal fun effectiveDohPolicy(imported: () -> GroupDnsPolicy = { GroupDnsPolicy.Empty }): GroupDnsPolicy {
        if (!dohEnabled) return GroupDnsPolicy.Empty
        val override = dohOverride ?: return imported()
        // Old text remains a global node resolver. Explicit blank clears inheritance.
        return if (GroupDnsPolicy.isYaml(override)) GroupDnsPolicy.parse(override) else GroupDnsPolicy.Empty
    }

    /** 兼容旧调用方的单值形式（主端点）。 */
    fun effectiveNodeDns(): String? = effectiveNodeDnsList().firstOrNull()

    /** Fail closed after an actual adoption, not merely because a new group permits adoption. */
    fun requiresNodeDnsAdoption(): Boolean = type == GroupType.SUBSCRIPTION && dohEnabled && dohOverride == null &&
        subscription?.autoAdoptNodeDns == true && !subscription?.adoptedNodeDns.isNullOrBlank() && manualNodeDns() == null

    override fun initializeDefaultValues() {
        subscription?.applyDefaultValues()
    }

    override fun serializeToBuffer(output: ByteBufferOutput) {
        if (export) {
            // 分享链接会离开本机；不要把可能带凭据的 DNS URL 放进去。
            val subscriptionDescriptor = requireNotNull(subscription) {
                "Cannot export non-subscription ProxyGroup as subscription share link"
            }
            output.writeInt(0)
            output.writeString(name)
            output.writeInt(type)
            subscriptionDescriptor.serializeForShare(output)
        } else {
            val version = when {
                subscriptionFilterMode != 0 || subscriptionFilterIncludePattern.isNotEmpty() || subscriptionFilterExcludePattern.isNotEmpty() ||
                    configurationFilterMode != 0 || configurationFilterIncludePattern.isNotEmpty() || configurationFilterExcludePattern.isNotEmpty() -> 8
                subscription != null && type != GroupType.SUBSCRIPTION -> 7
                importedDnsYaml != null || importedHostsYaml != null -> 6
                connectionTestOverride != null -> 5
                else -> 4
            }
            output.writeInt(version)
            output.writeLong(id)
            output.writeLong(userOrder)
            output.writeBoolean(ungrouped)
            output.writeString(name)
            output.writeInt(type)

            if (type == GroupType.SUBSCRIPTION || version >= 7) {
                val sub = subscription
                output.writeBoolean(sub != null)
                sub?.serializeToBuffer(output)
            }
            output.writeInt(order)
            output.writeBoolean(isSelector)
            output.writeLong(frontProxy)
            output.writeLong(landingProxy)
            output.writeString(outboundDns)
            output.writeString(hostsOverride)
            output.writeBoolean(applyHosts)
            output.writeString(directDnsOverride)
            output.writeString(dohOverride)
            output.writeBoolean(dohEnabled)
            output.writeBoolean(rewriteHosts)
            if (version >= 5) output.writeString(connectionTestOverride)
            if (version >= 6) {
                output.writeString(importedDnsYaml)
                output.writeString(importedHostsYaml)
            }
            if (version >= 8) {
                output.writeInt(subscriptionFilterMode)
                output.writeString(subscriptionFilterIncludePattern)
                output.writeString(subscriptionFilterExcludePattern)
                output.writeInt(configurationFilterMode)
                output.writeString(configurationFilterIncludePattern)
                output.writeString(configurationFilterExcludePattern)
            }
        }
    }

    override fun deserializeFromBuffer(input: ByteBufferInput) {
        outboundDns = null
        hostsOverride = null
        applyHosts = true
        directDnsOverride = null
        dohOverride = null
        dohEnabled = true
        rewriteHosts = false
        connectionTestOverride = null
        importedDnsYaml = null
        importedHostsYaml = null
        subscriptionFilterMode = 0
        subscriptionFilterIncludePattern = ""
        subscriptionFilterExcludePattern = ""
        configurationFilterMode = 0
        configurationFilterIncludePattern = ""
        configurationFilterExcludePattern = ""
        if (export) {
            val version = input.readInt()
            require(version == 0) { "Unsupported exported ProxyGroup version: $version" }

            name = input.readString()
            type = input.readInt()
            val subscription = SubscriptionBean()
            this.subscription = subscription

            subscription.deserializeFromShare(input)
        } else {
            val version = input.readInt()
            require(version in 0..8) { "Unsupported ProxyGroup serialization version: $version" }

            id = input.readLong()
            userOrder = input.readLong()
            ungrouped = input.readBoolean()
            name = input.readString()
            type = input.readInt()

            if (type == GroupType.SUBSCRIPTION || version >= 7) {
                val hasSubscription = if (version >= 1) input.readBoolean() else true
                if (hasSubscription) {
                    val subscription = SubscriptionBean()
                    this.subscription = subscription
                    subscription.deserializeFromBuffer(input)
                } else {
                    this.subscription = null
                }
            } else {
                this.subscription = null
            }
            order = input.readInt()
            if (version >= 1) {
                isSelector = input.readBoolean()
                frontProxy = input.readLong()
                landingProxy = input.readLong()
            }
            // 按版本读取，而非用当前缓冲区剩余长度判断，避免跨块时读错后续记录。
            if (version >= 2) outboundDns = input.readString()
            if (version >= 3) {
                hostsOverride = input.readString()
                applyHosts = input.readBoolean()
            }
            if (version >= 4) {
                directDnsOverride = input.readString()
                dohOverride = input.readString()
                dohEnabled = input.readBoolean()
                rewriteHosts = input.readBoolean()
            }
            if (version >= 5) connectionTestOverride = input.readString()
            if (version >= 6) {
                importedDnsYaml = input.readString()
                importedHostsYaml = input.readString()
            }
            if (version >= 8) {
                subscriptionFilterMode = input.readInt()
                subscriptionFilterIncludePattern = input.readString().orEmpty()
                subscriptionFilterExcludePattern = input.readString().orEmpty()
                configurationFilterMode = input.readInt()
                configurationFilterIncludePattern = input.readString().orEmpty()
                configurationFilterExcludePattern = input.readString().orEmpty()
            }
        }
    }

    fun displayName(): String {
        if (type == GroupType.SUBSCRIPTION) {
            return io.nekohasekai.sagernet.group.SubscriptionNames.displayName(name)
        }
        // Keep the editor's default label out of storage so an explicitly typed "My group"
        // is distinguishable from an unnamed group receiving its first file.
        return name.takeUnless { it.isNullOrBlank() } ?: if (ungrouped) app.getString(R.string.group_default) else "My group"
    }

    @androidx.room.Dao
    interface Dao {

        @Query("SELECT * FROM proxy_groups ORDER BY userOrder")
        fun allGroups(): List<ProxyGroup>

        @Query("SELECT * FROM proxy_groups WHERE type = ${GroupType.SUBSCRIPTION}")
        suspend fun subscriptions(): List<ProxyGroup>

        @Query("SELECT MAX(userOrder) + 1 FROM proxy_groups")
        fun nextOrder(): Long?

        @Query("UPDATE proxy_groups SET `order` = :order WHERE id = :id")
        fun updateOrder(id: Long, order: Int)

        @Query("SELECT `order` FROM proxy_groups WHERE id = :id")
        fun getOrder(id: Long): Int?

        @Query("SELECT * FROM proxy_groups WHERE id = :groupId")
        fun getById(groupId: Long): ProxyGroup?

        @Query("SELECT EXISTS(SELECT 1 FROM proxy_groups WHERE id = :groupId)")
        fun containsId(groupId: Long): Boolean

        @Query("DELETE FROM proxy_groups WHERE id = :groupId")
        fun deleteById(groupId: Long): Int

        @Delete
        fun deleteGroup(group: ProxyGroup)

        @Delete
        fun deleteGroup(groupList: List<ProxyGroup>)

        @Insert
        fun createGroup(group: ProxyGroup): Long

        @Update
        fun updateGroup(group: ProxyGroup)

        @Query("DELETE FROM proxy_groups")
        fun reset()

        @Insert
        fun insert(groupList: List<ProxyGroup>)

    }

    companion object {
        @JvmField
        val CREATOR = object : Serializable.CREATOR<ProxyGroup>() {

            override fun newInstance(): ProxyGroup {
                return ProxyGroup()
            }

            override fun newArray(size: Int): Array<ProxyGroup?> {
                return arrayOfNulls(size)
            }
        }
    }

}
