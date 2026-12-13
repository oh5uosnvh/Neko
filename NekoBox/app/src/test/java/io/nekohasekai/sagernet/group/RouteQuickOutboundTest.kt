package io.nekohasekai.sagernet.group

import com.google.gson.JsonParser
import io.nekohasekai.sagernet.database.RuleEntity
import io.nekohasekai.sagernet.ui.RouteOutboundStore
import org.junit.Assert.*
import org.junit.Test
import java.lang.reflect.Proxy

class RouteQuickOutboundTest {
    @Test fun allChoicesPersistOnlyActionAndKeepFreshConditionsEnabledAndOrder() {
        var row = RuleEntity(id = 8, domains = "full:latest.example", enabled = false, userOrder = 99,
            config = "{\"outbound\":\"old\",\"action\":\"reject\",\"domain_suffix\":[\"extra.example\"]}")
        val dao = Proxy.newProxyInstance(RuleEntity.Dao::class.java.classLoader,
            arrayOf(RuleEntity.Dao::class.java)) { _, method, args ->
            when (method.name) {
                "getById" -> row.copy()
                "updateOutbound" -> { row = row.copy(outbound = args!![1] as Long, config = args[2] as String); 1 }
                else -> error("Unexpected full-row update: ${method.name}")
            }
        } as RuleEntity.Dao
        for (value in listOf(0L, -1L, -2L, 42L)) {
            val saved = RouteOutboundStore.setWith(dao, 8, value, { it == 42L }) { it() }!!
            assertEquals(value, saved.outbound)
            assertEquals("full:latest.example", saved.domains)
            assertFalse(saved.enabled); assertEquals(99L, saved.userOrder)
            val json = JsonParser.parseString(saved.config).asJsonObject
            assertFalse(json.has("action")); assertFalse(json.has("outbound"))
            assertEquals("extra.example", json["domain_suffix"].asJsonArray[0].asString)
        }
        val prior = row.copy()
        assertNull(RouteOutboundStore.setWith(dao, 8, 999, { false }) { it() })
        assertEquals(prior, row)
    }

    @Test(expected = IllegalArgumentException::class)
    fun specialCustomActionsFailClosedInsteadOfSilentlyChangingSemantics() {
        RouteOutboundStore.configForChoice("{\"action\":\"sniff\"}")
    }

    @Test fun emptyAndRejectOnlyOverridesBecomePlainGeneratedActions() {
        assertEquals("", RouteOutboundStore.configForChoice(""))
        assertEquals("", RouteOutboundStore.configForChoice("{\"action\":\"reject\",\"method\":\"drop\"}"))
    }
}
