package io.nekohasekai.sagernet.group

import kotlinx.coroutines.CancellationException
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.io.InputStream

class BatchGroupImportReadTest {
    @Test fun acceptsExactLimitAndRejectsOverflow() {
        val bytes = byteArrayOf(1, 2, 3)
        assertArrayEquals(bytes, LocalNodeDocument.readBoundedBytes(bytes.inputStream(), 3) {})
        assertArrayEquals(byteArrayOf(), LocalNodeDocument.readBoundedBytes(byteArrayOf().inputStream(), 0) {})
        assertThrows(IOException::class.java) { LocalNodeDocument.readBoundedBytes(bytes.inputStream(), 2) {} }
    }

    @Test fun cancellationAtReadBoundaryPreventsAnotherRead() {
        var reads = 0
        val input = object : InputStream() {
            override fun read(): Int = error("expected a buffered read")
            override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                reads++
                bytes[offset] = 1
                return 1
            }
        }
        assertThrows(CancellationException::class.java) {
            LocalNodeDocument.readBoundedBytes(input, 8) {
                if (reads == 1) throw CancellationException("fixture")
            }
        }
        assertEquals(1, reads)
    }

    @Test fun brokenProviderCannotReturnEmptyChunksForever() {
        val input = object : InputStream() {
            override fun read(): Int = error("expected a buffered read")
            override fun read(bytes: ByteArray, offset: Int, length: Int) = 0
        }
        assertThrows(IOException::class.java) { LocalNodeDocument.readBoundedBytes(input, 8) {} }
    }
}
