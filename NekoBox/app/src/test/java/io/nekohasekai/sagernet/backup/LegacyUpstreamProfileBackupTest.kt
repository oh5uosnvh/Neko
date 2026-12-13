package io.nekohasekai.sagernet.backup

import com.esotericsoftware.kryo.io.ByteBufferOutput
import com.google.gson.JsonParser
import io.nekohasekai.sagernet.GroupType
import io.nekohasekai.sagernet.database.ProxyEntity
import org.junit.Assert.*
import org.junit.Test

class LegacyUpstreamProfileBackupTest {
    // Fixtures follow the source writers, never the current target bean serializer.
    private fun bytes(write: ByteBufferOutput.() -> Unit) = ByteBufferOutput(256, -1).apply(write).toBytes()

    private val groups = mapOf(42L to LegacyBackupCodec.group(bytes {
        writeInt(0); writeLong(42); writeLong(1); writeBoolean(false)
        writeString("upstream basic group"); writeInt(GroupType.BASIC); writeInt(0)
    }))

    private fun profile(type: Int, bean: ByteArray, dirty: Int = 1) = bytes {
        writeInt(0); writeLong(51); writeLong(42); writeInt(type); writeLong(2)
        writeLong(123); writeLong(456); writeInt(1); writeInt(37)
        writeString("outer-id"); writeString(null)
        writeVarInt(bean.size, true); writeBytes(bean); writeByte(dirty)
    }

    private fun decode(type: Int, bean: ByteArray) = LegacyProfileBackup.decode(profile(type, bean), groups)

    private fun ByteBufferOutput.address(port: Int = 443) {
        writeString("fixture.example"); writeInt(port)
    }

    private fun ByteBufferOutput.trailer(outbound: String = "{}", version: Int = 1) {
        writeInt(version); writeString("合成节点"); writeString(outbound); writeString("{\"fixture\":true}")
    }

    @Test fun pre26HostsIdentityAndFileDnsDoNotSilentlyChange() {
        val dns = "dns: {proxy-server-nameserver: [192.0.2.53]}"
        val pre26 = mapOf(42L to LegacyBackupCodec.Group(groups.getValue(42).value,
            LegacyBackupCodec.Format.PRE26, dns, "file"))
        fun fixture(snapshot: String?, identities: String) = bytes {
            writeInt(0); writeString("192.0.2.42"); writeInt(22)
            writeString("fixture-user"); writeInt(0); writeString("fixture-host-key")
            trailer(version = 3)
            writeString(snapshot); writeString("file")
            writeString("origin.example"); writeString("192.0.2.42"); writeString(identities)
        }
        val mapping = "{\"sni\":\"origin.example\"}"
        val restored = LegacyProfileBackup.decode(profile(17, fixture(dns, mapping)), pre26).requireBean()
        assertEquals("origin.example", restored.mappedOriginalAddress)
        assertEquals("sni", restored.mappedIdentityFields)
        assertThrows(LegacyBackupException::class.java) {
            LegacyProfileBackup.decode(profile(17, fixture(null, mapping)), pre26)
        }
        assertThrows(LegacyBackupException::class.java) {
            LegacyProfileBackup.decode(profile(17, fixture(dns, "{\"host\":\"other.example\"}")), pre26)
        }
    }

    @Test fun upstreamSshV0AuthSpecificFieldsAndHostKeySurvive() {
        // SSH v0 is identical in Official 1.4.2 and Starifly rev-24.
        for (auth in 0..2) {
            val restored = decode(17, bytes {
                writeInt(0); address(22); writeString("fixture-user"); writeInt(auth)
                if (auth == 1) writeString("synthetic-password")
                if (auth == 2) { writeString("synthetic-private-key"); writeString("synthetic-passphrase") }
                writeString("synthetic-host-key"); trailer()
            })
            val bean = requireNotNull(restored.sshBean)
            assertEquals("fixture-user", bean.username)
            assertEquals(auth, bean.authType)
            assertEquals(if (auth == 1) "synthetic-password" else "", bean.password)
            assertEquals(if (auth == 2) "synthetic-private-key" else "", bean.privateKey)
            assertEquals(if (auth == 2) "synthetic-passphrase" else "", bean.privateKeyPassphrase)
            assertEquals("synthetic-host-key", bean.publicKey)
            assertEquals("合成节点", bean.name)
        }
    }

