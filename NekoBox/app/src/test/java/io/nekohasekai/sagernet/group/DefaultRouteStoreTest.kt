package io.nekohasekai.sagernet.group

import io.nekohasekai.sagernet.database.DefaultRouteStore
import io.nekohasekai.sagernet.database.RetiredRouteCatalog
import io.nekohasekai.sagernet.database.RuleEntity
import org.junit.Assert.*
import org.junit.Test

class DefaultRouteStoreTest {
    private fun examples(country: String) = DefaultRouteStore.examples(country) { id, label -> "$id-$label" }

    @Test fun releaseExamplesAreLocalDisabledAndLocaleSpecific() {
        val cn = examples("CN")
        assertEquals(5, cn.size)
        assertEquals(listOf(-2L, -2L, 0L, -1L, -1L), cn.map { it.outbound })
        assertTrue(cn.all { !it.enabled && it.sourceUrl.isEmpty() && it.builtinKey.isEmpty() })
        assertEquals(listOf("geosite:ir", "geoip:ir", "geosite:ru", "geoip:ru"),
            examples("US").drop(5).map { it.domains + it.ip })
    }

    @Test fun resetAddsOnlyMissingExamplesAndLeavesUserRowsIntact() {
        val seed = examples("CN")
        val renamed = seed.first().copy(id = 100, name = "mine", outbound = 78, enabled = true, userOrder = 21)
        val edited = seed.last().copy(id = 101, ip = "192.0.2.0/24", userOrder = 9)
        val rows = listOf(edited, renamed, RuleEntity(id = 102, config = "{}", outbound = 42))
        val before = rows.map { it.copy() }
        val missing = DefaultRouteStore.missingExamples(rows, seed)
        assertEquals(seed.subList(1, 4), missing)
        assertEquals(before, rows)
        assertTrue(DefaultRouteStore.missingExamples(rows + missing, seed).isEmpty())
    }

    @Test fun oldBackupRetiresOnlyKnownOwnedCardsRegardlessOfCacheStateOrId() {
        for ((key, name) in RetiredRouteCatalog.folders) {
            val old = RuleEntity(id = 84, userOrder = -5, name = name, enabled = true, builtinKey = key,
                sourceUrl = RetiredRouteCatalog.originalUrl(name), domains = "full:old.test", cachedRuleCount = 695)
            assertTrue(RetiredRouteCatalog.owns(old))
            assertTrue(RetiredRouteCatalog.owns(old.copy(subscriptionState = "stale", lastUpdateError = "failed")))
            for (keep in listOf(old.copy(builtinKey = ""), old.copy(builtinKey = "remote_unknown"),
                old.copy(sourceUrl = ""), old.copy(name = "manual"), old.copy(outbound = 78),
                old.copy(packages = setOf("com.example.app")), old.copy(port = "443"),
                old.copy(cachedRuleCount = 0), old.copy(enabled = false))) assertFalse(RetiredRouteCatalog.owns(keep))
        }
        assertEquals(14, RetiredRouteCatalog.folders.size)
    }

    @Test fun archivedClashAlternativesAndManualIntersectionsKeepTheirMeaning() {
        val manual = RuleEntity(domains = "full:example.test", ip = "192.0.2.0/24", outbound = 78)
        val legacy = manual.copy(cachedRuleCount = 2, sourceUrl = "https://example.test/old")
        assertEquals(listOf(manual), manual.compiledAlternatives())
        assertEquals(listOf(legacy.copy(ip = ""), legacy.copy(domains = "")), legacy.compiledAlternatives())
        assertTrue(RuleEntity(builtinKey = "remote_google").compiledAlternatives().isEmpty())
    }
}
