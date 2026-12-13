package io.nekohasekai.sagernet.ui

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.util.UUID

internal object GroupExportOrderSnapshot {
    fun write(cacheDir: File, ids: List<Long>): String {
        val token = UUID.randomUUID().toString()
        val file = path(cacheDir, token)
        DataOutputStream(file.outputStream().buffered()).use { out ->
            out.writeInt(ids.size)
            ids.forEach(out::writeLong)
        }
        return token
    }

    fun read(cacheDir: File, token: String): LongArray {
        require(token.matches(Regex("[0-9a-f-]{36}")))
        val file = path(cacheDir, token)
        DataInputStream(file.inputStream().buffered()).use { input ->
            val count = input.readInt()
            require(count >= 0 && file.length() == 4L + count.toLong() * 8L)
            return LongArray(count) { input.readLong() }
        }
    }

    fun delete(cacheDir: File, token: String) {
        if (token.matches(Regex("[0-9a-f-]{36}"))) path(cacheDir, token).delete()
    }

    private fun path(cacheDir: File, token: String) = File(cacheDir, "group-export-order-$token")
}
