package io.nekohasekai.sagernet.database

import androidx.test.ext.junit.runners.AndroidJUnit4
import io.nekohasekai.sagernet.fmt.AbstractBean
import io.nekohasekai.sagernet.fmt.internal.ChainBean
import io.nekohasekai.sagernet.fmt.wireguard.WireGuardBean
import io.nekohasekai.sagernet.fmt.trojan.TrojanBean
import io.nekohasekai.sagernet.group.CredentialDraft
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import moe.matsuri.nb4a.proxy.config.ConfigBean
import moe.matsuri.nb4a.proxy.xhttp.XhttpBean
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GroupCredentialStoreInstrumentedTest {
    @Test fun persistedStableOrderAndRollbackAcrossBatchBoundary() = runBlocking(Dispatchers.IO) {
        val dao = SagerDatabase.proxyDao
        val groups = SagerDatabase.groupDao
        val group = groups.createGroup(ProxyGroup(name = "Credential test"))
        val other = groups.createGroup(ProxyGroup(name = "Control"))
        fun row(owner: Long, order: Long, bean: AbstractBean): ProxyEntity {
            bean.initializeDefaultValues()
            return ProxyEntity(groupId = owner, userOrder = order, uuid = "record-$order", ping = 42).putBean(bean)
        }
        fun original() = TrojanBean().apply { password = "initial#fastup:tail" }
        val cycle = CredentialDraft.parse("a\nb\nc", true)!!
        val uniform = CredentialDraft.parse("uniform", false)!!
        fun snapshot() = dao.getByGroup(group).filter { it.trojanBean != null }.sortedWith(compareBy({ it.userOrder }, { it.id }))
        try {
            assertFalse(GroupCredentialStore.available(group))
            val wg = dao.addProxy(row(group, 2, WireGuardBean().apply { privateKey = "untouched" }))
            val chain = dao.addProxy(row(group, 3, ChainBean().apply { proxies = mutableListOf(wg) }))
            assertFalse(GroupCredentialStore.available(group))
            assertFalse(GroupCredentialStore.replace(group, uniform))
            // Deliberately insert out of order and with tied ranks, crossing the 128-row boundary.
            dao.insert((0..130).map { row(group, (it % 9).toLong(), original()) })
            val control = dao.addProxy(row(other, 0, original()))
            assertTrue(GroupCredentialStore.available(group))
            for (blocker in listOf(XhttpBean(), ConfigBean().apply {
                type = 1; config = """{"type":"ninja","password":"unused"}"""
            })) {
                val added = dao.addProxy(row(group, 999, blocker))
                assertFalse(GroupCredentialStore.available(group))
                assertFalse(GroupCredentialStore.replace(group, cycle))
                dao.deleteById(added)
                assertTrue(snapshot().all { it.trojanBean!!.password == "initial#fastup:tail" })
            }
            assertTrue(GroupCredentialStore.replace(group, cycle))
            snapshot().forEachIndexed { index, row ->
                assertEquals(cycle[index] + "#fastup:tail", row.trojanBean!!.password)
                assertEquals("record-${row.userOrder}", row.uuid)
                assertEquals(42, row.ping)
            }
            assertTrue(GroupCredentialStore.replace(group, uniform))
            assertTrue(snapshot().all { it.trojanBean!!.password == "uniform#fastup:tail" })
            assertEquals("initial#fastup:tail", dao.getById(control)!!.trojanBean!!.password)
            assertEquals("untouched", dao.getById(wg)!!.wgBean!!.privateKey)
            assertEquals(listOf(wg), dao.getById(chain)!!.chainBean!!.proxies)
        } finally {
            for (id in listOf(group, other)) { dao.deleteByGroup(id); groups.deleteById(id) }
        }
    }
}
