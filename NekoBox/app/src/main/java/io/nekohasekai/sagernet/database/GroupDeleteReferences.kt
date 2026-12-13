package io.nekohasekai.sagernet.database

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.sqlite.db.SupportSQLiteDatabase
import io.nekohasekai.sagernet.fmt.KryoConverters

/** Journal only fields changed on surviving rows. Undo preserves intervening edits. */
@Entity(tableName = "undo_group_refs", primaryKeys = ["batchId", "field", "rowId"],
    foreignKeys = [ForeignKey(entity = DeleteUndoRecord::class, parentColumns = ["id"],
        childColumns = ["batchId"], onDelete = ForeignKey.CASCADE)])
internal data class UndoGroupReference(val batchId: Long, val field: String, val rowId: Long,
    val oldId: Long?, val oldChain: ByteArray?, val newChain: ByteArray?)

internal class GroupDeleteReferences(private val db: SupportSQLiteDatabase) {
    companion object {
        const val CREATE = "CREATE TABLE IF NOT EXISTS undo_group_refs (batchId INTEGER NOT NULL, " +
            "field TEXT NOT NULL, rowId INTEGER NOT NULL, oldId INTEGER, oldChain BLOB, newChain BLOB, " +
            "PRIMARY KEY(batchId,field,rowId), FOREIGN KEY(batchId) REFERENCES delete_undo_batches(id) ON DELETE CASCADE)"
        private val targets = mapOf("outbound" to ("rules" to 0L),
            "frontProxy" to ("proxy_groups" to -1L), "landingProxy" to ("proxy_groups" to -1L))
    }

    fun detach(batch: Long) {
        val deleted = "SELECT id FROM undo_proxy_entities WHERE batchId = ?"
        for ((field, target) in targets) {
            val (table, fallback) = target
            db.execSQL("INSERT INTO undo_group_refs(batchId,field,rowId,oldId) " +
                "SELECT ?, ?, id, $field FROM $table WHERE $field IN ($deleted)", arrayOf(batch, field, batch))
            db.execSQL("UPDATE $table SET $field = ? WHERE $field IN ($deleted)", arrayOf(fallback, batch))
        }
        val ids = db.query(deleted, arrayOf(batch)).use { c -> buildSet { while (c.moveToNext()) add(c.getLong(0)) } }
        if (ids.isEmpty()) return
        db.query("SELECT id, chainBean FROM proxy_entities WHERE length(chainBean) > 0").use { c ->
            while (c.moveToNext()) {
                val id = c.getLong(0)
                val old = c.getBlob(1)
                val chain = KryoConverters.chainDeserialize(old) ?: continue
                if (chain.proxies?.removeAll(ids) != true) continue
                val new = KryoConverters.serialize(chain)
                db.execSQL("INSERT INTO undo_group_refs(batchId,field,rowId,oldChain,newChain) VALUES (?, 'chainBean', ?, ?, ?)",
                    arrayOf(batch, id, old, new))
                db.execSQL("UPDATE proxy_entities SET chainBean = ? WHERE id = ?", arrayOf(new, id))
            }
        }
    }

    fun restore(batch: Long) {
        db.query("SELECT field,rowId,oldId,oldChain,newChain FROM undo_group_refs WHERE batchId = ? AND field != 'replacement'", arrayOf(batch)).use { c ->
            while (c.moveToNext()) {
                val field = c.getString(0)
                val id = c.getLong(1)
                if (field == "chainBean") {
                    db.execSQL("UPDATE proxy_entities SET chainBean = ? WHERE id = ? AND chainBean = ?",
                        arrayOf(c.getBlob(3), id, c.getBlob(4)))
                } else {
                    val (table, fallback) = targets.getValue(field)
                    db.execSQL("UPDATE $table SET $field = ? WHERE id = ? AND $field = ?", arrayOf(c.getLong(2), id, fallback))
                }
            }
        }
    }
}
