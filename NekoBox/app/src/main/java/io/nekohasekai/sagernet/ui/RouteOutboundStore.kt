package io.nekohasekai.sagernet.ui

import io.nekohasekai.sagernet.database.RuleEntity
import io.nekohasekai.sagernet.database.SagerDatabase

/** A quick outbound choice must not write a recycled card's stale rule fields back. */
object RouteOutboundStore {
    /** Custom JSON merges after generated fields. Remove only action overrides so the
     * user's explicit quick choice really controls the core, retaining all matchers. */
    fun configForChoice(config: String): String {
        if (config.isBlank()) return config
        val json = com.google.gson.JsonParser.parseString(config).asJsonObject
        val action = json.get("action")?.asString
        require(action == null || action == "route" || action == "reject") {
            "This custom action must be edited in route settings"
        }
        listOf("action", "outbound", "method", "no_drop").forEach { json.remove(it) }
        return if (json.size() == 0) "" else json.toString()
    }

    fun set(db: SagerDatabase, ruleId: Long, outbound: Long): RuleEntity? =
        setWith(db.rulesDao(), ruleId, outbound, { db.proxyDao().getById(it) != null }) {
            work -> db.runInTransaction { work() }
        }

    internal fun setWith(dao: RuleEntity.Dao, ruleId: Long, outbound: Long,
        profileExists: (Long) -> Boolean, transaction: (() -> Unit) -> Unit): RuleEntity? {
        require(outbound >= -2) { "Invalid route outbound" }
        var saved: RuleEntity? = null
        transaction {
            if (outbound > 0 && !profileExists(outbound)) return@transaction
            val current = dao.getById(ruleId) ?: return@transaction
            val config = configForChoice(current.config)
            if (dao.updateOutbound(ruleId, outbound, config) == 1) saved = dao.getById(ruleId)
        }
        return saved
    }
}
