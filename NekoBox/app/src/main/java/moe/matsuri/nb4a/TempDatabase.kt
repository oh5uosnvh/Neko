package moe.matsuri.nb4a

import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.database.preference.KeyValuePair
import java.util.concurrent.Callable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor

@Database(entities = [KeyValuePair::class], version = 1)
abstract class TempDatabase : RoomDatabase() {

    companion object {
        private val instance by lazy {
            val ioExecutor = Dispatchers.IO.asExecutor()
            Room.inMemoryDatabaseBuilder(SagerNet.application, TempDatabase::class.java)
                .allowMainThreadQueries()
                .fallbackToDestructiveMigration()
                .setQueryExecutor(ioExecutor)
                .setTransactionExecutor(ioExecutor)
                .build()
        }

        val profileCacheDao get() = instance.profileCacheDao()

        internal fun readServerConfig(): String = instance.runInTransaction(Callable {
            val dao = profileCacheDao
            val size = dao.stringByteCount(Key.SERVER_CONFIG) ?: return@Callable ""
            val chunkSize = 1024 * 1024
            if (size <= chunkSize) return@Callable dao[Key.SERVER_CONFIG]?.string.orEmpty()
            // A single row can exceed Android's CursorWindow. Reassemble bytes before decoding
            // so multibyte characters crossing an SQLite chunk boundary stay intact.
            val bytes = ByteArray(size)
            for (offset in 0 until size step chunkSize) {
                val length = minOf(chunkSize, size - offset)
                val part = checkNotNull(dao.stringChunk(Key.SERVER_CONFIG, offset + 1, length))
                check(part.size == length)
                part.copyInto(bytes, destinationOffset = offset)
            }
            bytes.decodeToString()
        })

    }

    abstract fun profileCacheDao(): KeyValuePair.Dao
}
