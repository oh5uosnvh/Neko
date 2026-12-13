package io.nekohasekai.sagernet.ui

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.nekohasekai.sagernet.GroupOrder
import io.nekohasekai.sagernet.GroupType
import io.nekohasekai.sagernet.backup.BackupRepository
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.fmt.socks.SOCKSBean
import io.nekohasekai.sagernet.ktx.applyDefaultValues
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NodeCardOrderInstrumentedTest {
    @Test fun originalOrderUsesStoredRanksAndNotDelayInMyGroup() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, SagerDatabase::class.java).build()
        try {
            val group = ProxyGroup(id = 1, name = "My group", type = GroupType.BASIC, order = GroupOrder.BY_DELAY)
            db.groupDao().createGroup(group)
            val dao = db.proxyDao()
            dao.insert(listOf(30L, 10L, 20L).mapIndexed { index, id ->
                ProxyEntity(id = id, groupId = group.id, userOrder = index + 1L,
                    status = 1, ping = 30 - index * 10).apply {
                    putBean(SOCKSBean().applyDefaultValues())
                }
            })
            assertEquals(listOf(20L, 10L, 30L), dao.getIdsByGroupByDelay(group.id))
            db.groupDao().updateOrder(group.id, GroupOrder.ORIGIN)
            assertEquals(GroupOrder.ORIGIN, db.groupDao().getOrder(group.id))
            assertEquals(listOf(30L, 10L, 20L), dao.getIdsByGroup(group.id))
        } finally {
            db.close()
        }
    }

    @Test fun syntheticBackupOrdersSurviveRequeryAndLeaveLiveFieldsIntact() {
        // Same version-1 groups/profiles parcel envelope as the supplied backup. This fixture
        // constructs every field and only writes to an in-memory Room database.
        val group = ProxyGroup(id = 1, name = "Sandbox reorder", order = GroupOrder.CUSTOM)
        val nodes = (1L..260L).map { id ->
            ProxyEntity(id = id, groupId = group.id, userOrder = (id + 1) / 2).apply {
                putBean(SOCKSBean().applyDefaultValues().apply {
                    name = "Sandbox node $id"
                    serverAddress = "192.0.2.1"
                    serverPort = 1080
                    username = "fixture-user"
                    password = "fixture-password"
                })
            }
        }
        val backup = JSONObject().put("version", 1)
            .put("groups", JSONArray(listOf(BackupRepository.encodeParcel(group))))
            .put("profiles", JSONArray(nodes.map { BackupRepository.encodeParcel(it) }))
        val decoded = BackupRepository.prepare(backup, BackupRepository.Selection(true, false, false))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, SagerDatabase::class.java).build()
        try {
            val dao = db.proxyDao()
            db.groupDao().createGroup(checkNotNull(decoded.groups).single())
            dao.insert(checkNotNull(decoded.profiles))
            dao.updateTraffic(1, tx = 425, rx = 576)
            val order = dao.getIdsByGroup(group.id).toMutableList()
            assertTrue(NodeCardOrder.move(order, 0, 257))
            assertTrue(NodeCardOrderStore.persist(db, group.id, GroupOrder.CUSTOM, order.toList()))
            assertEquals(GroupOrder.CUSTOM_MANUAL, db.groupDao().getOrder(group.id))
            assertEquals(order, dao.getIdsByGroup(group.id))
            assertEquals(425L, dao.getById(1)?.tx)
            assertEquals(576L, dao.getById(1)?.rx)
            assertFalse(NodeCardOrderStore.persist(db, group.id, GroupOrder.CUSTOM, order.reversed()))
            assertTrue(NodeCardOrder.move(order, 257, 1))
            assertTrue(NodeCardOrderStore.persist(db, group.id, GroupOrder.CUSTOM_MANUAL, order.toList()))
            assertEquals(order, dao.getIdsByGroup(group.id))
        } finally {
            db.close()
        }
    }
}
