package io.nekohasekai.sagernet.database

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.nekohasekai.sagernet.ui.LatencyTestScope
import io.nekohasekai.sagernet.ui.LatencyTestStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LatencyWriterInstrumentedTest {
    @Test fun batchUsesCurrentOwnershipAndChangesOnlyTheMeasuredColumns() = withDatabase { db ->
        val dao = db.proxyDao()
        val group = db.groupDao().createGroup(ProxyGroup(name = "Tested group"))
        val other = db.groupDao().createGroup(ProxyGroup(name = "Other group"))
        val (good, bad, moved, deleted) = dao.insertAndGetIds(listOf(
            ProxyEntity(groupId = group, userOrder = 3L, tx = 10L, rx = 20L, status = 0, ping = 40),
            ProxyEntity(groupId = group, userOrder = 2L, status = 2, ping = 50, error = "old"),
            ProxyEntity(groupId = other, userOrder = 1L, status = 1, ping = 60),
            ProxyEntity(groupId = group, userOrder = 1L, status = 3, ping = 70),
        ))
        fun targets(scope: LatencyTestScope) = dao.getLatencyTargets(group).filter {
            LatencyTestStatus.matches(it.status, scope)
        }.map { it.id }
        assertEquals(listOf(deleted, bad, good), targets(LatencyTestScope.ALL))
        assertEquals(listOf(deleted, bad), targets(LatencyTestScope.FAILED))
        assertEquals(listOf(good), targets(LatencyTestScope.UNTESTED))
        dao.deleteById(deleted)
        db.withLatencyWriter { write ->
            assertTrue(write(bad, group, 3, 50, "timeout"))
            assertTrue(write(good, group, 1, 12, null))
            assertFalse(write(good, group, 1, 12, null))
            assertFalse(write(deleted, group, 1, 12, ""))
            assertFalse(write(moved, group, 1, 12, ""))
        }
        val success = checkNotNull(dao.getById(good))
        assertEquals(1, success.status)
        assertEquals(12, success.ping)
        assertNull(success.error)
        assertEquals(3L, success.userOrder)
        assertEquals(10L, success.tx)
        assertEquals(20L, success.rx)
        val failure = checkNotNull(dao.getById(bad))
        assertEquals(3, failure.status)
        assertEquals(50, failure.ping)
        assertEquals("timeout", failure.error)
        assertEquals(60, dao.getById(moved)!!.ping)
        assertNull(dao.getById(deleted))
    }

    @Test fun supersessionDuringBatchRollsBackAlreadyExecutedUpdates() = withDatabase { db ->
        val group = db.groupDao().createGroup(ProxyGroup(name = "Rollback group"))
        val dao = db.proxyDao()
        val id = dao.insertAndGetIds(listOf(ProxyEntity(groupId = group, ping = 88))).single()
        val superseded = kotlinx.coroutines.CancellationException("test token replaced")
        val thrown = runCatching {
            db.withLatencyWriter { write ->
                assertTrue(write(id, group, 1, 14, ""))
                throw superseded
            }
        }.exceptionOrNull()
        assertTrue(thrown === superseded)
        assertEquals(0, dao.getById(id)!!.status)
        assertEquals(88, dao.getById(id)!!.ping)
    }

    private fun withDatabase(block: (SagerDatabase) -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, SagerDatabase::class.java).build()
        try {
            block(db)
        } finally {
            db.close()
        }
    }
}
