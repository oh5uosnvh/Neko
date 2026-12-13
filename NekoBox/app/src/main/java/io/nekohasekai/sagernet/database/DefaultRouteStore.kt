package io.nekohasekai.sagernet.database

import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.ktx.app
import java.util.Locale

/** Local, opt-in examples from the release UI. Never refresh or overwrite a saved rule. */
object DefaultRouteStore {
    internal fun examples(country: String, text: (Int, String) -> String): List<RuleEntity> = buildList {
        add(RuleEntity(name = text(R.string.route_opt_block_quic, ""), port = "443", network = "udp", outbound = -2))
        add(RuleEntity(name = text(R.string.route_opt_block_ads, ""), domains = "geosite:category-ads-all", outbound = -2))
        val countries = if (country == "CN") listOf("cn" to "中国") else listOf("cn" to "中国", "ir" to "Iran", "ru" to "Russia")
        for ((code, label) in countries) {
            if (code == "cn") add(RuleEntity(name = text(R.string.route_play_store, label),
                domains = "domain:googleapis.cn\ndomain:xn--ngstr-lra8j.com\ndomain:xn--ngstr-cn-8za9o.com"))
            add(RuleEntity(name = text(R.string.route_bypass_domain, label), domains = "geosite:$code", outbound = -1))
            add(RuleEntity(name = text(R.string.route_bypass_ip, label), ip = "geoip:$code", outbound = -1))
        }
    }

    fun ensure(db: SagerDatabase, reset: Boolean = false): List<RuleEntity> {
        val dao = db.rulesDao()
        var result = emptyList<RuleEntity>()
        db.runInTransaction {
            val saved = dao.allRules()
            // Historical versions did not consistently set rulesFirstCreate. AUTOINCREMENT
            // history distinguishes deliberately emptied databases from a new installation.
            val firstOpen = saved.isEmpty() && !DataStore.rulesFirstCreate &&
                db.openHelper.readableDatabase.query("SELECT 1 FROM sqlite_sequence WHERE name='rules' AND seq > 0").use { !it.moveToFirst() }
            if (firstOpen || reset) {
                val defaults = examples(Locale.getDefault().country) { id, label -> app.getString(id, label) }
                var order = dao.nextOrder() ?: 1L
                missingExamples(saved, defaults).forEach { dao.createRule(it.copy(userOrder = order++)) }
                result = dao.allRules()
            } else result = saved
        }
        return result
    }

    internal fun missingExamples(saved: List<RuleEntity>, defaults: List<RuleEntity>): List<RuleEntity> =
        defaults.filterNot { seed -> saved.any { old ->
            old.name == seed.name || (old.domains == seed.domains && old.ip == seed.ip &&
                old.port == seed.port && old.network == seed.network && old.source.isEmpty() &&
                old.sourcePort.isEmpty() && old.protocol.isEmpty() && old.packages.isEmpty() &&
                old.config.isEmpty() && old.legacyRuleSets.isEmpty())
        } }
}
