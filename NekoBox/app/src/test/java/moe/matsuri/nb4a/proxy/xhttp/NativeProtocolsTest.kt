package moe.matsuri.nb4a.proxy.xhttp

import com.esotericsoftware.kryo.io.ByteBufferOutput
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.fmt.KryoConverters
import io.nekohasekai.sagernet.fmt.TypeMap
import io.nekohasekai.sagernet.fmt.parseUniversal
import io.nekohasekai.sagernet.fmt.toUniversalLink
import io.nekohasekai.sagernet.fmt.trojan.TrojanBean
import io.nekohasekai.sagernet.fmt.trojan.parseTrojan
import io.nekohasekai.sagernet.fmt.v2ray.VMessBean
import io.nekohasekai.sagernet.fmt.v2ray.parseV2Ray
import io.nekohasekai.sagernet.fmt.v2ray.toUriVMessVLESSTrojan
import moe.matsuri.nb4a.proxy.config.ConfigBean
import moe.matsuri.nb4a.proxy.config.HeysocksImport
import moe.matsuri.nb4a.proxy.config.RawOutboundJson
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream

class NativeProtocolsTest {
    private fun bean() = XhttpBean().apply {
        serverAddress = "2001:db8::1"; serverPort = 9443; name = "native + #测试"
        password = "fixture+key:#auth&?"; sess = "aa".repeat(68); auth = "01020304"
        uuid = "decoy+/#"; paddingLen = "8-64"; landingServer = "landing.example"; landingPort = 8443
        outboundExtraJson = """{"connect_timeout":"9s"}"""
        customOutboundJson = """{"connect_timeout":"10s"}"""
        customConfigJson = """{"log":{"level":"debug"}}"""
        initializeDefaultValues()
    }

    @Test fun nativeKryoStandardAndUniversalLinksKeepAllFields() {
        val bean = bean()
        for (copy in listOf(bean.clone(), HeysocksImport.parseLink(bean.toUri()), parseUniversal(bean.toUniversalLink()))) {
            assertArrayEquals(KryoConverters.serialize(bean), KryoConverters.serialize(copy))
        }
        assertEquals(26, TypeMap["xhttp"])
        assertEquals("xhttp", TypeMap.reversed[26])
        val entity = ProxyEntity(id = 17, groupId = 8).putBean(bean)
        assertEquals("XHTTP", entity.displayType())
        assertTrue(entity.haveStandardLink())
        assertTrue(entity.toStdLink().startsWith("xhttp://[2001:db8::1]:9443?"))
        val restored = KryoConverters.deserializeStrict(ProxyEntity(), KryoConverters.serialize(entity))
        assertEquals(17L, restored.id); assertEquals(8L, restored.groupId)
        assertEquals(bean, restored.requireBean())
        restored.putBean(TrojanBean().apply { initializeDefaultValues() })
        assertNull(restored.xhttpBean)
    }

    @Test fun pre26XhttpVersionOnePayloadStillDecodes() {
        val data = ByteArrayOutputStream()
        ByteBufferOutput(data).use { out ->
            out.writeInt(1); out.writeString("gateway.example"); out.writeInt(443)
            out.writeString("fixture:key2"); out.writeString("aa".repeat(68)); out.writeString("010203")
            out.writeString("decoy"); out.writeString("8-64"); out.writeString("landing.example"); out.writeInt(8443)
            out.writeInt(1); out.writeString("legacy"); out.writeString("{}"); out.writeString("{}")
        }
        val bean = KryoConverters.deserializeStrict(XhttpBean(), data.toByteArray())
        assertEquals("fixture:key2", bean.password); assertEquals(8443, bean.landingPort)
        assertEquals("", bean.outboundExtraJson)
    }

