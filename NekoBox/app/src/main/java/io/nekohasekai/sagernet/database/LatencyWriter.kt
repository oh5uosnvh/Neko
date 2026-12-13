package io.nekohasekai.sagernet.database

/** The caller runs this off main. Room owns the transaction and its invalidation triggers. */
internal fun SagerDatabase.withLatencyWriter(
    batch: (write: (id: Long, groupId: Long, status: Int, ping: Int, error: String?) -> Boolean) -> Unit,
) {
    compileStatement(
        """UPDATE proxy_entities SET status = ?, ping = ?, error = ?
            WHERE id = ? AND groupId = ?
            AND (status != ? OR ping != ? OR error IS NOT ?)"""
    ).use { statement ->
        runInTransaction {
            batch { id, groupId, status, ping, error ->
                statement.bindLong(1, status.toLong())
                statement.bindLong(2, ping.toLong())
                if (error == null) statement.bindNull(3) else statement.bindString(3, error)
                statement.bindLong(4, id)
                statement.bindLong(5, groupId)
                statement.bindLong(6, status.toLong())
                statement.bindLong(7, ping.toLong())
                if (error == null) statement.bindNull(8) else statement.bindString(8, error)
                statement.executeUpdateDelete() > 0
            }
        }
    }
}