    @Test fun officialAndStarAnyTlsDoNotUseMgFingerprintHeuristicOrIdleLayout() {
        val syntheticFingerprint = "ab".repeat(32)
        for (version in 0..1) {
            val bean = requireNotNull(decode(22, bytes {
                writeInt(version); address(); writeString("synthetic-password"); writeString("sni.example")
                writeString("h2"); writeString("synthetic-cert"); writeString(syntheticFingerprint)
                writeBoolean(true); writeString("synthetic-ech")
                if (version == 1) { writeString("synthetic-public-key"); writeString("abcdef") }
                trailer()
            }).anyTLSBean)
            assertEquals(syntheticFingerprint, bean.utlsFingerprint)
            assertEquals("", bean.certificateSha256)
            assertEquals("合成节点", bean.name)
            assertEquals("{\"fixture\":true}", bean.customConfigJson)
            assertEquals("synthetic-ech", bean.echConfig)
            assertEquals(if (version == 1) "synthetic-public-key" else "", bean.realityPubKey)
            assertEquals(if (version == 1) "abcdef" else "", bean.realityShortId)
        }
    }

    private fun v2ray(version: Int, trojan: Boolean, transport: String, mux: Boolean = false,
        muxMode: Int = 1, brutal: Boolean = true) = bytes {
        if (trojan) writeInt(2)
        writeInt(version); address(); writeString("00000000-0000-4000-8000-000000000001")
        writeString(if (trojan) "" else "xtls-rprx-vision")
        if (version >= 5) writeString("synthetic-ncryption")
        if (!trojan) writeInt(-1)
        writeString(transport)
        when (transport) {
            "grpc" -> {
                writeString("grpc-service")
                if (version == 3) { writeString("ignored.example"); writeString("grpc-service") }
            }
            "xhttp" -> {
                writeString("xhttp.example"); writeString("/split"); writeString("stream-up")
                writeString("{\"fixture\":1}")
            }
            "kcp" -> {
                writeString("synthetic-seed"); writeString("none"); writeInt(0); writeInt(0); writeInt(0)
            }
        }
        writeString("tls"); writeString("sni.example"); writeString("h2"); writeString("synthetic-cert")
        writeBoolean(true); writeString("chrome"); writeString("synthetic-public-key"); writeString("abcdef")
        writeBoolean(true); writeString("synthetic-ech"); writeInt(2)
        writeBoolean(mux); writeBoolean(true); writeInt(1); writeInt(8)
        if (version >= 7) { writeInt(muxMode); writeInt(4); writeInt(3) }
        if (version >= 8) { writeBoolean(brutal); writeInt(12); writeInt(34) }
        if (trojan) writeString("synthetic-trojan-password")
        trailer()
    }

    @Test fun officialTrojanV2WrapsV2RayV4WithNoGrpcFallthrough() {
        val restored = decode(6, v2ray(4, trojan = true, transport = "grpc"))
        val bean = requireNotNull(restored.trojanBean)
        assertEquals("grpc-service", bean.path)
        assertEquals("", bean.host)
        assertEquals("sni.example", bean.sni)
        assertEquals("synthetic-trojan-password", bean.password)
        assertEquals("{\"fixture\":true}", bean.customConfigJson)
        assertEquals(51L, restored.id)
        assertEquals(42L, restored.groupId)
        assertEquals(2L, restored.userOrder)
        assertEquals(123L, restored.tx)
        assertEquals(456L, restored.rx)
        assertEquals(37, restored.ping)
        assertEquals("outer-id", restored.uuid)
        assertNull(restored.error)
        assertTrue(restored.dirty)
    }

