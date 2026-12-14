package io.nekohasekai.sagernet.group

import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LocalNodeDocumentSourceTest {
    @get:Rule val temp = TemporaryFolder()
    private val source = "\uFEFF# café 测试🙂  \r\nproxies:\r\n  - {name: original, type: socks5, server: node.example, port: 1080}\r\n# no final newline"

    @Test fun localFileImportRetainsOriginalUtf8RatherThanParsedOrFormattedNodes() = runBlocking {
        val bytes = source.encodeToByteArray()
        val parsed = LocalNodeDocument.parseFile(LocalNodeDocument.LocalFile("source.yaml", bytes))
        assertEquals(1, parsed.nodes.size)
        assertArrayEquals(bytes, checkNotNull(parsed.source).encodeToByteArray())
        val store = SubscriptionConfigFileStore(temp.newFolder())
        store.save(1, checkNotNull(parsed.source), SubscriptionConfigStore.IMPORT_USER_AGENT, ownedProfileIds = listOf(7))
        assertArrayEquals(bytes, store.read(1)?.rawYamlForExport()?.encodeToByteArray())
        assertArrayEquals(bytes, store.read(1)?.content?.encodeToByteArray())
    }

    @Test fun archiveDoesNotInventASingleOriginalYamlSource() = runBlocking {
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use {
            it.putNextEntry(ZipEntry("source.yaml"))
            it.write(source.encodeToByteArray())
            it.closeEntry()
        }
        val parsed = LocalNodeDocument.parseFile(LocalNodeDocument.LocalFile("source.zip", output.toByteArray()))
        assertEquals(1, parsed.nodes.size)
        assertNull(parsed.source)
    }

    @Test fun invalidUtf8CannotBecomeAReplacementCharacterOriginal() = runBlocking {
        val failure = runCatching {
            LocalNodeDocument.parseFile(LocalNodeDocument.LocalFile("source.yaml", byteArrayOf(0xC3.toByte(), 0x28)))
        }.exceptionOrNull()
        assertNotNull(failure)
    }
}
