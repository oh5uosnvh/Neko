package io.nekohasekai.sagernet.group

import androidx.test.ext.junit.runners.AndroidJUnit4
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.database.SagerDatabase
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NodeFileSelectionInstrumentedTest {
    private fun file(name: String, text: String) = LocalNodeDocument.LocalFile(name, text.encodeToByteArray())
    private val yaml = "proxies: [{name: Y, type: socks5, server: first.example, port: 1080}]\n" +
        "hosts: {first.example: 192.0.2.1}"

    private fun inGroup(test: suspend (Long) -> Unit) = runBlocking(Dispatchers.IO) {
        val id = SagerDatabase.groupDao.createGroup(ProxyGroup())
        try {
            test(id)
        } finally {
            SagerDatabase.proxyDao.deleteByGroup(id)
            SagerDatabase.groupDao.deleteById(id)
            SubscriptionConfigStore.delete(id)
        }
    }

    @Test fun mixedBatchSkipsBadFilesAndRecoversAllEditableRowsInOrder() = inGroup { id ->
        val archive = ByteArrayOutputStream().also { bytes ->
            ZipOutputStream(bytes).use {
                it.putNextEntry(ZipEntry("inner.txt"))
                it.write("socks5://zip.example:1080#Z".encodeToByteArray())
            }
        }
        val files = listOf(file("a.yml", yaml), file("unknown", "???"),
            LocalNodeDocument.LocalFile("bad", byteArrayOf(0xff.toByte())),
            file("sub.txt", "clash://install-config?url=https%3A%2F%2Fsub.example"),
            file("conflict.yml", yaml.replace("192.0.2.1", "192.0.2.2")),
            LocalNodeDocument.LocalFile("archive.zip", archive.toByteArray()),
            file("links.txt", "socks5://last.example:1080#L"))
        assertEquals(NodeFileSelection.Result(id, 3, 3, 4),
            NodeFileSelection.process(files, { id }, LocalNodeDocument::append))
        val addresses = listOf("first.example", "zip.example", "last.example")
        assertEquals(addresses, SagerDatabase.proxyDao.getByGroup(id).map { it.requireBean().serverAddress })
        assertNull(SubscriptionConfigStore.read(id))
        val editor = checkNotNull(RawUpdater.loadEditableGroupConfig(id))
        assertTrue(editor.canSave && editor.recovered)
        assertEquals(addresses, RawUpdater.validateEditableConfig(editor.draft.text).map { it.serverAddress })
        assertTrue(checkNotNull(editor.group.importedHostsYaml).contains("192.0.2.1"))
    }

    @Test fun singleFileOwnsItsOriginalSourceAndLaterFilesDoNotReplaceIt() = inGroup { id ->
        val first = file("source.yml", yaml)
        val next = file("later.txt", "socks5://later.example:1080#Other")
        assertEquals(1, LocalNodeDocument.append(first, id, true))
        val owned = SagerDatabase.proxyDao.getIdsByGroup(id)
        assertEquals(NodeFileSelection.Result(id, 2, 2, 0),
            NodeFileSelection.process(listOf(next, next), { id }, LocalNodeDocument::append))
        val stored = checkNotNull(SubscriptionConfigStore.read(id))
        assertEquals(yaml, stored.content)
        assertEquals(owned, stored.ownedProfileIds)
        assertEquals(3L, SagerDatabase.proxyDao.countByGroup(id))
    }
}
