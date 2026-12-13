package io.nekohasekai.sagernet.backup

import com.esotericsoftware.kryo.io.ByteBufferOutput
import io.nekohasekai.sagernet.GroupType
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.database.SubscriptionBean
import org.junit.Assert.*
import org.junit.Test

class LegacyBackupGroupTest {
    // Writers mirror ProxyGroup v2 and SubscriptionBean v5 in Neko-UI 1.4.2-mg-pre26.
    private fun pre26(subscription: Boolean, privateDns: String = "", hosts: String = "", imported: String = "",
        direct: String = "", node: String = "", rewrite: Boolean = false): ByteArray {
        val out = ByteBufferOutput(2048, -1)
        out.writeInt(2); out.writeLong(42); out.writeLong(1); out.writeBoolean(false)
        out.writeString("pre26"); out.writeInt(if (subscription) GroupType.SUBSCRIPTION else GroupType.BASIC)
        if (subscription) {
            out.writeInt(5); out.writeInt(0); out.writeString("https://fixture.example/sub?token=private")
            out.writeBoolean(false); out.writeBoolean(false); out.writeBoolean(false); out.writeString("agent")
            out.writeBoolean(true); out.writeInt(1440); out.writeInt(12); out.writeString("")
            out.writeInt(0); out.writeString("")
            out.writeString(node)
            out.writeString(direct); out.writeString(privateDns); out.writeString(hosts); out.writeString(imported)
            out.writeString("subscription"); out.writeBoolean(rewrite)
        }
        out.writeInt(0); out.writeBoolean(true); out.writeLong(-1); out.writeLong(-1)
        if (!subscription) out.writeBoolean(false)
        return out.toBytes()
    }

    @Test fun pre26BasicGroupV2IsNotMisreadAsCurrentGroupV2() {
        val parsed = LegacyBackupCodec.group(pre26(false))
        assertEquals(LegacyBackupCodec.Format.PRE26, parsed.format)
        assertEquals(42L, parsed.value.id)
        assertNull(parsed.value.hostsOverride)
        assertTrue(parsed.value.applyHosts)
        assertTrue(parsed.value.isSelector)
    }

    @Test fun compactMgV1GroupsRecoverExactNameAndSubscriptionLink() {
        val name = "  合成 🧪 Group  "
        val link = " https://sub.example.test/a?token=synthetic%2Babc&v=1#fragment "
        fun fixture(type: Int, tail: ByteArray) = ByteBufferOutput(256, -1).apply {
            writeInt(1); writeLong(42); writeLong(1); writeBoolean(false)
            writeString(name); writeInt(type)
            if (type == GroupType.SUBSCRIPTION) {
                writeInt(3); writeInt(0); writeString(link)
                repeat(3) { writeBoolean(false) }; writeString("")
                writeBoolean(false); writeInt(1440); writeInt(0); writeString(null)
                writeInt(0); writeString(""); writeString(null)
            }
            writeBytes(tail)
        }.toBytes()
        val compact = fixture(GroupType.SUBSCRIPTION, byteArrayOf(0, 0, 0, 0, 0x81.toByte()))
        assertThrows(Exception::class.java) { LegacyBackupCodec.group(compact) }
        val decoded = LegacyBackupCodec.group(compact, recover = true)
        assertEquals(LegacyBackupCodec.Format.PRE26, decoded.format)
        assertEquals(name, decoded.value.name)
        assertEquals(link, decoded.value.subscription!!.link)
        assertEquals(-1L, decoded.value.frontProxy)
        assertEquals(-1L, decoded.value.landingProxy)
        for (marker in 0x80..0x81) {
            val basic = fixture(GroupType.BASIC, byteArrayOf(marker.toByte(), 0, 0, 0, 0x80.toByte()))
            val basicGroup = LegacyBackupCodec.group(basic, recover = true)
            assertEquals(name, basicGroup.value.name)
            assertNull(basicGroup.value.subscription)
            assertEquals(0, basicGroup.value.order)
        }
        for (invalid in listOf(compact + 0.toByte(), compact.dropLast(1).toByteArray(),
            compact.copyOf().apply { this[lastIndex] = 0 })) {
            assertThrows(Exception::class.java) { LegacyBackupCodec.group(invalid, recover = true) }
        }
    }