    @Test fun pre26TrojanV3AndHttpV0PreserveProtocolCredentials() {
        val pre26 = groups.mapValues { (_, group) -> group.copy(format = LegacyBackupCodec.Format.PRE26) }
        fun bean(wrapper: Int, vararg credentials: String) = bytes {
            writeInt(wrapper); writeInt(10); address(); repeat(3) { writeString("") }
            writeString("tcp"); writeString("none")
            writeBoolean(false); writeString(""); writeInt(0)
            writeBoolean(false); writeBoolean(false); writeInt(0); writeInt(0)
            repeat(3) { writeInt(0) }; writeBoolean(false); writeInt(0); writeInt(0)
            credentials.forEach { writeString(it) }
            trailer()
        }
        val trojan = LegacyProfileBackup.decode(profile(6, bean(3, "fixture-password", "fixture-mpw")), pre26).trojanBean!!
        assertEquals("fixture-password", trojan.password)
        assertEquals("fixture-mpw", trojan.mpw)
        val http = LegacyProfileBackup.decode(profile(1, bean(0, "fixture-user", "fixture-pass")), pre26).httpBean!!
        assertEquals("fixture-user", http.username)
        assertEquals("fixture-pass", http.password)
        assertEquals("fixture.example", http.serverAddress)
    }

    @Test fun olderGrpcV3SkipsFallthroughWhileStarV10KeepsXhttpAndVlessEncryption() {
        val v3 = requireNotNull(decode(4, v2ray(3, trojan = false, transport = "grpc")).vmessBean)
        assertEquals("grpc-service", v3.path)
        assertEquals("sni.example", v3.sni)
        assertEquals("", v3.vlessEncryption)
        val star = requireNotNull(decode(4, v2ray(10, trojan = false, transport = "xhttp")).vmessBean)
        assertEquals(-1, star.alterId)
        assertEquals("xtls-rprx-vision", star.encryption)
        assertEquals("synthetic-ncryption", star.vlessEncryption)
        assertEquals("xhttp.example", star.host)
        assertEquals("/split", star.path)
        assertEquals("stream-up", star.xhttpMode)
        assertEquals("{\"fixture\":1}", star.xhttpExtra)
        assertEquals(2, star.packetEncoding)
        assertFalse(star.enableMux!!)
        val trojan = requireNotNull(decode(6, v2ray(10, trojan = true, transport = "grpc")).trojanBean)
        assertEquals("grpc-service", trojan.path)
        assertEquals("synthetic-trojan-password", trojan.password)
    }

    @Test fun activeUnsupportedStarV2RayExtrasRejectInsteadOfSilentlyDropping() {
        val kcp = assertThrows(LegacyBackupException::class.java) {
            decode(4, v2ray(10, trojan = false, transport = "kcp"))
        }
        assertTrue(kcp.message!!.contains("mKCP"))
        val limit = assertThrows(LegacyBackupException::class.java) {
            decode(4, v2ray(10, trojan = false, transport = "grpc", mux = true))
        }
        assertTrue(limit.message!!.contains("connection limits"))
        val brutal = assertThrows(LegacyBackupException::class.java) {
            decode(4, v2ray(10, trojan = false, transport = "grpc", mux = true, muxMode = 0))
        }
        assertTrue(brutal.message!!.contains("Brutal"))
        val plain = requireNotNull(decode(4, v2ray(10, trojan = false, transport = "grpc", mux = true,
            muxMode = 0, brutal = false)).vmessBean)
        assertTrue(plain.enableMux!!)
        assertEquals(8, plain.muxConcurrency)
    }

    private fun shadowsocks(version: Int, enabled: Boolean, trailerVersion: Int = 1) = bytes {
        writeInt(version); address(); writeString("aes-128-gcm"); writeString("synthetic-password")
        writeString("fixture-plugin;mode=demo"); writeBoolean(true)
        if (version >= 3) { writeBoolean(enabled); writeBoolean(true); writeInt(1); writeInt(8) }
        if (version >= 4) { writeInt(1); writeInt(4); writeInt(3) }
        if (version >= 5) { writeBoolean(true); writeInt(12); writeInt(34) }
        trailer(version = trailerVersion)
    }

