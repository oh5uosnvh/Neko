package io.nekohasekai.sagernet.database

import androidx.sqlite.db.SupportSQLiteDatabase
import com.esotericsoftware.kryo.io.ByteBufferInput
import com.esotericsoftware.kryo.io.ByteBufferOutput
import io.nekohasekai.sagernet.GroupType
import org.junit.Assert.*
import org.junit.Test
import java.lang.reflect.Proxy

class GroupHostsPersistenceTest {
    @Test fun groupFiltersRoundTripInPrivateBackupAndStayIndependent() {
        val group = ProxyGroup(id = 44, type = GroupType.SUBSCRIPTION).apply {
            setNodeFilter(io.nekohasekai.sagernet.group.GroupNodeFilterScope.SUBSCRIPTION,
                io.nekohasekai.sagernet.group.GroupNodeFilter(
                    io.nekohasekai.sagernet.group.GroupNodeFilterMode.INCLUDE_AND_EXCLUDE,
                    "香港|新加坡", "测试|过期",
                ))
            setNodeFilter(io.nekohasekai.sagernet.group.GroupNodeFilterScope.CONFIGURATION,
                io.nekohasekai.sagernet.group.GroupNodeFilter(
                    io.nekohasekai.sagernet.group.GroupNodeFilterMode.EXCLUDE, "", "直连",
                ))
        }
        val bytes = ByteBufferOutput(2048, -1).also(group::serializeToBuffer).toBytes()
        val restored = ProxyGroup().apply { deserializeFromBuffer(ByteBufferInput(bytes)) }
        assertEquals(group.nodeFilter(io.nekohasekai.sagernet.group.GroupNodeFilterScope.SUBSCRIPTION),
            restored.nodeFilter(io.nekohasekai.sagernet.group.GroupNodeFilterScope.SUBSCRIPTION))
        assertEquals(group.nodeFilter(io.nekohasekai.sagernet.group.GroupNodeFilterScope.CONFIGURATION),
            restored.nodeFilter(io.nekohasekai.sagernet.group.GroupNodeFilterScope.CONFIGURATION))
    }

    @Test fun filterMigrationOnlyAddsIndependentColumnsToLiveAndUndoRows() {
        val sql = mutableListOf<String>()
        val database = Proxy.newProxyInstance(SupportSQLiteDatabase::class.java.classLoader,
            arrayOf(SupportSQLiteDatabase::class.java)) { _, method, args ->
            check(method.name == "execSQL")
            sql += args!![0] as String
            null
        } as SupportSQLiteDatabase
        SagerDatabase.MIGRATION_22_23.migrate(database)
        assertEquals(12, sql.size)
        assertTrue(sql[0].contains("proxy_groups"))
        assertTrue(sql[6].contains("undo_proxy_groups"))
        assertTrue(sql.any { it.contains("subscriptionFilterMode") && it.contains("DEFAULT 0") })
        assertTrue(sql.any { it.contains("configurationFilterIncludePattern") && it.contains("DEFAULT ''") })
    }

    @Test fun privateBackupRoundTripsButPublicSubscriptionShareOmitsHosts() {
        val group = ProxyGroup(id = 42, type = GroupType.SUBSCRIPTION,
            subscription = SubscriptionBean().apply { initializeDefaultValues(); link = "https://subscription.example/fixture" },
            hostsOverride = "private.example: 192.0.2.42", applyHosts = false)
        val bytes = ByteBufferOutput(2048, -1).also(group::serializeToBuffer).toBytes()
        val local = ProxyGroup().apply { deserializeFromBuffer(ByteBufferInput(bytes)) }
        assertEquals(group.hostsOverride, local.hostsOverride)
        assertFalse(local.applyHosts)
        group.export = true
        val share = ByteBufferOutput(2048, -1).also(group::serializeToBuffer).toBytes()
        assertFalse(String(share, Charsets.ISO_8859_1).contains("private.example"))
        val imported = ProxyGroup(hostsOverride = "stale: 192.0.2.1", applyHosts = false).apply {
            export = true; deserializeFromBuffer(ByteBufferInput(share))
        }
        assertNull(imported.hostsOverride)
        assertTrue(imported.applyHosts)
    }
    @Test fun localGroupRetainsSubscriptionMetadataAcrossTypeChanges() {
        val subscription = SubscriptionBean().apply {
            initializeDefaultValues()
            link = "https://subscription.example/config"
            customUserAgent = "fixture-agent"
        }
        val local = ProxyGroup(id = 43, type = GroupType.BASIC, name = "Local",
            subscription = subscription, hostsOverride = "host.example: 192.0.2.43")
        val bytes = ByteBufferOutput(2048, -1).also(local::serializeToBuffer).toBytes()
        val restored = ProxyGroup().apply { deserializeFromBuffer(ByteBufferInput(bytes)) }
        assertEquals(GroupType.BASIC, restored.type)
        assertEquals("https://subscription.example/config", restored.subscription?.link)
        assertEquals("fixture-agent", restored.subscription?.customUserAgent)
        assertEquals(local.hostsOverride, restored.hostsOverride)

        restored.type = GroupType.SUBSCRIPTION
        val switchedBack = ProxyGroup().apply {
            deserializeFromBuffer(ByteBufferInput(ByteBufferOutput(2048, -1).also(restored::serializeToBuffer).toBytes()))
        }
        assertEquals("https://subscription.example/config", switchedBack.subscription?.link)
    }

    @Test fun legacyVersionTwoGetsSafeDefaultsWithoutReadingNextRecord() {
        val output = ByteBufferOutput(2048, -1)
        output.writeInt(2); output.writeLong(7); output.writeLong(8); output.writeBoolean(false)
        output.writeString("legacy"); output.writeInt(GroupType.BASIC); output.writeInt(0)
        output.writeBoolean(false); output.writeLong(-1); output.writeLong(-1); output.writeString("https://dns.example/dns-query")
        output.writeInt(123456)
        val input = ByteBufferInput(output.toBytes())
        val group = ProxyGroup().apply { deserializeFromBuffer(input) }
        assertNull(group.hostsOverride); assertTrue(group.applyHosts)
        assertEquals(123456, input.readInt())
        assertEquals("https://dns.example/dns-query", group.outboundDns)
    }
    @Test fun migrationOnlyAddsColumnsAndNeverRewritesNodeCredentialsOrAddresses() {
        val sql = mutableListOf<String>()
        val database = Proxy.newProxyInstance(SupportSQLiteDatabase::class.java.classLoader,
            arrayOf(SupportSQLiteDatabase::class.java)) { _, method, args ->
            check(method.name == "execSQL")
            sql += args!![0] as String
            null
        } as SupportSQLiteDatabase
        SagerDatabase.MIGRATION_12_13.migrate(database)
        assertEquals(listOf(
            "ALTER TABLE `proxy_groups` ADD COLUMN `hostsOverride` TEXT",
            "ALTER TABLE `proxy_groups` ADD COLUMN `applyHosts` INTEGER NOT NULL DEFAULT 1",
        ), sql)
    }
}