    @Test fun officialGroupV0WithSubscriptionV1() {
        val bytes = ByteBufferOutput(128, -1).apply {
            writeInt(0); writeLong(42); writeLong(3); writeBoolean(false)
            writeString("upstream"); writeInt(GroupType.SUBSCRIPTION)
            writeInt(1); writeInt(0); writeString("https://example.test/sub")
            writeBoolean(true); writeBoolean(false); writeBoolean(false); writeString("agent")
            writeBoolean(true); writeInt(120); writeInt(12); writeString("upload=100")
            writeInt(0)
        }.toBytes()
        val parsed = LegacyBackupCodec.group(bytes)
        assertEquals(LegacyBackupCodec.Format.UPSTREAM, parsed.format)
        assertEquals(120, parsed.value.subscription!!.autoUpdateDelay)
        assertEquals("upload=100", parsed.value.subscription!!.subscriptionUserinfo)
        assertFalse(parsed.value.subscription!!.autoAdoptNodeDns!!)
    }

    @Test fun stariflyRev24GroupV0WithSubscriptionV3DecodesResolverAndInactiveFilter() {
        fun fixture(mode: Int, regex: String) = ByteBufferOutput(256, -1).apply {
            writeInt(0); writeLong(42); writeLong(3); writeBoolean(false)
            writeString("starifly"); writeInt(GroupType.SUBSCRIPTION)
            writeInt(3); writeInt(0); writeString("https://example.test/sub")
            writeBoolean(true); writeBoolean(false); writeBoolean(false); writeString("agent")
            writeBoolean(true); writeInt(120); writeInt(12); writeString("upload=100")
            writeInt(mode); writeString(regex); writeString("https://resolver.example/dns-query")
            writeInt(0)
        }.toBytes()
        for ((mode, regex) in listOf(0 to "cached disabled pattern", 1 to " ")) {
            val parsed = LegacyBackupCodec.group(fixture(mode, regex))
            assertEquals(LegacyBackupCodec.Format.UPSTREAM, parsed.format)
            assertEquals("https://resolver.example/dns-query", parsed.value.manualNodeDns())
            assertEquals("https://example.test/sub", parsed.value.subscription!!.link)
            assertEquals(0, parsed.value.order)
        }
        for (mode in 1..2) {
            val parsed = LegacyBackupCodec.group(fixture(mode, "(?i)hk|JP")).value
            val roundTrip = LegacyBackupCodec.group(ByteBufferOutput(256, -1).also(parsed::serializeToBuffer).toBytes())
            val sub = requireNotNull(roundTrip.value.subscription)
            assertEquals(mode, sub.legacyFilterMode)
            val result = io.nekohasekai.sagernet.group.LegacySubscriptionFilter.select(
                listOf("Hong Kong HK", "jp", "US"), sub.legacyFilterMode, sub.legacyFilterRegex,
            ) { it }
            assertEquals(if (mode == 1) listOf("Hong Kong HK", "jp") else listOf("US"), result)
        }
        val error = assertThrows(LegacyBackupException::class.java) {
            LegacyBackupCodec.group(fixture(1, "[private-filter-name"))
        }
        assertFalse(error.message!!.contains("private-filter-name"))
    }

    @Test fun pre26MigratesPrivateNodeDnsDirectDnsAndHostsAddressRewrite() {
        val host = "example.test: 192.0.2.1"
        val parsed = LegacyBackupCodec.group(pre26(true, privateDns = "proxy-server-nameserver: [https://dns.example/token]",
            direct = "192.0.2.53,192.0.2.54", hosts = host, rewrite = true))
        assertEquals(LegacyBackupCodec.Format.PRE26, parsed.format)
        assertEquals("https://dns.example/token", parsed.value.dohOverride)
        assertEquals("192.0.2.53\n192.0.2.54", parsed.value.directDnsOverride)
        assertEquals(host, parsed.value.hostsOverride)
        assertTrue(parsed.value.rewriteHosts)
        assertTrue(parsed.value.applyHosts)
        assertEquals("https://fixture.example/sub?token=private", parsed.value.subscription!!.link)
    }

    @Test fun pre26MigratesRepresentableNormalizedSubscriptionSnapshot() {
        val snapshot = "hosts:\n  example.test: [192.0.2.1]\ndns:\n  proxy-server-nameserver: [https://dns.example/token]"
        val parsed = LegacyBackupCodec.group(pre26(true, imported = snapshot))
        assertEquals(snapshot, parsed.dnsSnapshot)
        assertEquals(listOf("https://dns.example/token"), parsed.value.effectiveNodeDnsList())
        assertFalse(parsed.value.rewriteHosts)
    }

