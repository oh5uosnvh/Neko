package io.nekohasekai.sagernet.database

import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.TypeConverters
import androidx.sqlite.db.SupportSQLiteDatabase

@Entity(tableName = "delete_undo_batches")
data class DeleteUndoRecord(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val kind: String,
    val groupId: Long,
    val count: Int,
    val expiresAt: Long,
)

@Entity(tableName = "deleted_builtin_routes")
data class DeletedBuiltinRoute(@PrimaryKey val builtinKey: String, val batchId: Long)

// Embedded snapshots follow the active schemas. The store copies their raw SQLite values so
// undo preserves all columns and opaque BLOBs without reserializing beans or filling a cursor.
@Entity(tableName = "undo_proxy_groups", primaryKeys = ["batchId", "id"])
data class UndoProxyGroup(val batchId: Long, @Embedded val row: ProxyGroup)

@Entity(tableName = "undo_proxy_entities", primaryKeys = ["batchId", "id"])
data class UndoProxyEntity(val batchId: Long, @Embedded val row: ProxyEntity)

@Entity(tableName = "undo_rules", primaryKeys = ["batchId", "id"])
@TypeConverters(StringCollectionConverter::class)
data class UndoRule(val batchId: Long, @Embedded val row: RuleEntity)

/** Frozen 16 → 17 schema, used by both the migration and its tests. */
internal object DeleteUndoSchema {
    fun create(db: SupportSQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS `delete_undo_batches` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                `kind` TEXT NOT NULL, `groupId` INTEGER NOT NULL, `count` INTEGER NOT NULL, `expiresAt` INTEGER NOT NULL)"""
        )
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS `deleted_builtin_routes` (`builtinKey` TEXT NOT NULL,
                `batchId` INTEGER NOT NULL, PRIMARY KEY(`builtinKey`))"""
        )
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS `undo_proxy_groups` (`batchId` INTEGER NOT NULL, `id` INTEGER NOT NULL,
                `userOrder` INTEGER NOT NULL, `ungrouped` INTEGER NOT NULL, `name` TEXT, `type` INTEGER NOT NULL,
                `subscription` BLOB, `order` INTEGER NOT NULL, `isSelector` INTEGER NOT NULL,
                `frontProxy` INTEGER NOT NULL, `landingProxy` INTEGER NOT NULL, `outboundDns` TEXT,
                `hostsOverride` TEXT, `applyHosts` INTEGER NOT NULL DEFAULT 1, `directDnsOverride` TEXT,
                `dohOverride` TEXT, `dohEnabled` INTEGER NOT NULL DEFAULT 1, `rewriteHosts` INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY(`batchId`, `id`))"""
        )
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS `undo_proxy_entities` (`batchId` INTEGER NOT NULL, `id` INTEGER NOT NULL,
                `groupId` INTEGER NOT NULL, `type` INTEGER NOT NULL, `userOrder` INTEGER NOT NULL,
                `tx` INTEGER NOT NULL, `rx` INTEGER NOT NULL, `status` INTEGER NOT NULL, `ping` INTEGER NOT NULL,
                `uuid` TEXT NOT NULL, `error` TEXT, `socksBean` BLOB, `httpBean` BLOB, `ssBean` BLOB, `ssrBean` BLOB,
                `vmessBean` BLOB, `trojanBean` BLOB, `trojanGoBean` BLOB, `mieruBean` BLOB, `naiveBean` BLOB,
                `hysteriaBean` BLOB, `tuicBean` BLOB, `sshBean` BLOB, `wgBean` BLOB, `shadowTLSBean` BLOB,
                `anyTLSBean` BLOB, `snellBean` BLOB, `juicityBean` BLOB, `masqueBean` BLOB, `chainBean` BLOB,
                `nekoBean` BLOB, `configBean` BLOB, `xhttpBean` BLOB, `openVPNBean` BLOB, `openConnectBean` BLOB, `speedTestMode` TEXT NOT NULL DEFAULT '',
                `speedTestDownloadBitsPerSecond` INTEGER NOT NULL DEFAULT 0,
                `speedTestUploadBitsPerSecond` INTEGER NOT NULL DEFAULT 0, `entryIp` TEXT NOT NULL DEFAULT '',
                `entryProvider` TEXT NOT NULL DEFAULT '', `exitIp` TEXT NOT NULL DEFAULT '',
                `exitProvider` TEXT NOT NULL DEFAULT '', `ipInfoUpdatedAt` INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY(`batchId`, `id`))"""
        )
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS `undo_rules` (`batchId` INTEGER NOT NULL, `id` INTEGER NOT NULL,
                `name` TEXT NOT NULL, `config` TEXT NOT NULL DEFAULT '', `userOrder` INTEGER NOT NULL,
                `enabled` INTEGER NOT NULL, `domains` TEXT NOT NULL, `ip` TEXT NOT NULL, `port` TEXT NOT NULL,
                `sourcePort` TEXT NOT NULL, `network` TEXT NOT NULL, `source` TEXT NOT NULL, `protocol` TEXT NOT NULL,
                `builtinKey` TEXT NOT NULL DEFAULT '', `sourceUrl` TEXT NOT NULL DEFAULT '',
                `subscriptionState` TEXT NOT NULL DEFAULT '', `lastUpdateError` TEXT NOT NULL DEFAULT '',
                `cachedRuleCount` INTEGER NOT NULL DEFAULT 0, `skippedRuleCount` INTEGER NOT NULL DEFAULT 0,
                `outbound` INTEGER NOT NULL, `packages` TEXT NOT NULL, PRIMARY KEY(`batchId`, `id`))"""
        )
    }
}
