package io.nekohasekai.sagernet.database

import android.database.Cursor
import androidx.sqlite.db.SupportSQLiteDatabase
import io.nekohasekai.sagernet.fmt.KryoConverters
import io.nekohasekai.sagernet.fmt.v2ray.VMessBean
import moe.matsuri.nb4a.proxy.config.ConfigBean
import moe.matsuri.nb4a.proxy.xhttp.XhttpBean
import org.junit.Assert.*
import org.junit.Test
import java.lang.reflect.Proxy

/** Executes the production migration against a recording SQLite boundary, without Android startup. */
class NativeProtocolMigrationTest {
    @Test fun migrationUpdatesOnlyBeanColumnsAndLeavesUnrecognizedRowsAlone() {
        val raw = ConfigBean().apply {
            type = 1; name = "migration-fixture"
            config = """{"type":"xhttp","server":"192.0.2.44","server_port":9443,"password":"fixture","sess":"${"aa".repeat(68)}","auth":"01020304","connect_timeout":"9s"}"""
            customOutboundJson = """{"connect_timeout":"10s"}"""
            customConfigJson = """{"log":{"level":"debug"}}"""
            initializeDefaultValues()
        }
        val invalid = raw.clone().apply { config = "{broken" }
        val unrelated = raw.clone().apply { config = """{"type":"ninja","server":"192.0.2.44","server_port":443}""" }
        val legacyVless = VMessBean().apply { uuid = "fixture"; initializeDefaultValues(); alterId = -2 }
        val rows = listOf(71L to KryoConverters.serialize(raw), 72L to KryoConverters.serialize(invalid), 73L to KryoConverters.serialize(unrelated))
        val statements = mutableListOf<Pair<String, Array<*>?>>()
        fun cursor(data: List<Pair<Long, ByteArray>>): Cursor {
            var index = -1
            return Proxy.newProxyInstance(Cursor::class.java.classLoader, arrayOf(Cursor::class.java)) { _, method, args ->
                when (method.name) {
                    "moveToNext" -> ++index < data.size
                    "getLong" -> data[index].first
                    "getBlob" -> data[index].second
                    "close" -> null
                    else -> error("Unexpected cursor call ${method.name}")
                }
            } as Cursor
        }
        val database = Proxy.newProxyInstance(SupportSQLiteDatabase::class.java.classLoader, arrayOf(SupportSQLiteDatabase::class.java)) { _, method, args ->
            when (method.name) {
                "execSQL" -> { statements += args!![0] as String to (args.getOrNull(1) as? Array<*>); null }
                "query" -> if ((args!![0] as String).contains("configBean")) cursor(rows)
                    else cursor(listOf(81L to KryoConverters.serialize(legacyVless)))
                else -> error("Unexpected database call ${method.name}")
            }
        } as SupportSQLiteDatabase
        SagerDatabase.MIGRATION_11_12.migrate(database)
        assertEquals(3, statements.size)
        assertEquals("ALTER TABLE `proxy_entities` ADD COLUMN `xhttpBean` BLOB", statements[0].first)
        assertEquals("UPDATE proxy_entities SET type = 26, xhttpBean = ?, configBean = NULL WHERE id = ?", statements[1].first)
        assertEquals(71L, statements[1].second!![1])
        val migrated = KryoConverters.deserializeStrict(XhttpBean(), statements[1].second!![0] as ByteArray)
        assertEquals("fixture", migrated.password); assertEquals("aa".repeat(68), migrated.sess)
        assertEquals("01020304", migrated.auth); assertEquals(9443, migrated.serverPort)
        assertEquals(raw.customOutboundJson, migrated.customOutboundJson)
        assertEquals(raw.customConfigJson, migrated.customConfigJson)
        assertEquals(81L, statements[2].second!![1])
        val vless = KryoConverters.deserializeStrict(VMessBean(), statements[2].second!![0] as ByteArray)
        assertEquals(-1, vless.alterId); assertEquals("fixture#x365", vless.uuid)
        assertFalse(statements.any { it.first.contains("DELETE", true) || it.first.contains("DROP", true) })
    }
}
