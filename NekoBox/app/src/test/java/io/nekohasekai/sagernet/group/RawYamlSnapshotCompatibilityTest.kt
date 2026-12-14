package io.nekohasekai.sagernet.group

import java.io.DataOutputStream
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Binary fixtures are written independently of the current serializer. */
class RawYamlSnapshotCompatibilityTest {
    @get:Rule val temp = TemporaryFolder()
    private val source = "\uFEFF# café 测试🙂  \r\n---\r\nproxies: []\r\n# no final newline"

    private fun legacy(directory: File, version: Int, body: String, ua: String, editor: String? = null) {
        DataOutputStream(directory.resolve("group_7.snapshot").outputStream()).use {
            it.writeInt(version)
            it.writeLong(123L)
            it.writeUTF(ua)
            if (version >= 2) { it.writeInt(2); it.writeLong(9); it.writeLong(3) }
            val bytes = body.encodeToByteArray()
            it.writeInt(bytes.size); it.write(bytes)
            if (version >= 3) {
                val yaml = editor?.encodeToByteArray()
                it.writeInt(yaml?.size ?: -1)
                if (yaml != null) it.write(yaml)
            }
        }
    }

    @Test fun v1ThroughV3UneditedYamlRemainsEligibleAndMigratesWithoutChanges() {
        for (version in 1..3) for (ua in listOf("client/http", SubscriptionConfigStore.IMPORT_USER_AGENT)) {
            val dir = temp.newFolder()
            legacy(dir, version, source, ua)
            val store = SubscriptionConfigFileStore(dir)
            val before = checkNotNull(store.read(7))
            assertArrayEquals(source.encodeToByteArray(), before.rawYamlForExport()?.encodeToByteArray())
            assertEquals(123L, before.updatedAtMs)
            assertEquals(if (version >= 2) listOf(9L, 3L) else emptyList<Long>(), before.ownedProfileIds)
            store.save(7, "socks5://edited.example:1080\n", SubscriptionConfigFileStore.LOCAL_EDIT_USER_AGENT)
            assertEquals(source, store.read(7)?.rawYamlForExport())
            store.restore(7, before)
            assertEquals(source, store.read(7)?.rawYamlForExport())
            assertEquals(123L, store.read(7)?.updatedAtMs)
        }
    }

    @Test fun oldEditsLinksJsonAndGeneratedEditorSidecarsNeverBecomeOriginalYaml() {
        for (version in 1..3) {
            val dir = temp.newFolder()
            val store = SubscriptionConfigFileStore(dir)
            for (body in listOf("socks5://node.example:1080", "{\"proxies\":[]}", "proxies: [")) {
                legacy(dir, version, body, "client/http")
                assertNull(store.read(7)?.rawYamlForExport())
            }
            legacy(dir, version, source, SubscriptionConfigFileStore.LOCAL_EDIT_USER_AGENT)
            assertNull(store.read(7)?.rawYamlForExport())
            store.save(7, "proxies: []\n", SubscriptionConfigFileStore.LOCAL_EDIT_USER_AGENT)
            assertNull(store.read(7)?.rawYamlForExport())
        }
        val dir = temp.newFolder()
        legacy(dir, 3, source, "client/http", "# rendered\nproxies: []\n")
        assertNull(SubscriptionConfigFileStore(dir).read(7)?.rawYamlForExport())
    }

    @Test fun refreshedLinksClearOriginalAndRollbackRestoresItExactly() {
        val store = SubscriptionConfigFileStore(temp.newFolder())
        store.save(7, source, "imported", ownedProfileIds = listOf(9, 3))
        val before = checkNotNull(store.read(7))
        store.save(7, "socks5://updated.example:1080", "client/http")
        assertNull(store.read(7)?.rawYamlForExport())
        store.restore(7, before)
        assertEquals(source, store.read(7)?.rawYamlForExport())
        assertEquals(listOf(9L, 3L), store.read(7)?.ownedProfileIds)
        assertEquals(before.updatedAtMs, store.read(7)?.updatedAtMs)
    }
}
