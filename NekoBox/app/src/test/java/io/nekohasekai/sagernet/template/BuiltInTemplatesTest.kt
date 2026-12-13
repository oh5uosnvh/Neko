package io.nekohasekai.sagernet.template

import io.nekohasekai.sagernet.template.BuiltInTemplates.Kind
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class BuiltInTemplatesTest {
    private fun asset(kind: Kind): String = generateSequence(File(System.getProperty("user.dir"))) { it.parentFile }
        .flatMap { sequenceOf(it, File(it, "app"), File(it, "NekoBox/app")) }
        .map { File(it, "src/main/assets/built-in-templates/${kind.fileName}") }
        .first(File::isFile).readText()

    @Suppress("UNCHECKED_CAST")
    private fun rules(order: String = asset(Kind.ORDER), regions: String = asset(Kind.REGION)) = TemplateRules(
        TemplateText.parse(Kind.REGION, regions) as Map<String, List<String>>,
        TemplateText.parse(Kind.FLAG, asset(Kind.FLAG)) as Map<String, String>,
        TemplateText.parse(Kind.ORDER, order) as TemplateOrder,
    )

    @Test fun allBundledAssetsPassEditorValidation() {
        Kind.entries.forEach { BuiltInTemplates.validate(it, asset(it)) }
        val config = TemplateText.parse(Kind.CONFIG, asset(Kind.CONFIG)) as Map<*, *>
        assertTrue(config.containsKey("proxies"))
        assertTrue((config["dns"] as Map<*, *>).isNotEmpty())
        assertTrue((config["rules"] as List<*>).isNotEmpty())
        assertTrue((config["rule-providers"] as Map<*, *>).isNotEmpty())
        assertTrue((config["proxy-groups"] as List<*>).isNotEmpty())
        assertNull(TemplateText.parse(Kind.SCRIPT, "any inert editor text—even invalid JS"))
    }

    @Test fun addsOneFlagAndPreservesExistingOrUnrecognizedNames() {
        val naming = rules()::name
        val input = listOf("香港01", "sg27", "ＪＰ-02", "United-States #1", "白俄罗斯-2", "Guinea-Bissau 01",
            "🇫🇷 日本", "东京 🚩", "东京 🇺", "东京 🌐", "unknown-running", "  [edge]  ", "")
        val expected = listOf("🇭🇰 香港01", "🇸🇬 sg27", "🇯🇵 ＪＰ-02", "🇺🇸 United-States #1", "🇧🇾 白俄罗斯-2", "🇬🇼 Guinea-Bissau 01") +
            input.drop(6)
        assertEquals(expected, input.map(naming))
        assertEquals(expected, expected.map(naming))
    }

    @Test fun keysUseRegionPriorityAndNaturalCoreWithStableTies() {
        val entries = listOf("unknown 10", "🇯🇵", "HK edge 10", "HK-Edge-02", "HK Edge 2",
            "SG 2", "HK premium 90", "unknown 2", "HK edge 1", "日本 2", "HK Edge 1-12", "HK Edge 1-2")
        val key = rules("regions: [香港, 新加坡, 日本]\npriority: [premium]")::key
        assertEquals(listOf("HK premium 90", "HK edge 1", "HK Edge 1-2", "HK Edge 1-12", "HK-Edge-02", "HK Edge 2", "HK edge 10",
            "SG 2", "🇯🇵", "日本 2", "unknown 10", "unknown 2"), entries.sortedBy { key(it, "") })
        assertEquals(0, key("HK-Edge-02", "").compareTo(key("🇭🇰 HK Edge 2", "")))
    }

    @Test fun editedRulesCanChangeRegionKeywordAndProtocolPriority() {
        val key = rules("regions: [日本, 香港]\npriority: [edge, premium]\nprotocols: [VLESS, SOCKS5]")::key
        val entries = listOf("HK edge 2" to "vmess", "JP premium" to "VLESS", "HK premium" to "VLESS",
            "JP Edge 5" to "SOCKS5", "JP Edge 9" to "vless")
        assertEquals(listOf(entries[4], entries[3], entries[1], entries[0], entries[2]), entries.sortedBy { key(it.first, it.second) })
    }

    @Test fun customOrderKeepsFamiliesTogetherWithinEachRegion() {
        val key = rules("regions: [香港, 新加坡]\npriority: [iepl, premium]")::key
        val labels = listOf("HK A | normal", "HK B | normal", "HK A | iepl", "SG A | premium", "unknown")
        val keys = labels.mapIndexed { index, name -> index.toLong() to key(name, "") }.toMutableList()
        assertEquals(listOf(2L, 0L, 1L, 3L, 4L), BuiltInTemplates.orderedIds(keys))
    }

    @Test fun customOrderLeavesStatusAndUnmatchedRowsAtTheirSourcePositions() {
        val key = rules("- 香港\n- 日本\n- 美国\n")::key
        val labels = listOf("公告：日本线路维护", "US 1", "剩余流量：10083.65 GB", "JP 1", "edge alpha",
            "香港 1", "套餐到期：长期有效")
        val keys = labels.mapIndexed { index, name -> index.toLong() to key(name, "") }
        assertEquals(listOf(0L, 5L, 2L, 3L, 4L, 1L, 6L), BuiltInTemplates.orderedIds(keys))
    }

    @Test fun flowerTrafficAndExpireStayTogetherAheadOfActualNodes() {
        val rows = listOf("Traffic: 78.43 GB | 1000 GB", "Expire: 2027-01-02", "🇯🇵 日本实验性 IEPL 专线 1", "🇭🇰 香港实验性 IEPL 专线 1")
        val rules = rules()
        val keys = rows.mapIndexed { i, label -> i.toLong() to rules.key(label, "Shadowsocks") }
        assertEquals(listOf(0L, 1L), keys.filter { it.second.isNotice }.map { it.first })
        assertEquals(listOf(0L, 1L, 3L, 2L), BuiltInTemplates.orderedIds(keys))
        assertTrue(rules.key("78.43 GiB ｜ 1 TiB", "SS").isNotice)
        assertFalse(rules.key("HK Traffic relay 100 GB", "SS").isNotice)
    }

    @Test fun quotaUnitsDoNotVoteForAnEditedCountryAlias() {
        val rules = rules("- 英国\n- 日本", "英国: [gb]\n日本: [jp]")
        assertEquals("🇬🇧 GB 01", rules.name("GB 01"))
        assertEquals("🇯🇵 JP edge 100 GB", rules.name("JP edge 100 GB"))
        assertEquals("edge 100 GB", rules.name("edge 100 GB"))
        assertEquals("Traffic: 78.43 GB | 1000 GB", rules.name("Traffic: 78.43 GB | 1000 GB"))
    }

    @Test fun subscriptionHeaderWithLeadingSingaporeTunnelMatchesTheScreenshotOrder() {
        val key = rules("- 香港\n- 新加坡\n- 日本\n")::key
        val labels = listOf("🇸🇬 新加坡隧道", "使用前请先更新下订阅", "服务商续费官网：example.test",
            "售后qq群123456", "🇭🇰 香港", "🇭🇰 香港1", "🇯🇵 日本", "🇯🇵 日本1")
        val keys = labels.mapIndexed { index, name -> (index + 1L) to key(name, "Trojan") }
        assertEquals(listOf(5L, 2L, 3L, 4L, 6L, 1L, 7L, 8L), BuiltInTemplates.orderedIds(keys))
    }

    @Test fun subscriptionNoticesStayInSourceOrderAndLeadingTunnelFollowsTheTemplate() {
        val labels = listOf("🇸🇬 新加坡隧道", "使用前请先更新下订阅", "🇭🇰 香港1", "🇯🇵 日本",
            "服务商续费官网：example.test", "🇭🇰 香港", "续费", "售后qq群123456", "🇸🇬 新加坡",
            "📢 客服", "🇯🇵 剩余流量：50 GB", "官网")
        val notices = listOf(1L, 4L, 6L, 7L, 9L, 10L, 11L)
        val default = rules()
        fun keys(rules: TemplateRules) = labels.mapIndexed { index, name -> index.toLong() to rules.key(name, "Trojan") }
        val defaultKeys = keys(default)
        assertEquals(notices, defaultKeys.filter { it.second.isNotice }.map { it.first })
        assertEquals(listOf(5L, 1L, 2L, 8L, 4L, 0L, 6L, 7L, 3L, 9L, 10L, 11L), BuiltInTemplates.orderedIds(defaultKeys))
        assertEquals(listOf(5L, 2L, 8L, 0L, 3L), BuiltInTemplates.orderedIds(defaultKeys.filterNot { it.second.isNotice }))
        assertEquals(listOf(3L, 1L, 8L, 0L, 4L, 5L, 6L, 7L, 2L, 9L, 10L, 11L),
            BuiltInTemplates.orderedIds(keys(rules("- 日本\n- 新加坡\n- 香港\n"))))
        val noticeLabels = notices.map { labels[it.toInt()] }
        assertEquals(noticeLabels, noticeLabels.map(default::name))
    }

    @Test fun realNodesWithQuotaLikeNamesOrUnmappedRegionsAreNotNotices() {
        val key = rules("regions: [香港, 未知, 新加坡]")::key
        val labels = listOf("edge alpha", "新加坡隧道 10GB", "香港客服专线", "HK-Edge-02", "edge beta",
            "🇭🇰 HK Edge 2", "50 GB", "客服：线路请见公告")
        val keys = labels.mapIndexed { index, name -> index.toLong() to key(name, "Trojan") }
        assertEquals(listOf(6L, 7L), keys.filter { it.second.isNotice }.map { it.first })
        assertEquals(listOf(0L, 3L, 5L, 2L, 4L, 1L, 6L, 7L), BuiltInTemplates.orderedIds(keys))
    }

    @Test fun subscriptionNoticesDoNotOverrideAnEditedRegionMapping() {
        val key = rules(order = "- 香港\n- 新加坡\n", regions = "香港: [hk-special]\n新加坡: [sg-special]")::key
        val labels = listOf("sg-special tunnel", "[在线客服]：example.test", "hk-special 1", "服务商官网：example.test",
            "续费链接", "50 GiB / 100 GiB")
        val keys = labels.mapIndexed { index, name -> index.toLong() to key(name, "") }
        assertEquals(listOf(2L, 1L, 0L, 3L, 4L, 5L), BuiltInTemplates.orderedIds(keys))
    }

    @Test fun bilingualSubscriptionHeadersAndUnmappedNodesKeepTheirSlots() {
        val key = rules()::key
        val headers = listOf(
            listOf("5.25 G | 500.00 G", "Traffic Reset: 28 Days Left", "Expire Date: 2027/02/12"),
            listOf("剩余流量：128.38 GB", "距离下次重置剩余：12天", "套餐到期：2027-07-20"),
        )
        for (header in headers) {
            val names = header + listOf("🇯🇵 日本 2", "祖传", "🇭🇰 香港 1")
            val keys = names.mapIndexed { i, name -> i.toLong() to key(name, "AnyTLS") }
            assertEquals(listOf(0L, 1L, 2L, 5L, 4L, 3L), BuiltInTemplates.orderedIds(keys))
        }
    }

    @Test fun orderTemplateAcceptsPlainRegionList() {
        val key = rules("- 日本\n- 香港\n")::key
        val keys = mutableListOf(0L to key("HK 1", ""), 1L to key("JP 1", ""))
        assertEquals(listOf(1L, 0L), BuiltInTemplates.orderedIds(keys))
    }

    @Test fun bundledRegionListSetsTheDefaultSortOrder() {
        val order = TemplateText.parse(Kind.ORDER, asset(Kind.ORDER)) as TemplateOrder
        assertEquals(listOf("香港", "新加坡", "日本", "台湾", "韩国", "美国"), order.regions.take(6))
        assertEquals("未知", order.regions.last())
        val key = rules()::key
        val labels = listOf("US 1", "剩余流量：100 GB", "JP 1", "SG 1", "HK 1")
        val keys = labels.mapIndexed { index, name -> index.toLong() to key(name, "") }
        assertEquals(listOf(4L, 1L, 3L, 2L, 0L), BuiltInTemplates.orderedIds(keys))
    }

    @Test fun lightweightKeysSortLargeGroups() {
        val key = rules()::key
        val keys = (10_001L downTo 1L).map { it to key("HK edge $it", "SOCKS5") }.toMutableList()
        assertEquals((1L..10_001L).toList(), BuiltInTemplates.orderedIds(keys))
    }

    @Test fun invalidDocumentsReportOnlySafeErrors() {
        val invalid = listOf(Kind.REGION to "region: secret-payload", Kind.REGION to "region: [a]\nregion: [b]",
            Kind.FLAG to "region: secret-payload", Kind.ORDER to "priority: [edge, EDGE]",
            Kind.ORDER to "unknown: [secret-payload]", Kind.CONFIG to "!!java.net.URL [secret-payload]")
        for ((kind, text) in invalid) {
            val error = assertThrows(BuiltInTemplates.TemplateException::class.java) { BuiltInTemplates.validate(kind, text) }
            assertEquals(kind, error.kind)
            assertFalse(error.message.orEmpty().contains("secret-payload"))
            assertNull(error.cause)
        }
        BuiltInTemplates.validate(Kind.ORDER, "# Empty order is valid\n")
        assertThrows(BuiltInTemplates.TemplateException::class.java) {
            BuiltInTemplates.validate(Kind.SCRIPT, "🇭🇰".repeat(32_769))
        }
    }
}
