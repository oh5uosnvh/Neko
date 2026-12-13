package io.nekohasekai.sagernet.backup

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class BackupArchiveTest {
    private val fixture = "{\"version\":1,\"profiles\":[],\"groups\":[],\"rules\":[],\"settings\":[]}"

    @Test fun pre26JsonAndSingleJsonZipHaveIdenticalContent() {
        assertEquals(fixture, BackupArchive.decode(fixture.toByteArray()))
        assertEquals(fixture, BackupArchive.decode(BackupArchive.zip(fixture)))
        assertEquals(fixture, BackupArchive.decode(("\uFEFF" + fixture).toByteArray()))
    }

    @Test fun zipMustContainExactlyOneJsonAndIsNeverExtractedOntoDisk() {
        fun zip(vararg names: String) = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zip -> names.forEach {
                zip.putNextEntry(ZipEntry(it)); zip.write(fixture.toByteArray()); zip.closeEntry()
            } }
        }.toByteArray()
        assertThrows(IllegalArgumentException::class.java) { BackupArchive.decode(zip("readme.txt")) }
        assertThrows(IllegalArgumentException::class.java) { BackupArchive.decode(zip("a.json", "b.json")) }
        // Names cannot cause zip-slip: no filesystem extraction is performed.
        assertEquals(fixture, BackupArchive.decode(zip("../../backup.json")))
    }

    @Test fun emptyMalformedUtf8AndTruncatedZipAreRejected() {
        assertThrows(IllegalArgumentException::class.java) { BackupArchive.decode(byteArrayOf()) }
        assertThrows(java.nio.charset.CharacterCodingException::class.java) { BackupArchive.decode(byteArrayOf(0xc3.toByte(), 0x28)) }
        val zip = BackupArchive.zip(fixture)
        assertThrows(java.io.IOException::class.java) { BackupArchive.decode(zip.copyOf(45)) }
    }

    @Test fun boundedReadStopsOversizedDownloadsAndInflation() {
        assertArrayEquals(byteArrayOf(1, 2), BackupArchive.readLimited(byteArrayOf(1, 2).inputStream(), 2))
        assertThrows(IllegalArgumentException::class.java) { BackupArchive.readLimited(byteArrayOf(1, 2, 3).inputStream(), 2) }
        val zip = ByteArrayOutputStream().also { out -> ZipOutputStream(out).use {
            it.putNextEntry(ZipEntry("backup.json"))
            val block = ByteArray(1024)
            repeat(BackupArchive.MAX_BYTES / block.size + 1) { _ -> it.write(block) }
            it.closeEntry()
        } }.toByteArray()
        assertThrows(IllegalArgumentException::class.java) { BackupArchive.decode(zip) }
    }

    @Test fun streamLeavesCallerInControlAndLimitsTheEntireZip() {
        val zip = BackupArchive.zip(fixture)
        var closed = false
        val stream = object : java.io.ByteArrayInputStream(zip) {
            override fun close() { closed = true }
        }
        assertEquals(fixture, BackupArchive.decode(stream))
        assertFalse(closed)
        val trailingData = object : java.io.InputStream() {
            private var remaining = BackupArchive.MAX_BYTES
            override fun read(): Int = if (remaining-- > 0) 0 else -1
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (remaining <= 0) return -1
                return minOf(remaining, len).also { remaining -= it }
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            BackupArchive.decode(java.io.SequenceInputStream(zip.inputStream(), trailingData))
        }
    }

    @Test fun failedRestoreCanRestoreRawSubscriptionCacheExactly() {
        val temp = Files.createTempDirectory("backup-snapshot").toFile()
        try {
            val original = java.io.File(temp, "subscription_configs").apply { mkdir() }
            java.io.File(original, "group_42.conf").writeText("private dns token fixture")
            val stage = SnapshotQuarantine(original)
            stage.stage()
            assertFalse(original.exists())
            stage.rollback()
            assertEquals("private dns token fixture", java.io.File(original, "group_42.conf").readText())
            assertEquals(1, temp.listFiles()!!.size)
        } finally { temp.deleteRecursively() }
    }

    @Test fun committedRestoreDiscardsOldCacheWithoutReusingGroupIds() {
        val temp = Files.createTempDirectory("backup-snapshot").toFile()
        try {
            val original = java.io.File(temp, "subscription_configs").apply { mkdir() }
            java.io.File(original, "group_42.conf").writeText("old secret")
            val stage = SnapshotQuarantine(original)
            stage.stage(); stage.discard()
            assertTrue(temp.listFiles()!!.isEmpty())
        } finally { temp.deleteRecursively() }
    }
}
