package io.nekohasekai.sagernet.fmt

import io.nekohasekai.sagernet.IPv6Mode
import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.database.RuleEntity
import io.nekohasekai.sagernet.fmt.socks.SOCKSBean
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GlobalHotSwitchConfigTest {
    private class Env(private val nodes: List<ProxyEntity>) : ConfigBuildEnvironment {
        override fun group(id: Long) = ProxyGroup(id = id)
        override fun groupProfiles(id: Long) = nodes.filter { it.groupId == id }
        override fun allProfiles() = nodes
        override fun profiles(ids: List<Long>) = nodes.filter { it.id in ids }
        override fun profile(id: Long) = nodes.find { it.id == id }
        override fun domainStrategy(tag: String) = ""
        override fun rules() = emptyList<RuleEntity>()
        override val enableGlobalHotSwitch = true
        override val routeMode = 1
        override val serviceMode = Key.MODE_VPN
        override val allowAccess = false
        override val remoteDns = "https://resolver.example/dns-query"
        override val directDns = "192.0.2.53"
        override val enableDnsRouting = false
        override val enableFakeDns = false
        override val trafficSniffing = 0
        override val ipv6Mode = IPv6Mode.ENABLE
        override val enableClashAPI = false
        override val enableCacheFile = false
        override val dashboardPanel = "metacubexd"
        override val logLevel = 1
        override val tunImplementation = 0
        override val mtu = 1500
        override val mixedPort = 1080
        override val resolveDestination = false
        override val bypassLanInCore = false
        override val globalCustomConfig = ""
        override val globalAllowInsecure = false
    }

    private fun node(id: Long, group: Long) = ProxyEntity(id = id, groupId = group).putBean(SOCKSBean().apply {
        name = "node-$id"; serverAddress = "node-$id.example"; serverPort = 1080; initializeDefaultValues()
    })

    @Test fun globalToggleBuildsCrossGroupSelectorWithoutInterruptingFlows() {
        val a = node(41, 1); val b = node(42, 2)
        val chain = ProxyEntity(id = 43, groupId = 2).putBean(io.nekohasekai.sagernet.fmt.internal.ChainBean().apply {
            name = "chain"; proxies = mutableListOf(a.id, b.id); initializeDefaultValues()
        })
        val all = listOf(a, b, chain)
        val result = buildConfig(a, environment = Env(all))
        val root = JsonParser.parseString(result.config).asJsonObject
        val selector = root.getAsJsonArray("outbounds").map { it.asJsonObject }.single { it["tag"].asString == "proxy" }
        assertEquals(0L, result.selectorGroupId)
        assertTrue(result.preserveConnectionsOnSelectorSwitch)
        assertEquals(setOf(result.profileTagMap.getValue(a.id), result.profileTagMap.getValue(b.id),
            result.profileTagMap.getValue(chain.id)),
            selector.getAsJsonArray("outbounds").map { it.asString }.toSet())
        assertEquals(result.profileTagMap.getValue(a.id), selector["default"].asString)
        assertFalse(selector["interrupt_exist_connections"]?.asBoolean ?: true)
    }
}
