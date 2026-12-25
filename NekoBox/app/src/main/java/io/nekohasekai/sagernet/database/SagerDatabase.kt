package io.nekohasekai.sagernet.database

import androidx.room.AutoMigration
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.fmt.KryoConverters
import io.nekohasekai.sagernet.fmt.gson.GsonConverters
import moe.matsuri.nb4a.proxy.xhttp.toNativeXhttpOrNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor

@Database(
    entities = [
        ProxyGroup::class, ProxyEntity::class, RuleEntity::class, DeleteUndoRecord::class,
        UndoProxyGroup::class, UndoProxyEntity::class, UndoRule::class, DeletedBuiltinRoute::class, UndoGroupReference::class,
    ],
    version = 23,
    autoMigrations = [
        AutoMigration(from = 3, to = 4),
        AutoMigration(from = 4, to = 5),
        AutoMigration(from = 5, to = 6),
        AutoMigration(from = 6, to = 7),
        AutoMigration(from = 7, to = 8),
        AutoMigration(from = 8, to = 9),
        // 只新增可空组 DNS 列；旧订阅 BLOB 原样保留，由 ProxyGroup 兼容读取。
        AutoMigration(from = 9, to = 10),
        // v11：节点入口/出口地址与归属（可空，默认空串），不改动已有数据。
        AutoMigration(from = 10, to = 11),
    ]
)
@TypeConverters(value = [KryoConverters::class, GsonConverters::class])
abstract class SagerDatabase : RoomDatabase() {