    @Test fun officialShadowsocksV2AndStarV5DisabledMuxHaveSameProfile() {
        val official = requireNotNull(decode(2, shadowsocks(2, false)).ssBean)
        val star = requireNotNull(decode(2, shadowsocks(5, false)).ssBean)
        assertEquals("aes-128-gcm", star.method)
        assertEquals(official.plugin, star.plugin)
        assertEquals(official.password, star.password)
        assertTrue(star.sUoT!!)
        assertEquals(official.name, star.name)
        assertThrows(LegacyBackupException::class.java) { decode(2, shadowsocks(5, true)) }
    }

    private fun snell(version: Int, mode: String, reuse: Boolean, network: String, custom: String,
        quicProxy: Boolean = false) = bytes {
        writeInt(4); address(); writeString("synthetic-psk"); writeInt(version)
        writeString(mode); writeString("obfs.example"); writeBoolean(reuse); writeString(network)
        writeString("synthetic-user-key"); writeString("unshaped"); writeBoolean(quicProxy)
        trailer(custom)
    }

    @Test fun starSnellId24AndJuicityId23AreNotInterchanged() {
        val restored = decode(24, snell(6, "", reuse = false, network = "udp", custom = "{\"reuse\":true,\"marker\":1}"))
        assertEquals(ProxyEntity.TYPE_SNELL, restored.type)
        val bean = requireNotNull(restored.snellBean)
        assertNull(restored.juicityBean)
        assertEquals("synthetic-psk", bean.psk)
        assertEquals("synthetic-user-key", bean.userkey)
        assertEquals("unshaped", bean.mode)
        val custom = JsonParser.parseString(bean.customOutboundJson).asJsonObject
        assertTrue(custom["reuse"].asBoolean) // explicit override wins
        assertEquals("udp", custom["network"].asString)
        assertEquals(1, custom["marker"].asInt)

        val juicity = decode(23, bytes {
            writeInt(1); address(); writeString("synthetic-uuid"); writeString("synthetic-password")
            writeString("sni.example"); writeString("synthetic-cert-pin"); writeBoolean(false); trailer()
        })
        assertEquals(ProxyEntity.TYPE_JUICITY, juicity.type)
        assertNull(juicity.snellBean)
        assertEquals("synthetic-cert-pin", requireNotNull(juicity.juicityBean).pinnedCertchainSha256)
    }

    @Test fun starSnellKeepsDisabledTlsObfuscationAndHandlesNullCustomObject() {
        val restored = decode(24, snell(4, "tls", reuse = false, network = "tcp", custom = "null"))
        val bean = requireNotNull(restored.snellBean)
        assertEquals("none", bean.obfsMode)
        assertEquals("", bean.obfsHost)
        val custom = JsonParser.parseString(bean.customOutboundJson).asJsonObject
        assertFalse(custom["reuse"].asBoolean)
        assertEquals("tcp", custom["network"].asString)
        val nonObject = assertThrows(LegacyBackupException::class.java) {
            decode(24, snell(6, "", reuse = false, network = "udp", custom = "[\"synthetic-secret\"]"))
        }
        assertFalse(nonObject.message!!.contains("synthetic-secret"))
        assertThrows(LegacyBackupException::class.java) {
            decode(24, snell(6, "", reuse = true, network = "", custom = "{}", quicProxy = true))
        }
    }

    @Test fun upstreamProfileRejectsWrongTypeMalformedSizeTrailerAndDirtyFlag() {
        val bean = shadowsocks(2, false)
        val frame = profile(2, bean)
        assertThrows(LegacyBackupException::class.java) { decode(26, bean) }
        assertThrows(IllegalArgumentException::class.java) { LegacyProfileBackup.decode(frame + byteArrayOf(0), groups) }
        assertThrows(IllegalArgumentException::class.java) { LegacyProfileBackup.decode(frame.copyOf(frame.size - 1), groups) }
        assertThrows(IllegalArgumentException::class.java) { decode(2, shadowsocks(2, false, trailerVersion = 0)) }
        assertThrows(IllegalArgumentException::class.java) { decode(2, bean + byteArrayOf(0)) }
        assertThrows(LegacyBackupException::class.java) { LegacyProfileBackup.decode(profile(2, bean, dirty = 2), groups) }
        assertFalse(LegacyProfileBackup.decode(profile(2, bean, dirty = 0), groups).dirty)
    }
}
