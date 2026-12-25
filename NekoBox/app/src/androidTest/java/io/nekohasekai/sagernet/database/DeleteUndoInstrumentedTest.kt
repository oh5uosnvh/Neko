package io.nekohasekai.sagernet.database

import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.nekohasekai.sagernet.fmt.internal.ChainBean
import io.nekohasekai.sagernet.fmt.socks.SOCKSBean
import io.nekohasekai.sagernet.group.DuplicateGroupScanner
import java.util.concurrent.Callable
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DeleteUndoInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val databaseName = "durable-delete-test.db"
    private val now = 1234L

    @get:Rule
    val migration = MigrationTestHelper(instrumentation, SagerDatabase::class.java)

    @After fun clean() { context.deleteDatabase(databaseName) }

    private fun open() = Room.databaseBuilder(context, SagerDatabase::class.java, databaseName)
        .addMigrations(
            SagerDatabase.MIGRATION_16_17,
            SagerDatabase.MIGRATION_17_18,
            SagerDatabase.MIGRATION_18_19,
            SagerDatabase.MIGRATION_19_20,
            SagerDatabase.MIGRATION_20_21,
            SagerDatabase.MIGRATION_21_22,
            SagerDatabase.MIGRATION_22_23,
        ).build()

    private inline fun <T> SagerDatabase.use(block: (SagerDatabase) -> T): T =
        try { block(this) } finally { close() }

    private fun <T> SagerDatabase.undo(time: Long = now, block: DeleteUndoStore.() -> T): T =
        runInTransaction(Callable { DeleteUndoStore(openHelper.writableDatabase, time).block() })

    private fun profile(group: Long, order: Long, name: String = "profile") = ProxyEntity(
        groupId = group, userOrder = order, status = 2, ping = 49, tx = 123L, rx = 456L,
        entryIp = "192.0.2.5", exitProvider = "ISP fixture",
    ).putBean(SOCKSBean().apply {
        initializeDefaultValues()
        this.name = name
        serverAddress = "private.endpoint.example"
        serverPort = 1080
    })

    @Test fun duplicateGroupBatchRejectsRunningNodesAndRestoresDetachedRule() {
        val batch = open().use { db ->
            for (id in 1L..3L) {
                db.groupDao().createGroup(ProxyGroup(id = id, userOrder = id, name = "group-$id"))
                db.proxyDao().addProxy(profile(id, 1L).copy(id = id))
            }
            val expected = runBlocking { DuplicateGroupScanner.scan(db.groupDao().allGroups(), db.proxyDao()::getByGroup) }
            assertEquals(listOf(2L, 3L), expected.single().duplicates.map { it.id })
            db.rulesDao().createRule(RuleEntity(id = 7L, outbound = 3L))
            db.undo {
                assertNull(DurableDeleteManager.removeVerifiedDuplicateGroups(db, this, expected, setOf(3L)))
                assertEquals(listOf(1L, 2L, 3L), ids("SELECT id FROM proxy_groups ORDER BY id"))
                assertTrue(ids("SELECT id FROM delete_undo_batches").isEmpty())
            }
            db.undo {
                val token = requireNotNull(DurableDeleteManager.removeVerifiedDuplicateGroups(db, this, expected, emptySet()))
                assertEquals(0L, db.rulesDao().getById(7L)?.outbound)
                assertEquals(2, token.count)
                assertEquals(listOf(2L, 3L), archivedGroupIds(token.id).sorted())
                assertEquals(listOf(token.id), ids("SELECT id FROM delete_undo_batches"))
                assertEquals(listOf(1L), ids("SELECT id FROM proxy_groups"))
                token
            }
        }
        open().use { db ->
            assertEquals(listOf(2L, 3L), db.undo(now + DeleteUndoStore.WINDOW_MS) { expiredGroups().sorted() })
            db.undo {
                assertEquals(batch to DeleteKind.DUPLICATE_GROUPS, get(batch.id))
                assertTrue(restore(batch, DeleteKind.DUPLICATE_GROUPS))
                assertNull(get(batch.id))
                assertEquals(3L, db.rulesDao().getById(7L)?.outbound)
                assertEquals(listOf(1L, 2L, 3L), ids("SELECT id FROM proxy_groups ORDER BY id"))
                assertEquals(listOf(1L, 2L, 3L), ids("SELECT id FROM proxy_entities ORDER BY id"))
            }
            assertEquals(123L, db.proxyDao().getById(2L)?.tx)
            assertEquals(456L, db.proxyDao().getById(3L)?.rx)
        }
    }

    @Test fun stagedGroupsRecheckLiveNodesAndReferencesAtTheCommitBoundary() {
        open().use { db ->
            for (id in 1L..4L) {
                db.groupDao().createGroup(ProxyGroup(id = id, userOrder = id, name = "group-$id",
                    frontProxy = if (id == 2L) 3L else -1L))
                db.proxyDao().addProxy(profile(id, 1L).copy(id = id))
            }
            db.undo {
                val requested = setOf(2L, 3L, 4L)
                assertEquals(requested, DurableDeleteManager.removableStagedGroups(db, this, requested, emptySet()))
                assertEquals(listOf(1L, 2L, 3L, 4L), ids("SELECT id FROM proxy_groups ORDER BY id"))
                val removable = DurableDeleteManager.removableStagedGroups(db, this, requested, setOf(2L))
                assertEquals(setOf(3L, 4L), removable)
                removable.forEach(::removeGroup)
                assertEquals(listOf(1L, 2L), ids("SELECT id FROM proxy_groups ORDER BY id"))
                assertEquals(-1L, db.groupDao().getById(2L)?.frontProxy)
            }
        }
    }

    @Test fun batchedRoutesKeepBuiltinSuppressionAndRestoreExactOrder() {
        open().use { db ->
            val first = RuleEntity(id = 7, userOrder = 8, builtinKey = "fixture-rule")
            val second = RuleEntity(id = 9, userOrder = 3)
            db.rulesDao().createRule(first)
            db.rulesDao().createRule(second)
            db.undo {
                val batch = checkNotNull(removeRules(listOf(first, second)))
                assertEquals(2, batch.count)
                assertEquals(setOf("fixture-rule"), deletedBuiltinKeys())
                assertTrue(ids("SELECT id FROM rules").isEmpty())
                assertTrue(restore(batch, DeleteKind.ROUTES))
                assertEquals(listOf(9L, 7L), ids("SELECT id FROM rules ORDER BY userOrder"))
                assertTrue(deletedBuiltinKeys().isEmpty())
            }
        }
    }

    @Test fun migrationValidatesAndPreservesLegacyColumnsAndOpaqueSnapshotBytes() {
        migration.createDatabase(databaseName, 16).use { old ->
            old.execSQL("""INSERT INTO proxy_groups (id, userOrder, ungrouped, name, type, subscription, `order`,
                isSelector, frontProxy, landingProxy, hostsOverride, directDnsOverride, dohEnabled, rewriteHosts)
                VALUES (8, 42, 0, 'restorable', 1, X'01020304', 0, 1, -1, -1, 'fixture-hosts', 'fixture-dns', 0, 1)""")
            old.execSQL("""INSERT INTO proxy_entities (id, groupId, type, userOrder, tx, rx, status, ping, uuid, ssrBean)
                VALUES (9, 8, 27, 3, 123, 456, 2, 80, 'fixture', X'FF0008')""")
        }
        migration.runMigrationsAndValidate(
            databaseName, 23, true,
            SagerDatabase.MIGRATION_16_17,
            SagerDatabase.MIGRATION_17_18,
            SagerDatabase.MIGRATION_18_19,
            SagerDatabase.MIGRATION_19_20,
            SagerDatabase.MIGRATION_20_21,
            SagerDatabase.MIGRATION_21_22,
            SagerDatabase.MIGRATION_22_23,
        ).close()
        val batch = open().use { db ->
            db.undo {
                assertEquals(listOf(9L), ids("SELECT id FROM proxy_entities WHERE groupId = 8"))
                removeGroup(8L)
            }
        }
        open().use { db ->
            db.undo {
                assertEquals(batch, get(batch.id)?.first)
                assertTrue(restore(batch, DeleteKind.GROUP))
                assertNull(get(batch.id))
            }
            db.openHelper.writableDatabase.query("SELECT hex(subscription), hostsOverride, directDnsOverride, dohEnabled, rewriteHosts FROM proxy_groups WHERE id = 8").use {
                assertTrue(it.moveToFirst())
                assertEquals(listOf("01020304", "fixture-hosts", "fixture-dns", "0", "1"), (0..4).map(it::getString))
            }
            db.openHelper.writableDatabase.query("SELECT hex(ssrBean), tx, rx, status FROM proxy_entities WHERE id = 9").use {
                assertTrue(it.moveToFirst())
                assertEquals(listOf("FF0008", "123", "456", "2"), (0..3).map(it::getString))
            }
        }
    }

    @Test fun mgFourMigrationAddsGroupEndpointAndLegacyRulesToLiveAndUndoTables() {
        migration.createDatabase(databaseName, 17).use { old ->
            old.execSQL("""INSERT INTO proxy_groups (id, userOrder, ungrouped, name, type, `order`,
                isSelector, frontProxy, landingProxy) VALUES (8, 42, 0, 'original', 0, 0, 0, -1, -1)""")
        }
        open().use { db ->
            val group = requireNotNull(db.groupDao().getById(8))
            assertNull(group.connectionTestOverride)
            assertNull(group.importedDnsYaml)
            assertNull(group.importedHostsYaml)
            val ruleId = db.rulesDao().createRule(RuleEntity(name = "legacy", enabled = true,
                legacyRuleSets = "rssite:https://rules.example/fixture.srs"))
            assertEquals("rssite:https://rules.example/fixture.srs", db.rulesDao().getById(ruleId)?.legacyRuleSets)
            db.openHelper.writableDatabase.query("SELECT legacyRuleSets FROM undo_rules LIMIT 0").close()
            db.openHelper.writableDatabase.query("SELECT connectionTestOverride FROM undo_proxy_groups LIMIT 0").close()
            val seeded = group.copy(
                importedDnsYaml = "nameserver: [https://resolver.example/dns-query]",
                importedHostsYaml = "node.example: 192.0.2.5",
                dohOverride = "",
            )
            db.groupDao().updateGroup(seeded)
            db.undo {
                val batch = requireNotNull(removeGroup(seeded.id))
                assertTrue(restore(batch, DeleteKind.GROUP))
            }
            assertEquals(seeded, db.groupDao().getById(seeded.id))
        }
    }

    @Test fun largeCleanupPreservesActiveReferencesAndUntestedNodesAndRestoresAfterReopen() {
        val batch = open().use { db ->
            val groupId = db.groupDao().createGroup(ProxyGroup(name = "large"))
            val scope = (1L..1250L).map { profile(groupId, it, "node $it") }
            db.proxyDao().insert(scope)
            val nodes = db.proxyDao().getByGroup(groupId)
            nodes.take(2).forEachIndexed { index, row -> db.proxyDao().updateProxy(row.copy(status = index)) }
            val active = nodes[2].id
            db.rulesDao().createRule(RuleEntity(outbound = nodes[3].id))
            val external = db.groupDao().createGroup(ProxyGroup(frontProxy = nodes[4].id))
            val innerChain = db.proxyDao().addProxy(ProxyEntity(groupId = groupId, status = 2).putBean(
                ChainBean().apply { initializeDefaultValues(); proxies = mutableListOf(nodes[5].id) }
            ))
            db.proxyDao().addProxy(ProxyEntity(groupId = external).putBean(
                ChainBean().apply { initializeDefaultValues(); proxies = mutableListOf(innerChain) }
            ))
            db.undo {
                val candidates = DurableDeleteManager.cleanupCandidates(db, this, groupId, false, setOf(active))
                assertEquals(1244, candidates.ids.size)
                val batch = requireNotNull(removeNodes(DeleteKind.NODES, groupId, candidates.ids))
                assertEquals(nodes.take(6).map { it.id }.toSet() + innerChain, db.proxyDao().getIdsByGroup(groupId).toSet())
                batch
            }
        }
        open().use { db ->
            db.undo {
                assertEquals(batch, get(batch.id)?.first)
                assertTrue(restore(batch, DeleteKind.NODES))
                assertFalse(get(batch.id) != null)
            }
            assertEquals(1251L, db.proxyDao().countByGroup(batch.groupId))
            assertEquals(123L, db.proxyDao().getByGroup(batch.groupId).last().tx)
        }
    }

    @Test fun duplicatePreviewCapsNamesKeepsFirstAndAppliesAddressPrivacy() {
        open().use { db ->
            val group = db.groupDao().createGroup(ProxyGroup())
            db.proxyDao().insert((1L..64L).map { profile(group, it, "private.endpoint.example") })
            val first = db.proxyDao().getIdsByGroup(group).first()
            db.undo {
                val result = DurableDeleteManager.cleanupCandidates(db, this, group, true, emptySet(), hideAddress = true)
                assertEquals(63, result.ids.size)
                assertEquals(50, result.names.size)
                assertTrue(result.names.none { "private.endpoint.example" in it })
                assertFalse(first in result.ids)
            }
        }
    }

    @Test fun nodeStagingLeavesDbUntouchedAndCommitRechecksAllGroupsInOneTransaction() {
        open().use { db ->
            val first = db.groupDao().createGroup(ProxyGroup(name = "first"))
            val second = db.groupDao().createGroup(ProxyGroup(name = "second"))
            val a = db.proxyDao().addProxy(profile(first, 1))
            val b = db.proxyDao().addProxy(profile(second, 1))
            val recovered = db.proxyDao().addProxy(profile(second, 2))
            val guarded = db.proxyDao().addProxy(profile(first, 2))
            val pending = io.nekohasekai.sagernet.ui.PendingNodeDeletion<NodeDeletionTarget>()
            val initial = mapOf(a to NodeDeletionTarget(first), guarded to NodeDeletionTarget(first))
            val later = mapOf(b to NodeDeletionTarget(second), recovered to NodeDeletionTarget(second, false))
            fun stage(targets: Map<Long, NodeDeletionTarget>) = db.undo {
                pending.stage(DurableDeleteManager.validatedNodeDeletion(db, this, targets, emptySet()))
            }
            stage(initial)
            stage(later)
            assertEquals(initial.keys + later.keys, pending.hiddenIds)
            assertEquals(2L, db.proxyDao().countByGroup(first))
            assertEquals(2L, db.proxyDao().countByGroup(second))
            assertEquals(initial + later, pending.undo())
            assertTrue(pending.beginCommit().isEmpty())
            assertEquals(2L, db.proxyDao().countByGroup(first))
            assertEquals(2L, db.proxyDao().countByGroup(second))

            stage(initial)
            stage(later)
            db.proxyDao().updateProxy(requireNotNull(db.proxyDao().getById(recovered)).copy(status = 1))
            val commit = pending.beginCommit()
            db.undo {
                assertEquals(setOf(a, b), DurableDeleteManager.applyNodeDeletion(db, this, commit, setOf(guarded)).keys)
                assertEquals(listOf(guarded), db.proxyDao().getIdsByGroup(first))
                assertEquals(listOf(recovered), db.proxyDao().getIdsByGroup(second))
            }
        }
    }

    @Test fun builtinRouteDoesNotRegenerateAndUndoRestoresExactOrderAndCache() {
        val route = RuleEntity(name = "cached local name", enabled = true, userOrder = 17,
            builtinKey = "remote_google",
            domains = "fixture.example", cachedRuleCount = 1, subscriptionState = "ready")
        val batch = open().use { db ->
            route.id = db.rulesDao().createRule(route)
            db.undo { removeRule(route) }
        }
        open().use { db ->
            assertFalse(DefaultRouteStore.ensure(db).any { it.builtinKey == route.builtinKey })
            db.undo { assertTrue(restore(batch, DeleteKind.ROUTES)) }
            assertEquals(route, db.rulesDao().getById(route.id))
            db.undo { removeRule(route) }
            db.undo(now + DeleteUndoStore.WINDOW_MS) { prune() }
            assertFalse(DefaultRouteStore.ensure(db).any { it.builtinKey == route.builtinKey })
            assertFalse(DefaultRouteStore.ensure(db, reset = true).any { it.builtinKey == route.builtinKey })
        }
    }

    @Test fun undoRefusesIdCollisionsAndRollbackLeavesOriginalRows() {
        open().use { db ->
            val group = db.groupDao().createGroup(ProxyGroup())
            val original = profile(group, 1)
            original.id = db.proxyDao().addProxy(original)
            assertThrows(IllegalStateException::class.java) {
                db.undo { removeNodes(DeleteKind.NODES, group, listOf(original.id)); error("fixture failure") }
            }
            assertNotNull(db.proxyDao().getById(original.id))
            val batch = db.undo { requireNotNull(removeNodes(DeleteKind.NODES, group, listOf(original.id))) }
            db.proxyDao().addProxy(original.copy(tx = 789L))
            db.undo { assertFalse(restore(batch, DeleteKind.NODES)) }
            assertEquals(789L, requireNotNull(db.proxyDao().getById(original.id)).tx)
        }
    }
}
