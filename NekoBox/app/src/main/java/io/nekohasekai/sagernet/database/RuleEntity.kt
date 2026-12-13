package io.nekohasekai.sagernet.database

import android.os.Parcelable
import androidx.room.*
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.ktx.app
import kotlinx.parcelize.Parcelize

@Entity(tableName = "rules")
@Parcelize
@TypeConverters(StringCollectionConverter::class)
data class RuleEntity(
    @PrimaryKey(autoGenerate = true) var id: Long = 0L,
    var name: String = "",
    @ColumnInfo(defaultValue = "")
    var config: String = "",
    var userOrder: Long = 0L,
    var enabled: Boolean = false,
    var domains: String = "",
    var ip: String = "",
    var port: String = "",
    var sourcePort: String = "",
    var network: String = "",
    var source: String = "",
    var protocol: String = "",
    @ColumnInfo(defaultValue = "") var builtinKey: String = "",
    @ColumnInfo(defaultValue = "") var sourceUrl: String = "",
    @ColumnInfo(defaultValue = "") var subscriptionState: String = "",
    @ColumnInfo(defaultValue = "") var lastUpdateError: String = "",
    @ColumnInfo(defaultValue = "0") var cachedRuleCount: Int = 0,
    @ColumnInfo(defaultValue = "0") var skippedRuleCount: Int = 0,
    var outbound: Long = 0,
    var packages: Set<String> = emptySet(),
    @ColumnInfo(defaultValue = "") var legacyRuleSets: String = "",
) : Parcelable {

    fun displayName(): String {
        return name.takeIf { it.isNotBlank() } ?: "Rule $id"
    }

    fun hasEffectiveCriteria(): Boolean =
        config.isNotBlank() || domains.isNotBlank() || ip.isNotBlank() ||
            port.isNotBlank() || sourcePort.isNotBlank() || network.isNotBlank() ||
            source.isNotBlank() || protocol.isNotBlank() || packages.isNotEmpty() || legacyRuleSets.isNotBlank()

    internal val hasCatalogSource: Boolean get() = builtinKey.startsWith("remote_")
    internal val hasDownloadedCriteria: Boolean
        get() = cachedRuleCount > 0 && (hasCatalogSource || sourceUrl.isNotBlank())

    fun shouldCompile(): Boolean = !hasCatalogSource ||
        (cachedRuleCount > 0 && (domains.isNotBlank() || ip.isNotBlank()))

    /** Read-only compatibility for downloaded rows. A manual domain + IP rule uses AND. */
    fun compiledAlternatives(): List<RuleEntity> {
        if (!hasEffectiveCriteria() || !shouldCompile()) return emptyList()
        if (hasDownloadedCriteria && domains.isNotBlank() && ip.isNotBlank()) {
            return listOf(copy(ip = ""), copy(domains = ""))
        }
        return listOf(this)
    }

    fun mkSummary(): String {
        if (hasDownloadedCriteria) return app.getString(R.string.route_configured_rules, cachedRuleCount)
        var summary = ""
        if (config.isNotBlank()) summary += "[config]\n"
        if (domains.isNotBlank()) summary += "$domains\n"
        if (ip.isNotBlank()) summary += "$ip\n"
        if (source.isNotBlank()) summary += "src ip: $source\n"
        if (sourcePort.isNotBlank()) summary += "src port: $sourcePort\n"
        if (port.isNotBlank()) summary += "dst port: $port\n"
        if (network.isNotBlank()) summary += "network: $network\n"
        if (protocol.isNotBlank()) summary += "protocol: $protocol\n"
        if (legacyRuleSets.isNotBlank()) summary += app.getString(R.string.route_configured_rules,
            io.nekohasekai.sagernet.fmt.LegacyRouteRuleSets.parse(legacyRuleSets).size) + "\n"
        if (packages.isNotEmpty()) summary += app.getString(
            R.string.apps_message, packages.size
        ) + "\n"
        val lines = summary.trim().split("\n")
        return if (lines.size > 3) {
            lines.subList(0, 3).joinToString("\n", postfix = "\n...")
        } else {
            summary.trim()
        }
    }

    fun displayOutbound(): String {
        return when (outbound) {
            0L -> app.getString(R.string.route_proxy)
            -1L -> app.getString(R.string.route_bypass)
            -2L -> app.getString(R.string.route_block)
            else -> ProfileManager.getProfile(outbound)?.let { profile ->
                io.nekohasekai.sagernet.ipinfo.AddressRedactor.beanTitle(
                    profile.requireBean(),
                    DataStore.hideNodeAddress,
                )
            } ?: app.getString(R.string.error_title)
        }
    }

    @androidx.room.Dao
    interface Dao {

        @Query("SELECT * from rules WHERE (packages != '') AND enabled = 1")
        fun checkVpnNeeded(): List<RuleEntity>

        @Query("UPDATE rules SET outbound = :outbound, config = :config WHERE id = :ruleId")
        fun updateOutbound(ruleId: Long, outbound: Long, config: String): Int

        @Query("UPDATE rules SET enabled = :enabled WHERE id = :ruleId")
        fun updateEnabled(ruleId: Long, enabled: Boolean): Int

        @Query("UPDATE rules SET userOrder = :order WHERE id = :ruleId")
        fun updateOrder(ruleId: Long, order: Long): Int

        @Query("SELECT * FROM rules ORDER BY userOrder, id")
        fun allRules(): List<RuleEntity>

        @Query("SELECT * FROM rules WHERE enabled = :enabled ORDER BY userOrder, id")
        fun enabledRules(enabled: Boolean = true): List<RuleEntity>

        @Query("SELECT MAX(userOrder) + 1 FROM rules")
        fun nextOrder(): Long?

        @Query("SELECT * FROM rules WHERE id = :ruleId")
        fun getById(ruleId: Long): RuleEntity?

        @Query("DELETE FROM rules WHERE id = :ruleId")
        fun deleteById(ruleId: Long): Int

        @Delete
        fun deleteRule(rule: RuleEntity)

        @Delete
        fun deleteRules(rules: List<RuleEntity>)

        @Insert
        fun createRule(rule: RuleEntity): Long

        @Update
        fun updateRule(rule: RuleEntity)

        @Update
        fun updateRules(rules: List<RuleEntity>)

        @Query("DELETE FROM rules")
        fun reset()

        @Insert
        fun insert(rules: List<RuleEntity>)

    }


}