    companion object {
        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE `proxy_entities` ADD COLUMN `shadowTLSBean` BLOB")
                database.execSQL("ALTER TABLE `proxy_groups` ADD COLUMN `isSelector` INTEGER NOT NULL DEFAULT 0")
                database.execSQL("ALTER TABLE `proxy_groups` ADD COLUMN `frontProxy` INTEGER NOT NULL DEFAULT -1")
                database.execSQL("ALTER TABLE `proxy_groups` ADD COLUMN `landingProxy` INTEGER NOT NULL DEFAULT -1")
            }
        }

        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE `proxy_entities` ADD COLUMN `mieruBean` BLOB")
            }
        }

        val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE `proxy_entities` ADD COLUMN `xhttpBean` BLOB")
                // Update only the bean/type columns in-place: IDs, groups, counters and order survive.
                database.query("SELECT id, configBean FROM proxy_entities WHERE type = 998").use { cursor ->
                    while (cursor.moveToNext()) {
                        val raw = runCatching {
                            KryoConverters.deserializeStrict(moe.matsuri.nb4a.proxy.config.ConfigBean(), cursor.getBlob(1))
                        }.getOrNull() ?: continue
                        val native = raw.toNativeXhttpOrNull() ?: continue
                        database.execSQL(
                            "UPDATE proxy_entities SET type = 26, xhttpBean = ?, configBean = NULL WHERE id = ?",
                            arrayOf(KryoConverters.serialize(native), cursor.getLong(0))
                        )
                    }
                }
                database.query("SELECT id, vmessBean FROM proxy_entities WHERE type = 4").use { cursor ->
                    while (cursor.moveToNext()) {
                        val bean = runCatching {
                            KryoConverters.deserializeStrict(io.nekohasekai.sagernet.fmt.v2ray.VMessBean(), cursor.getBlob(1))
                        }.getOrNull() ?: continue
                        if (!bean.isX365) continue
                        database.execSQL("UPDATE proxy_entities SET vmessBean = ? WHERE id = ?",
                            arrayOf(KryoConverters.serialize(bean), cursor.getLong(0)))
                    }
                }
            }
        }

        val MIGRATION_12_13 = object : Migration(12, 13) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE `proxy_groups` ADD COLUMN `hostsOverride` TEXT")
                database.execSQL("ALTER TABLE `proxy_groups` ADD COLUMN `applyHosts` INTEGER NOT NULL DEFAULT 1")
            }
        }

        val MIGRATION_13_14 = object : Migration(13, 14) {
            override fun migrate(database: SupportSQLiteDatabase) {
                // Additive only: existing rules, profiles, group hosts and serialized v3 blobs survive.
                database.execSQL("ALTER TABLE `rules` ADD COLUMN `builtinKey` TEXT NOT NULL DEFAULT ''")
                database.execSQL("ALTER TABLE `rules` ADD COLUMN `sourceUrl` TEXT NOT NULL DEFAULT ''")
                database.execSQL("ALTER TABLE `rules` ADD COLUMN `subscriptionState` TEXT NOT NULL DEFAULT ''")
                database.execSQL("ALTER TABLE `rules` ADD COLUMN `lastUpdateError` TEXT NOT NULL DEFAULT ''")
                database.execSQL("ALTER TABLE `rules` ADD COLUMN `cachedRuleCount` INTEGER NOT NULL DEFAULT 0")
                database.execSQL("ALTER TABLE `rules` ADD COLUMN `skippedRuleCount` INTEGER NOT NULL DEFAULT 0")
            }
        }

        val MIGRATION_14_15 = object : Migration(14, 15) {
            override fun migrate(database: SupportSQLiteDatabase) {
                // Some older forks already have the historical nullable SSR BLOB column.
                val hasSsrColumn = database.query("PRAGMA table_info(`proxy_entities`)").use { cursor ->
                    val name = cursor.getColumnIndexOrThrow("name")
                    generateSequence { if (cursor.moveToNext()) cursor.getString(name) else null }
                        .any { it.equals("ssrBean", ignoreCase = true) }
                }
                if (!hasSsrColumn) database.execSQL("ALTER TABLE `proxy_entities` ADD COLUMN `ssrBean` BLOB")
            }
        }

        val MIGRATION_15_16 = object : Migration(15, 16) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE `proxy_groups` ADD COLUMN `directDnsOverride` TEXT")
                database.execSQL("ALTER TABLE `proxy_groups` ADD COLUMN `dohOverride` TEXT")
                database.execSQL("ALTER TABLE `proxy_groups` ADD COLUMN `dohEnabled` INTEGER NOT NULL DEFAULT 1")
                database.execSQL("ALTER TABLE `proxy_groups` ADD COLUMN `rewriteHosts` INTEGER NOT NULL DEFAULT 0")
            }
        }

        val MIGRATION_16_17 = object : Migration(16, 17) {
            override fun migrate(database: SupportSQLiteDatabase) = DeleteUndoSchema.create(database)
        }

        val MIGRATION_17_18 = object : Migration(17, 18) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE `proxy_groups` ADD COLUMN `connectionTestOverride` TEXT")
                database.execSQL("ALTER TABLE `undo_proxy_groups` ADD COLUMN `connectionTestOverride` TEXT")
                database.execSQL("ALTER TABLE `rules` ADD COLUMN `legacyRuleSets` TEXT NOT NULL DEFAULT ''")
                database.execSQL("ALTER TABLE `undo_rules` ADD COLUMN `legacyRuleSets` TEXT NOT NULL DEFAULT ''")
            }
        }

        val MIGRATION_18_19 = object : Migration(18, 19) {
            override fun migrate(database: SupportSQLiteDatabase) {
                for (table in listOf("proxy_groups", "undo_proxy_groups")) {
                    database.execSQL("ALTER TABLE `$table` ADD COLUMN `importedDnsYaml` TEXT")
                    database.execSQL("ALTER TABLE `$table` ADD COLUMN `importedHostsYaml` TEXT")
                }
            }
        }

        val MIGRATION_19_20 = object : Migration(19, 20) {
            override fun migrate(database: SupportSQLiteDatabase) {
                // Old editors locked domains/IP on catalog cards. READY/STALE cache contents
                // can be large: classify and delete in SQLite without loading them into Room.
                for ((key, folder) in RetiredRouteCatalog.folders) {
                    database.execSQL("""
                        DELETE FROM rules WHERE builtinKey = ? AND name = ? AND sourceUrl = ?
                            AND enabled = 1 AND outbound = 0 AND config = '' AND packages = ''
                            AND port = '' AND sourcePort = '' AND network = '' AND source = ''
                            AND protocol = '' AND legacyRuleSets = ''
                            AND (cachedRuleCount > 0 OR (domains = '' AND ip = ''))
                    """.trimIndent(), arrayOf(key, folder, RetiredRouteCatalog.originalUrl(folder)))
                }
            }
        }

        val MIGRATION_20_21 = object : Migration(20, 21) {
            override fun migrate(database: SupportSQLiteDatabase) = database.execSQL(GroupDeleteReferences.CREATE)
        }

        val MIGRATION_21_22 = object : Migration(21, 22) {
            override fun migrate(database: SupportSQLiteDatabase) {
                for (table in listOf("proxy_entities", "undo_proxy_entities")) {
                    val existing = database.query("PRAGMA table_info(`$table`)").use { cursor ->
                        val nameColumn = cursor.getColumnIndexOrThrow("name")
                        buildSet {
                            while (cursor.moveToNext()) add(cursor.getString(nameColumn))
                        }
                    }
                    if ("openVPNBean" !in existing) {
                        database.execSQL("ALTER TABLE `$table` ADD COLUMN `openVPNBean` BLOB")
                    }
                    if ("openConnectBean" !in existing) {
                        database.execSQL("ALTER TABLE `$table` ADD COLUMN `openConnectBean` BLOB")
                    }
                }
            }
        }

        val MIGRATION_22_23 = object : Migration(22, 23) {
            override fun migrate(database: SupportSQLiteDatabase) {
                for (table in listOf("proxy_groups", "undo_proxy_groups")) {
                    database.execSQL("ALTER TABLE `$table` ADD COLUMN `subscriptionFilterMode` INTEGER NOT NULL DEFAULT 0")
                    database.execSQL("ALTER TABLE `$table` ADD COLUMN `subscriptionFilterIncludePattern` TEXT NOT NULL DEFAULT ''")
                    database.execSQL("ALTER TABLE `$table` ADD COLUMN `subscriptionFilterExcludePattern` TEXT NOT NULL DEFAULT ''")
                    database.execSQL("ALTER TABLE `$table` ADD COLUMN `configurationFilterMode` INTEGER NOT NULL DEFAULT 0")
                    database.execSQL("ALTER TABLE `$table` ADD COLUMN `configurationFilterIncludePattern` TEXT NOT NULL DEFAULT ''")
                    database.execSQL("ALTER TABLE `$table` ADD COLUMN `configurationFilterExcludePattern` TEXT NOT NULL DEFAULT ''")
                }
            }
        }

        val instance by lazy {
            SagerNet.application.getDatabasePath(Key.DB_PROFILE).parentFile?.mkdirs()
            val ioExecutor = Dispatchers.IO.asExecutor()
            Room.databaseBuilder(SagerNet.application, SagerDatabase::class.java, Key.DB_PROFILE)
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_11_12, MIGRATION_12_13, MIGRATION_13_14, MIGRATION_14_15, MIGRATION_15_16, MIGRATION_16_17, MIGRATION_17_18, MIGRATION_18_19, MIGRATION_19_20, MIGRATION_20_21, MIGRATION_21_22, MIGRATION_22_23)
                .setJournalMode(JournalMode.TRUNCATE)
                .allowMainThreadQueries()
                .enableMultiInstanceInvalidation()
                // Downgrades fail closed rather than deleting profiles.
                .setQueryExecutor(ioExecutor)
                .setTransactionExecutor(ioExecutor)
                .build()
        }

        val groupDao get() = instance.groupDao()
        val proxyDao get() = instance.proxyDao()
        val rulesDao get() = instance.rulesDao()

    }

    abstract fun groupDao(): ProxyGroup.Dao
    abstract fun proxyDao(): ProxyEntity.Dao
    abstract fun rulesDao(): RuleEntity.Dao

}