    @Test fun authOnlyStripsExactLengthPrefixAndMetadataNeverReachesCore() {
        val bean = bean()
        bean.auth = ""
        bean.password = "key:31" + "ab".repeat(49)
        assertEquals("ab".repeat(49), bean.effectiveAuth())
        for (value in listOf("31abcd", "31" + "zz".repeat(49), "32" + "ab".repeat(49), "31" + "ab".repeat(50))) {
            bean.password = "key:$value"; assertEquals(value, bean.effectiveAuth())
        }
        bean.auth = "31abcd"; assertEquals("31abcd", bean.effectiveAuth())
        val map = buildSingBoxOutboundXhttpBean(bean).asMap()
        for (key in listOf("padding_len", "paddingLen", "landingServer", "landingPort", "tls")) assertFalse(map.containsKey(key))
    }

    @Test fun rawXhttpAndInvalidRawRecordsAreHandledConservatively() {
        val json = """{"type":"xhttp","server":"gateway.example","server_port":443,"password":"fixture","sess":"${"aa".repeat(68)}","auth":"010203"}"""
        assertTrue(RawOutboundJson.parse(json, false)!!.single() is XhttpBean)
        val raw = ConfigBean().apply { type = 1; config = json; initializeDefaultValues() }
        val e = ProxyEntity(id = 99, groupId = 7).putBean(raw)
        assertEquals("XHTTP", raw.displayType())
        assertEquals("XHTTP", e.displayType())
        assertTrue(e.requireBean() is XhttpBean)
        assertEquals(99L, e.id); assertEquals(7L, e.groupId)
        for (invalid in listOf("broken", """{"type":"xhttp","server":"x","server_port":0}""")) {
            val original = raw.clone().apply { config = invalid }
            assertNull(original.toNativeXhttpOrNull())
            assertSame(original, ProxyEntity().putBean(original).requireBean())
        }
        assertNull(raw.clone().apply { type = 0 }.toNativeXhttpOrNull())
    }

    @Test fun checkedInLegacyConfigUriDecodesToNativeWithBothMerges() {
        val link = javaClass.getResourceAsStream("/native-upgrade-xhttp-uri.txt")!!.bufferedReader().use { it.readText().trim() }
        val bean = parseUniversal(link) as XhttpBean
        assertEquals("native-upgrade-fixture", bean.name)
        assertEquals("192.0.2.44", bean.serverAddress); assertEquals(9443, bean.serverPort)
        assertEquals("fixture-key:310102", bean.password); assertEquals("cd".repeat(68), bean.sess)
        assertEquals("01020304", bean.auth); assertEquals("fixture-decoy", bean.uuid)
        assertEquals("""{"connect_timeout":"10s","auth":"05060708"}""", bean.customOutboundJson)
        assertEquals("""{"log":{"level":"debug"}}""", bean.customConfigJson)
    }

    @Test fun standardTypesAndMarkerCredentialRoundTrips() {
        val vless = VMessBean().apply { alterId = -2; uuid = "fixture"; initializeDefaultValues() }
        assertEquals(-1, vless.alterId); assertEquals("fixture#x365", vless.uuid)
        assertEquals("VLESS", ProxyEntity().putBean(vless).displayType())
        val link = vless.toUriVMessVLESSTrojan(false)
        assertTrue(link.startsWith("vless://"))
        assertEquals("fixture#x365", parseV2Ray(link).uuid)
        assertEquals("fixture#x365", parseV2Ray("x365://fixture@x.example:443?security=none").uuid)
        val trojan = TrojanBean().apply {
            password = "fixture#fastup"; mpw = "magic+/#"; initializeDefaultValues()
        }
        assertEquals("Trojan", ProxyEntity().putBean(trojan).displayType())
        val copy = parseTrojan(trojan.toUriVMessVLESSTrojan(true))
        assertEquals(trojan.mpw, copy.mpw); assertEquals(trojan.password, copy.password)
        assertEquals(trojan.mpw, trojan.clone().mpw)
        assertEquals("fixture#fastup", parseTrojan("fastup://fixture@x.example:443?mpw=magic").password)
    }
}
