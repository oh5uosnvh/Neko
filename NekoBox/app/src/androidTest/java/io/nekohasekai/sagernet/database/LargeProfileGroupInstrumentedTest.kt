package io.nekohasekai.sagernet.database

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.nekohasekai.sagernet.group.RawUpdater
import io.nekohasekai.sagernet.ui.GroupCardLoading
import java.util.concurrent.Callable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LargeProfileGroupInstrumentedTest {
    @Test
    fun importsPagesCleansAndRestores10001Profiles() = runBlocking(Dispatchers.IO) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, SagerDatabase::class.java).build()
        try {
            val groupId = db.groupDao().createGroup(ProxyGroup(name = "Large import fixture"))
            val dao = db.proxyDao()
            // Inline SOCKS links only. The TEST-NET address is stored, never resolved or dialed.
            val text = (1..NODE_COUNT).joinToString("\n") { number ->
                "socks://$FIXTURE_ADDRESS:${port(number)}#node-$number"
            }
            val beans = requireNotNull(RawUpdater.parseRaw(text))
            assertEquals(NODE_COUNT, beans.size)

            val inserted = ProfileBulkImport.insert(db, groupId, beans)
            assertEquals(NODE_COUNT, inserted.size)
            assertEquals(NODE_COUNT, inserted.toSet().size)
            assertEquals(NODE_COUNT.toLong(), dao.countByGroup(groupId))
            val empty = db.groupDao().createGroup(ProxyGroup(name = "Empty count fixture"))
            assertEquals(emptyList<ProxyEntity.Dao.GroupCount>(), dao.countGroups(listOf(empty)))
            assertEquals(listOf(ProxyEntity.Dao.GroupCount(groupId, NODE_COUNT.toLong())),
                dao.countGroups(listOf(groupId, empty)))

            // A distant-group jump exposes every ordered ID, hydrating 30 entities per stage.
            val ordered = dao.getIdsByGroup(groupId)
            assertEquals(inserted, ordered)
            var start = 0
            val stages = GroupCardLoading.plan(ordered.size, cold = true)
            assertEquals(listOf(30, 60, NODE_COUNT), stages.map { it.visibleThrough })
            for (stage in stages) {
                val page = ordered.subList(start, stage.hydrateThrough)
                assertEquals(30, page.size)
                assertPage(dao, page, firstNumber = start + 1)
                start = stage.visibleThrough
            }
            val lastPageStart = ordered.lastIndex / CARD_PAGE_SIZE * CARD_PAGE_SIZE
            val lastPage = ordered.drop(lastPageStart)
            assertEquals(11, lastPage.size)
            assertPage(dao, lastPage, firstNumber = lastPageStart + 1)

            // All nodes except #2 share an endpoint. Keep the first duplicate and the
            // explicitly protected active node, even though the latter is a duplicate.
            val active = ordered[5_000]
            val survivors = listOf(ordered[0], ordered[1], active)
            val expectedRemoved = ordered - survivors.toSet()
            val batch = db.undoTransaction {
                val candidates = DurableDeleteManager.cleanupCandidates(
                    db, this, groupId, duplicate = true, active = setOf(active), hideAddress = true,
                )
                assertEquals(expectedRemoved, candidates.ids)
                assertEquals((3..52).map { "node-$it" }, candidates.names)
                requireNotNull(removeNodes(DeleteKind.NODES, groupId, candidates.ids))
            }
            assertEquals(9_998, batch.count)
            assertEquals(3L, dao.countByGroup(groupId))
            assertEquals(survivors, dao.getIdsByGroup(groupId))

            db.undoTransaction {
                assertEquals(batch, get(batch.id)?.first)
                assertTrue(restore(batch, DeleteKind.NODES))
                assertNull(get(batch.id))
            }
            assertEquals(NODE_COUNT.toLong(), dao.countByGroup(groupId))
            assertEquals(ordered, dao.getIdsByGroup(groupId))
            assertPage(dao, lastPage, firstNumber = lastPageStart + 1)
        } finally {
            db.close()
        }
    }

    private fun assertPage(dao: ProxyEntity.Dao, ids: List<Long>, firstNumber: Int) {
        val rows = dao.getEntities(ids).associateBy { it.id }
        assertEquals(ids.size, rows.size)
        ids.forEachIndexed { index, id ->
            val number = firstNumber + index
            val row = rows.getValue(id)
            val bean = requireNotNull(row.socksBean)
            assertEquals(number.toLong(), row.userOrder)
            assertEquals("node-$number", bean.name)
            assertEquals(FIXTURE_ADDRESS, bean.serverAddress)
            assertEquals(port(number), requireNotNull(bean.serverPort))
        }
    }

    private fun <T> SagerDatabase.undoTransaction(block: DeleteUndoStore.() -> T): T =
        runInTransaction(Callable { DeleteUndoStore(openHelper.writableDatabase, now = 1_234L).block() })

    private fun port(number: Int) = if (number == 2) 1081 else 1080

    private companion object {
        const val NODE_COUNT = 10_001
        const val CARD_PAGE_SIZE = GroupCardLoading.BATCH_SIZE
        const val FIXTURE_ADDRESS = "192.0.2.1"
    }
}
