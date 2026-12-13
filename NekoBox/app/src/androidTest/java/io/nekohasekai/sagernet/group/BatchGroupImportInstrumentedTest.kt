package io.nekohasekai.sagernet.group

import android.net.Uri
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.nekohasekai.sagernet.GroupType
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.database.SubscriptionBean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
class BatchGroupImportInstrumentedTest {
    @Test fun urlBatchValidatesEverythingAndReturnsIndependentOrderedTemplates() = inDatabase { db, store ->
        val template = ProxyGroup(name = "Shared.yaml", isSelector = true, frontProxy = 42, subscription = SubscriptionBean().apply {
            customUserAgent = "Fixture-UA"
            userAgentPresetMask = 3
            adoptedNodeDns = "old DNS"
            lastUpdated = 100
        })
        val first = "https://one.invalid/sub?name=First.yaml%282%29"
        val second = "http://two.invalid/sub#Second(3).yml.txt"
        val invalid = runCatching { create(db, store, template, links = listOf(first, "file:///no")) }.exceptionOrNull()
        assertEquals(2, (invalid as BatchGroupImport.InvalidInput).index)
        assertEquals(BatchGroupImport.Problem.INVALID_URL, invalid.problem)
        assertTrue(db.groupDao().allGroups().isEmpty())
        val groups = create(db, store, template, links = listOf(first, second))
        assertEquals(listOf(first, second), groups.map { it.subscription?.link })
        assertEquals(listOf("Shared.yaml · First(2)", "Shared.yaml · Second(3)"), groups.map { it.name })
        assertEquals(listOf(1L, 2L), groups.map { it.userOrder })
        assertEquals(groups.map { it.id }, db.groupDao().allGroups().map { it.id })
        assertTrue(groups.all { it.type == GroupType.SUBSCRIPTION && it.isSelector && it.frontProxy == 42L })
        assertTrue(groups.all { it.subscription?.customUserAgent == "Fixture-UA" && it.subscription?.userAgentPresetMask == 3 })
        assertTrue(groups.all { it.subscription?.adoptedNodeDns == "" && it.subscription?.lastUpdated == 0 })
        assertNotSame(groups[0].subscription, groups[1].subscription)
        assertEquals("old DNS", template.subscription?.adoptedNodeDns)
        assertTrue(db.proxyDao().getAll().isEmpty())
    }

    @Test fun localFilesKeepTheirOwnNodesOrderedSourceAndYamlReferences() = inDatabase { db, store ->
        val groups = create(db, store, ProxyGroup(type = GroupType.SUBSCRIPTION, landingProxy = 72),
            files = listOf(local("Provider.v2.YAML(2)", yaml), local("Separate(3).yaml.txt", link)))
        assertEquals(listOf("Provider.v2(2)", "Separate(3)"), groups.map { it.name })
        assertTrue(groups.all { it.landingProxy == 72L && it.type == GroupType.BASIC && it.subscription == null })
        assertEquals(2L, db.proxyDao().countByGroup(groups[0].id))
        assertEquals(1L, db.proxyDao().countByGroup(groups[1].id))
        assertTrue(groups[0].importedDnsYaml.orEmpty().contains("proxy-server-nameserver"))
        assertTrue(groups[0].importedHostsYaml.orEmpty().contains("one.invalid"))
        for ((i, source) in listOf(yaml, link).withIndex()) {
            val snapshot = requireNotNull(store.read(groups[i].id))
            assertEquals(source, snapshot.content)
            assertEquals(SubscriptionConfigStore.IMPORT_USER_AGENT, snapshot.userAgent)
            assertEquals(db.proxyDao().getIdsByGroup(groups[i].id), snapshot.ownedProfileIds)
        }
    }

