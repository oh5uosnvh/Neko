package io.nekohasekai.sagernet.backup

import java.io.ByteArrayOutputStream
import java.io.FilterInputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** The pre26 wire format: version-1 JSON, optionally a ZIP containing one JSON file. */
object BackupArchive {
    const val MAX_BYTES = 32 * 1024 * 1024

    fun readLimited(input: InputStream, limit: Int = MAX_BYTES): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var total = 0
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            total += count
            require(total <= limit) { "Backup exceeds size limit" }
            out.write(buffer, 0, count)
        }
        return out.toByteArray()
    }

    fun decode(bytes: ByteArray): String {
        require(bytes.isNotEmpty() && bytes.size <= MAX_BYTES) { "Empty or oversized backup" }
        return decode(bytes.inputStream())
    }

    fun decode(input: InputStream): String {
        val bounded = limited(input).buffered()
        bounded.mark(4)
        val first = bounded.read()
        val second = bounded.read()
        bounded.reset()
        require(first >= 0) { "Empty or oversized backup" }
        return if (first == 0x50 && second == 0x4b) {
            ZipInputStream(bounded).use { zip ->
                val entry = requireNotNull(zip.nextEntry) { "Empty ZIP" }
                require(!entry.isDirectory && entry.name.endsWith(".json", true)) { "ZIP must contain one JSON file" }
                val body = readJson(limited(zip))
                zip.closeEntry() // verifies CRC, including on truncated archives
                require(zip.nextEntry == null) { "ZIP must contain exactly one JSON file" }
                // The central directory and trailing data also count toward the archive limit.
                val buffer = ByteArray(8192)
                while (bounded.read(buffer) >= 0) Unit
                body
            }
        } else readJson(bounded)
    }

    private fun readJson(input: InputStream): String =
        InputStreamReader(input, Charsets.UTF_8.newDecoder()).readText().removePrefix("\uFEFF")

    private fun limited(input: InputStream): InputStream = object : FilterInputStream(input) {
        private var remaining = MAX_BYTES

        // The caller owns the SAF/HTTP stream, even when ZipInputStream is closed here.
        override fun close() = Unit

        private fun account(count: Int) {
            if (count > 0) remaining -= count
            require(remaining >= 0) { "Backup exceeds size limit" }
        }

        override fun read(): Int = super.read().also { if (it >= 0) account(1) }
        override fun read(bytes: ByteArray, offset: Int, count: Int): Int =
            super.read(bytes, offset, minOf(count, remaining + 1)).also(::account)
    }

    fun zip(json: String): ByteArray {
        val bytes = json.toByteArray(Charsets.UTF_8)
        require(bytes.size <= MAX_BYTES) { "Backup exceeds size limit" }
        return ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zip ->
                zip.putNextEntry(ZipEntry("nekobox_backup.json"))
                zip.write(bytes)
                zip.closeEntry()
            }
        }.toByteArray()
    }
}