    @Test fun pre26MigratesFlatAndScopedPoliciesInOriginalOrder() {
        val flat = LegacyBackupCodec.group(pre26(true,
            privateDns = "example.test: https://private.example/dns-query")).value
        assertEquals(listOf("https://private.example/dns-query"), flat.effectiveDohPolicy().rules["example.test"])

        val snapshot = """
            dns:
              nameserver-policy:
                entry.example: [tls://first.example, https://second.example/dns-query]
              proxy-server-nameserver-policy:
                node.example: [tcp://resolver.example:8053]
              default-nameserver: [192.0.2.53]
        """.trimIndent()
        val migrated = LegacyBackupCodec.group(pre26(true, imported = snapshot)).value
        val payload = ByteBufferOutput(2048, -1).also(migrated::serializeToBuffer).toBytes()
        val policy = LegacyBackupCodec.group(payload).value.effectiveDohPolicy()
        assertEquals(listOf("tls://first.example", "https://second.example/dns-query"), policy.rules["entry.example"])
        assertEquals(listOf("tcp://resolver.example:8053"), policy.serverRules["node.example"])
        assertEquals(listOf("192.0.2.53"), policy.bootstrap)
    }

    @Test fun unrepresentablePoliciesAndCredentialEndpointsDoNotGetSilentlyFlattened() {
        for (bytes in listOf(
            pre26(true, node = "https://dns.example/query?token=private"),
            pre26(true, node = "192.0.2.53", imported = "dns: {proxy-server-nameserver: [192.0.2.54]}"),
            pre26(true, imported = "dns: {default-nameserver: [192.0.2.54]}"),
        )) {
            val error = assertThrows(LegacyBackupException::class.java) { LegacyBackupCodec.group(bytes) }
            assertFalse(error.message!!.contains("token"))
        }
    }

    @Test fun currentGroupRoundTripPreservesHostsTriStateApplyHostsAndPrivateDns() {
        for (hosts in listOf(null, "", "private.example: 192.0.2.42")) {
            val group = ProxyGroup(id = 42, type = GroupType.SUBSCRIPTION, hostsOverride = hosts, applyHosts = false,
                outboundDns = "https://dns.example/query?secret=fixture", subscription = SubscriptionBean().apply {
                    initializeDefaultValues(); nodeDns = "tls://manual.example"; autoAdoptNodeDns = true
                    adoptedNodeDns = "https://adopted.example/query?secret=fixture"
                })
            val bytes = ByteBufferOutput(2048, -1).also(group::serializeToBuffer).toBytes()
            val parsed = LegacyBackupCodec.group(bytes)
            assertEquals(LegacyBackupCodec.Format.CURRENT, parsed.format)
            assertEquals(hosts, parsed.value.hostsOverride)
            assertFalse(parsed.value.applyHosts)
            assertEquals(group.outboundDns, parsed.value.outboundDns)
            assertEquals(group.subscription, parsed.value.subscription)
        }
    }

    @Test fun subscriptionUaMaskSurvivesPrivateBackupAndKeepsLegacyFieldsAligned() {
        for (mask in listOf(-1, 0, 5, 15)) {
            val group = ProxyGroup(id = 17, type = GroupType.SUBSCRIPTION, frontProxy = 42, landingProxy = 43,
                subscription = SubscriptionBean().apply {
                    initializeDefaultValues()
                    link = "https://subscription.example.test/list"
                    customUserAgent = if (mask <= 0) "fixture-UA" else ""
                    userAgentPresetMask = mask
                })
            val bytes = ByteBufferOutput(2048, -1).also(group::serializeToBuffer).toBytes()
            val restored = LegacyBackupCodec.group(bytes).value
            assertEquals(mask, restored.subscription!!.userAgentPresetMask)
            assertEquals(group.subscription!!.customUserAgent, restored.subscription!!.customUserAgent)
            assertEquals(42L, restored.frontProxy)
            assertEquals(43L, restored.landingProxy)
        }
    }

    @Test fun truncationAndTrailingDataAreRejected() {
        val bytes = pre26(true)
        assertThrows(Exception::class.java) { LegacyBackupCodec.group(bytes.copyOf(bytes.size - 4)) }
        assertThrows(Exception::class.java) { LegacyBackupCodec.group(bytes + byteArrayOf(0)) }
    }
}