    @Test fun zipEntriesStayInOneGroupWithoutInventingOneEditableSource() = inDatabase { db, store ->
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            for ((name, content) in listOf("one.yaml" to yaml, "two.txt" to link)) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(content.encodeToByteArray())
                zip.closeEntry()
            }
        }
        val groups = create(db, store, ProxyGroup(), files = listOf(LocalNodeDocument.LocalFile("archive.yaml.zip", output.toByteArray())))
        val group = groups.single()
        assertEquals("archive", group.name)
        assertEquals(3L, db.proxyDao().countByGroup(group.id))
        assertNotNull(group.importedDnsYaml)
        assertNull(store.read(group.id))
    }

    @Test fun badSecondDocumentDoesNotWriteTheFirst() = inDatabase { db, store ->
        var attemptedWrites = 0
        val failure = runCatching {
            create(db, store, ProxyGroup(), files = listOf(local("good.yaml", yaml), local("bad.txt", "not a node")),
                afterSave = { _, _ -> attemptedWrites++ })
        }.exceptionOrNull() as BatchGroupImport.InvalidInput
        assertEquals(2, failure.index)
        assertEquals(BatchGroupImport.Problem.NO_NODES, failure.problem)
        assertEquals(0, attemptedWrites)
        assertTrue(db.groupDao().allGroups().isEmpty())
        assertTrue(db.proxyDao().getAll().isEmpty())
    }

    @Test fun storageFailureAfterSecondWriteRollsBackNodesGroupsAndSnapshots() = inDatabase { db, store ->
        val existingId = db.groupDao().createGroup(ProxyGroup(name = "Existing"))
        store.save(existingId, "unchanged", "fixture")
        val attempted = mutableListOf<Long>()
        val failure = runCatching {
            create(db, store, ProxyGroup(), files = listOf(local("a.yaml", yaml), local("b.txt", link)),
                afterSave = { id, _ ->
                    attempted.add(id)
                    if (attempted.size == 2) throw IOException("injected after snapshot save")
                })
        }.exceptionOrNull()
        assertTrue(failure is IOException)
        assertEquals(2, attempted.size)
        assertEquals(listOf(existingId), db.groupDao().allGroups().map { it.id })
        assertTrue(db.proxyDao().getAll().isEmpty())
        assertTrue(attempted.none(store::hasSourceFiles))
        assertEquals("unchanged", store.read(existingId)?.content)
    }

    @Test fun cancellationBeforeCommitRollsBackAndRemovesSavedSnapshot() = inDatabase { db, store ->
        val job = Job()
        val attempted = mutableListOf<Long>()
        val failure = runCatching {
            withContext(job) {
                create(db, store, ProxyGroup(), files = listOf(local("a.yaml", yaml), local("b.txt", link)),
                    afterSave = { id, _ -> attempted.add(id); job.cancel() })
            }
        }.exceptionOrNull()
        assertTrue(failure is CancellationException)
        assertEquals(1, attempted.size)
        assertTrue(attempted.none(store::hasSourceFiles))
        assertTrue(db.groupDao().allGroups().isEmpty())
        assertTrue(db.proxyDao().getAll().isEmpty())
    }

    private fun inDatabase(block: suspend (SagerDatabase, SubscriptionConfigFileStore) -> Unit) = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = kotlin.io.path.createTempDirectory(context.cacheDir.toPath(), "batch-import-").toFile()
        val db = Room.inMemoryDatabaseBuilder(context, SagerDatabase::class.java).build()
        try {
            block(db, SubscriptionConfigFileStore(File(directory, "sources")))
        } finally {
            db.close()
            directory.deleteRecursively()
        }
    }

    private suspend fun create(
        db: SagerDatabase, store: SubscriptionConfigFileStore, template: ProxyGroup,
        links: List<String> = emptyList(), files: List<LocalNodeDocument.LocalFile> = emptyList(),
        afterSave: (Long, List<Long>) -> Unit = { _, _ -> },
    ) = BatchGroupImport.create(template, links, files.indices.map { Uri.parse("content://fixture/$it") }, db,
        readFile = { uri, _ -> files[requireNotNull(uri.lastPathSegment).toInt()] },
        formatNodes = {},
        saveSource = { id, text, ids ->
            store.save(id, text, SubscriptionConfigStore.IMPORT_USER_AGENT, ownedProfileIds = ids)
            afterSave(id, ids)
        },
        removeSource = store::delete,
    )

    private fun local(name: String, value: String) = LocalNodeDocument.LocalFile(name, value.encodeToByteArray())

    private val link = "socks5://separate.invalid:1080#Separate"
    private val yaml = """
        proxies:
          - {name: One, type: socks5, server: one.invalid, port: 1080}
          - {name: Two, type: socks5, server: two.invalid, port: 1080}
        proxy-groups:
          - {name: Choice, type: select, proxies: [One, Two]}
        rules: ["MATCH,Choice"]
        dns: {proxy-server-nameserver: ["https://resolver.invalid/dns-query"]}
        hosts: {one.invalid: "192.0.2.1"}
    """.trimIndent()
}
