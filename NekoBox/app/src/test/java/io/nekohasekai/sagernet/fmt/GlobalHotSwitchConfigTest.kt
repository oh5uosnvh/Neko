package io.nekohasekai.sagernet.fmt

import io.nekohasekai.sagernet.IPv6Mode
import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.database.RuleEntity
import io.nekohasekai.sagernet.fmt.internal.ChainBean
import io.nekohasekai.sagernet.fmt.shadowsocks.ShadowsocksBean
import io.nekohasekai.sagernet.fmt.socks.SOCKSBean
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class GlobalHotSwitchConfigTest {
    private class Env(
        private val nodes: List<ProxyEntity>,
        override val enableGlobalHotSwitch: Boolean = true,
        private val unfilteredGroups: Boolean = false,
    ) : ConfigBuildEnvironment {
        override fun group(id: Long) = ProxyGroup(id = id)
        override fun groupProfiles(id: Long) = nodes.filter { unfilteredGroups || it.groupId == id }
        override fun profiles(ids: List<Long>) = nodes.filter { it.id in ids }
        override fun profile(id: Long) = nodes.find { it.id == id }
        override fun domainStrategy(tag: String) = ""
        override fun rules() = emptyList<RuleEntity>()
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

    @Test fun globalHotSwitchUsesOnlyCurrentGroupAndRejectsCrossGroupMembers() {
        val first = node(41, 1)
        val second = node(42, 1)
        val other = node(43, 2)
        val env = Env(listOf(first, second, other), unfilteredGroups = true)
        val result = buildConfig(first, environment = env)
        val outbounds = JsonParser.parseString(result.config).asJsonObject.getAsJsonArray("outbounds").map { it.asJsonObject }
        val selector = outbounds.single { it["tag"].asString == TAG_PROXY }
        assertEquals(1L, result.selectorGroupId)
        assertTrue(result.preserveConnectionsOnSelectorSwitch)
        assertEquals(setOf(result.profileTagMap.getValue(first.id), result.profileTagMap.getValue(second.id)),
            selector["outbounds"].asJsonArray.map { it.asString }.toSet())
        assertEquals("selector", selector["type"].asString)
        assertFalse(result.profileTagMap.containsKey(other.id))
        assertFalse(outbounds.any { it["server"]?.asString == other.requireBean().serverAddress })
        assertFalse(selector["interrupt_exist_connections"]?.asBoolean ?: true)
        assertEquals(result.profileTagMap.getValue(first.id), selector["default"].asString)
    }

    private fun emptyPasswordSs(id: Long = 52, cipher: String = "aes-256-gcm") = ProxyEntity(id = id, groupId = 1).putBean(
        ShadowsocksBean().apply {
            name = "SS-$id"
            serverAddress = "ss-$id.example"
            serverPort = 8388
            method = cipher
            password = ""
            initializeDefaultValues()
        }
    )

    @Test fun globalHotSwitchOmitsEmptyPasswordAlternativeWithoutBreakingSelectedNode() {
        val valid = node(51, 1)
        val invalid = emptyPasswordSs()
        val result = buildConfig(valid, environment = Env(listOf(valid, invalid)))
        val outbounds = JsonParser.parseString(result.config).asJsonObject.getAsJsonArray("outbounds").map { it.asJsonObject }
        val selector = outbounds.single { it["tag"].asString == TAG_PROXY }
        assertEquals(listOf(result.profileTagMap.getValue(valid.id)), selector["outbounds"].asJsonArray.map { it.asString })
        assertFalse(result.profileTagMap.containsKey(invalid.id))
        assertFalse(outbounds.any { it["server"]?.asString == invalid.requireBean().serverAddress })
    }

    @Test fun selectorSkipsChainsWithMissingPasswordsButKeepsNoneCipher() {
        val valid = node(51, 1)
        val badHop = emptyPasswordSs()
        val none = emptyPasswordSs(53, "none")
        val chain = ProxyEntity(id = 54, groupId = 1).putBean(ChainBean().apply {
            name = "chain with bad hop"
            proxies = mutableListOf(badHop.id, valid.id)
            initializeDefaultValues()
        })
        val env = Env(listOf(valid, badHop, none, chain))
        val result = buildConfig(valid, environment = env)
        assertEquals(setOf(valid.id, none.id), result.profileTagMap.keys)
        val error = assertThrows(IllegalArgumentException::class.java) {
            buildConfig(chain, environment = env)
        }
        assertTrue(error.message.orEmpty().contains("Shadowsocks profile ${badHop.id}: missing password"))
    }

    @Test fun disabledHotSwitchDoesNotBuildSelectorForNormalGroup() {
        val valid = node(51, 1)
        val result = buildConfig(valid, environment = Env(listOf(valid, emptyPasswordSs()), false))
        assertEquals(-1L, result.selectorGroupId)
        assertFalse(result.preserveConnectionsOnSelectorSwitch)
        assertEquals(mapOf(valid.id to TAG_PROXY), result.profileTagMap)
    }

    @Test fun globalHotSwitchRejectsSelectedShadowsocksWithoutPassword() {
        val invalid = emptyPasswordSs()
        val env = Env(listOf(node(51, 1), invalid))
        val error = assertThrows(IllegalArgumentException::class.java) {
            buildConfig(invalid, environment = env)
        }
        val message = error.message.orEmpty()
        assertTrue(message, message.contains(invalid.id.toString()))
        assertTrue(message, message.contains("missing password"))
    }
}
