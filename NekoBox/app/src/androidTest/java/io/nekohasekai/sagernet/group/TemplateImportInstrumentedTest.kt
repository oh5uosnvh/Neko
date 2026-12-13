package io.nekohasekai.sagernet.group

import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.nekohasekai.sagernet.GroupType
import io.nekohasekai.sagernet.database.ProfileBulkImport
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.database.SubscriptionBean
import io.nekohasekai.sagernet.fmt.socks.SOCKSBean
import io.nekohasekai.sagernet.template.BuiltInTemplates
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class TemplateImportInstrumentedTest {
    private val groups get() = SagerDatabase.groupDao
    private val profiles get() = SagerDatabase.proxyDao

    @Test fun invalidTemplateSaveLeavesPreviousFileUntouched() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(target.cacheDir, "templates-${UUID.randomUUID()}")
        val context = object : ContextWrapper(target) {
            override fun getNoBackupFilesDir() = directory
        }
        val kind = BuiltInTemplates.Kind.ORDER
        val valid = "regions: [JP, HK]\n"
        try {
            BuiltInTemplates.save(context, kind, valid)
            assertEquals(valid, BuiltInTemplates.read(context, kind))
            val failure = runCatching { BuiltInTemplates.save(context, kind, "regions: invalid") }.exceptionOrNull()
            assertTrue(failure is BuiltInTemplates.TemplateException)
            assertEquals(valid, BuiltInTemplates.read(context, kind))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun firstLocalFileNamesTheNewGroupButLaterImportsKeepItsName() = runBlocking(Dispatchers.IO) {
        val groupId = groups.createGroup(ProxyGroup())
        val source = "proxies: [{name: Fixture, type: socks5, server: proxy.example, port: 1080}]"
        try {
            GroupDnsManagement.importProfiles(groupId, emptyList(), GroupYamlSidebands.Empty, source, "Empty.yaml")
            assertEquals("My group", groups.getById(groupId)?.displayName())
            val first = requireNotNull(RawUpdater.parseRaw(source, "Flower_SS.yaml(2)"))
            GroupDnsManagement.importProfiles(groupId, first, GroupYamlSidebands.Empty, source, "Flower_SS.yaml(2)")
            assertEquals("Flower_SS(2)", groups.getById(groupId)?.name)
            val next = requireNotNull(RawUpdater.parseRaw(source, "Later.yml"))
            GroupDnsManagement.importProfiles(groupId, next, GroupYamlSidebands.Empty, source, "Later.yml")
            assertEquals("Flower_SS(2)", groups.getById(groupId)?.name)
        } finally {
            profiles.deleteByGroup(groupId)
            groups.deleteById(groupId)
            SubscriptionConfigStore.delete(groupId)
        }
    }

    @Test fun firstFileDoesNotOverwriteExplicitOrPersistedBasicNames() = runBlocking(Dispatchers.IO) {
        val source = "socks5://proxy.example:1080#Fixture"
        for (name in listOf("My group", "Manual.yml(2)")) {
            val id = groups.createGroup(ProxyGroup(name = name))
            try {
                val nodes = requireNotNull(RawUpdater.parseRaw(source))
                GroupDnsManagement.importProfiles(id, nodes, GroupYamlSidebands.Empty, source, "Other.yaml(2)")
                assertEquals(name, groups.getById(id)?.name)
            } finally {
                profiles.deleteByGroup(id)
                groups.deleteById(id)
                SubscriptionConfigStore.delete(id)
            }
        }
    }

    @Test fun bulkImportAddsFlagsInSourceOrderAndKeepsYamlReferences() = runBlocking(Dispatchers.IO) {
        val groupId = groups.createGroup(ProxyGroup(name = "Template import fixture"))
        val source = """
            proxies:
              - {name: JP02, type: socks5, server: jp.example, port: 1080}
              - {name: HK01, type: socks5, server: hk.example, port: 1080}
            proxy-groups:
              - {name: Proxy, type: select, proxies: [JP02, HK01]}
            rules: ["MATCH,Proxy"]
        """.trimIndent()
        try {
            val beans = requireNotNull(RawUpdater.parseRaw(source, "fixture.yaml"))
            assertEquals(listOf("JP02", "HK01"), beans.map { it.name })
            val ids = ProfileBulkImport.insert(groupId, beans)
            assertEquals(ids, profiles.getIdsByGroup(groupId))
            assertEquals(listOf("🇯🇵 JP02", "🇭🇰 HK01"), profiles.getByGroup(groupId).map { it.displayName() })
            GroupDnsManagement.rememberImportedConfig(groupId, source, ownedProfileIds = ids)
            val group = requireNotNull(groups.getById(groupId))
            assertEquals(2, RawUpdater.applyEditedSubscriptionConfig(group, source))
            assertEquals(source, SubscriptionConfigStore.read(groupId)?.content)
            assertEquals(ids, profiles.getIdsByGroup(groupId))
        } finally {
            profiles.deleteByGroup(groupId)
            groups.deleteById(groupId)
            SubscriptionConfigStore.delete(groupId)
        }
    }

    @Test fun subscriptionMigratesFlagOnlyRenameAndAppendsNewRowsInSourceOrder() = runBlocking(Dispatchers.IO) {
        val groupId = groups.createGroup(ProxyGroup(name = "Template refresh fixture", type = GroupType.SUBSCRIPTION,
            subscription = SubscriptionBean()))
        fun legacy(name: String, host: String, order: Long): Long = profiles.addProxy(
            ProxyEntity(groupId = groupId, userOrder = order).putBean(SOCKSBean().apply {
                this.name = name
                serverAddress = host
                serverPort = 1080
                initializeDefaultValues()
            }),
        )
        try {
            val jp = legacy("JP02", "jp.example", 11)
            val hk = legacy("HK01", "hk.example", 3)
            val group = requireNotNull(groups.getById(groupId))
            val source = "socks5://jp.example:1080#JP02\nsocks5://sg.example:1080#SG01\n" +
                "socks5://hk.example:1080#HK01\nsocks5://tw.example:1080#TW01"
            assertEquals(4, RawUpdater.applyEditedSubscriptionConfig(group, source))
            val rows = profiles.getByGroup(groupId)
            assertEquals(listOf("🇭🇰 HK01", "🇯🇵 JP02", "🇸🇬 SG01", "🇹🇼 TW01"), rows.map { it.displayName() })
            assertEquals(listOf(hk, jp), rows.take(2).map { it.id })
            assertEquals(listOf(3L, 11L, 12L, 13L), rows.map { it.userOrder })
            assertEquals(source, SubscriptionConfigStore.read(groupId)?.content)
        } finally {
            profiles.deleteByGroup(groupId)
            groups.deleteById(groupId)
            SubscriptionConfigStore.delete(groupId)
        }
    }
}
