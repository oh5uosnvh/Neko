package io.nekohasekai.sagernet.fmt

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.esotericsoftware.kryo.io.ByteBufferInput
import com.esotericsoftware.kryo.io.ByteBufferOutput
import io.nekohasekai.sagernet.IPv6Mode
import io.nekohasekai.sagernet.backup.LegacyBackupCodec
import io.nekohasekai.sagernet.backup.LegacyProfileBackup
import io.nekohasekai.sagernet.fmt.shadowsocksr.ShadowsocksRBean
import io.nekohasekai.sagernet.ktx.parseProxies
import moe.matsuri.nb4a.proxy.anytls.AnyTLSBean
import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.database.RuleEntity
import io.nekohasekai.sagernet.fmt.trojan.TrojanBean
import io.nekohasekai.sagernet.fmt.v2ray.toUriVMessVLESSTrojan
import io.nekohasekai.sagernet.group.RawUpdater
import kotlinx.coroutines.runBlocking
import moe.matsuri.nb4a.proxy.config.ConfigBean
import moe.matsuri.nb4a.proxy.config.PrivateOutboundImport
import org.junit.Assert.*
import org.junit.Test

/** No Android/Room mocks, no alternate builder: inject platform inputs into buildConfig itself. */
class PrivateProtocolsConfigRegressionTest {
    private class Environment(override val globalAllowInsecure: Boolean = false) : ConfigBuildEnvironment {
        var id = -1L
        override fun group(id: Long): ProxyGroup? = null
        override fun profiles(ids: List<Long>): List<ProxyEntity> = emptyList()
        override fun profile(id: Long): ProxyEntity? = null
        override fun groupProfiles(id: Long): List<ProxyEntity> = emptyList()
        override fun allProfiles(): List<ProxyEntity> = emptyList()
        override fun rules(): List<RuleEntity> = emptyList()
        override fun domainStrategy(tag: String) = ""
        override val routeMode = 1
        override val serviceMode = Key.MODE_VPN
        override val allowAccess = false
        override val remoteDns = "https://resolver.example/dns-query"
        override val directDns = "192.0.2.53"
        override val enableDnsRouting = false
        override val enableFakeDns = false
        override val trafficSniffing = 0
        override val ipv6Mode = IPv6Mode.ENABLE
        override val enableClashAPI = false
        override val enableGlobalHotSwitch: Boolean get() = false
        override val enableCacheFile = true
        override val dashboardPanel = "metacubexd"
        override val logLevel = 1
        override val tunImplementation = 0
        override val mtu = 1500
        override val mixedPort = 1080
        override val resolveDestination = false
        override val bypassLanInCore = false
        override val globalCustomConfig = ""
    }

    private fun finalJson(
        bean: AbstractBean,
        testing: Boolean,
        exporting: Boolean = false,
        globalAllowInsecure: Boolean = false,
    ): JsonObject {
        val entity = ProxyEntity(id = 77, groupId = 9).putBean(bean)
        val result = buildConfig(entity, forTest = testing, forExport = exporting, environment = Environment(globalAllowInsecure))
        assertTrue(result.externalIndex.all { it.chain.isEmpty() })
        val root = JsonParser.parseString(result.config).asJsonObject
        val directory = System.getProperty("NEKOPRO_FIXTURE_DIR") ?: System.getenv("NEKOPRO_FIXTURE_DIR")
        if (!directory.isNullOrBlank() && (bean.name?.startsWith("fixture-") != true || bean.name == "fixture-1")) {
            val out = outbound(root)
            val suffix = listOf(out["network"], out["tls"]?.takeIf { it.isJsonPrimitive }, out["pass"])
                .filterNotNull().joinToString("-") { it.asString }
            val mode = if (testing) "test" else if (exporting) "export" else "connection"
            val name = "${bean.name}-${out["type"].asString}-$suffix-$mode".replace(Regex("[^a-zA-Z0-9_-]"), "_")
            val target = java.io.File(directory).apply { mkdirs() }
            check(target.isDirectory) { "Cannot create fixture directory" }
            java.io.File(target, "$name.json").writeText(result.config)
        }
        return root.apply {
            assertTrue(has("dns"))
            assertTrue(has("route"))
            assertTrue(has("inbounds"))
            assertTrue(has("outbounds"))
            assertEquals("proxy", getAsJsonObject("route").get("final").asString)
            if (!testing) assertTrue(getAsJsonArray("inbounds").any { it.asJsonObject["type"].asString == "tun" })
            if (!testing && !exporting) assertTrue(getAsJsonObject("experimental").has("cache_file"))
        }
    }

    private fun outbound(root: JsonObject): JsonObject = root.getAsJsonArray("outbounds")
        .map { it.asJsonObject }.single { it["tag"]?.asString == "proxy" }

    @Test
    fun tcpRealityVisionKeepsQqFingerprintAndXudpInConnectionAndProbe() = runBlocking<Unit> {
        val key = "CQAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
        val link = "vless://00112233-4455-4677-8899-aabbccddeeff@entry.example:443/" +
            "?type=tcp&encryption=none&flow=xtls-rprx-vision&sni=cover.example&fp=qq" +
            "&security=reality&pbk=$key&sid=12ab&packetEncoding=xudp#fixture-vision-qq"
        val bean = RawUpdater.parseSubscription(link)!!.single()
        for (testing in listOf(false, true)) {
            val out = outbound(finalJson(bean, testing))
            assertEquals("vless", out["type"].asString)
            assertEquals("xtls-rprx-vision", out["flow"].asString)
            assertEquals("xudp", out["packet_encoding"].asString)
            val tls = out.getAsJsonObject("tls")
            assertEquals("cover.example", tls["server_name"].asString)
            assertEquals("qq", tls.getAsJsonObject("utls")["fingerprint"].asString)
            val reality = tls.getAsJsonObject("reality")
            assertEquals(key, reality["public_key"].asString)
            assertEquals("12ab", reality["short_id"].asString)
        }
    }

    @Test
    fun standardAnyTlsImportKeepsTlsFieldsInConnectionAndProbe() = runBlocking<Unit> {
        val link = "anytls://fixture-only@127.0.0.1/?insecure=1&sni=example.org&fp=chrome#standard"
        val bean = RawUpdater.parseSubscription(link)!!.single() as AnyTLSBean
        assertEquals(443, bean.serverPort)
        val share = ProxyEntity().putBean(bean).toStdLink()
        assertEquals(bean, parseProxies(share).single())
        for (testing in listOf(false, true)) {
            val tls = outbound(finalJson(bean, testing)).getAsJsonObject("tls")
            assertTrue(tls["insecure"].asBoolean)
            assertEquals("example.org", tls["server_name"].asString)
            assertEquals("chrome", tls.getAsJsonObject("utls")["fingerprint"].asString)
        }
        val defaultFingerprint = parseProxies(link.replace("&fp=chrome", "")).single() as AnyTLSBean
        assertEquals("chrome", outbound(finalJson(defaultFingerprint, false)).getAsJsonObject("tls").getAsJsonObject("utls")["fingerprint"].asString)
        val strict = RawUpdater.parseSubscription(link.replace("insecure=1", "insecure=0"))!!.single() as AnyTLSBean
        val tls = outbound(finalJson(strict, false, globalAllowInsecure = true)).getAsJsonObject("tls")
        assertFalse(tls.has("insecure"))
        strict.certificates = "fixture-ca"
        assertTrue(ProxyEntity().putBean(strict).toStdLink().startsWith("sn://anytls?"))
    }

    @Test
    fun ssrClashUriBackupAndConfigRetainParametersAndNetwork() = runBlocking<Unit> {
        val bean = RawUpdater.parseSubscription("""
            proxies:
              - {name: SSR fixture, type: ssr, server: '2001:db8::5', port: 1234, cipher: aes-128-cfb, password: 'fixture:secret', protocol: auth_aes128_md5, protocol-param: '7:test', obfs: http_simple, obfs-param: example.org, udp: false}
        """.trimIndent())!!.single() as ShadowsocksRBean
        val entity = ProxyEntity().putBean(bean)
        assertEquals(3, entity.type)
        assertEquals(bean, parseProxies(entity.toStdLink()).single())
        assertEquals(bean, parseUniversal(bean.toUniversalLink()))
        val buffer = ByteBufferOutput(256, -1).apply { entity.serializeToBuffer(this) }.toBytes()
        val restored = ProxyEntity().apply { deserializeFromBufferStrict(ByteBufferInput(buffer)) }.requireBean()
        assertEquals(bean, restored)
        for (testing in listOf(false, true)) {
            val outbound = outbound(finalJson(restored, testing))
            val expected = mapOf("type" to "shadowsocksr", "server" to "2001:db8::5", "server_port" to "1234",
                "method" to "aes-128-cfb", "password" to "fixture:secret", "protocol" to "auth_aes128_md5",
                "protocol_param" to "7:test", "obfs" to "http_simple", "obfs_param" to "example.org", "network" to "tcp")
            expected.forEach { (key, value) -> assertEquals(key, value, outbound[key].asString) }
        }
    }

    @Test
    fun pre26LegacySsrRetainsOriginalTypeAndVersionZeroBlob() {
        val legacy = ByteBufferOutput(128, -1).apply {
            writeInt(0)
            writeString("example.org")
            writeInt(443)
            listOf("aes-128-cfb", "fixture-only", "origin", "", "plain", "").forEach(::writeString)
            writeInt(1)
            listOf("Legacy SSR", "", "").forEach(::writeString)
        }.toBytes()
        val payload = ByteBufferOutput(256, -1).apply {
            writeInt(0)
            writeLong(9L) // profile id
            writeLong(1L) // group id
            writeInt(3)
            writeLong(2L) // order
            writeLong(3L) // tx
            writeLong(4L) // rx
            writeInt(0) // status
            writeInt(10) // ping
            writeString("fixture-uuid")
            writeString(null) // error
            writeVarInt(legacy.size, true)
            writeBytes(legacy)
            writeBoolean(false) // dirty
        }.toBytes()
        val groups = mapOf(1L to LegacyBackupCodec.Group(ProxyGroup(id = 1), LegacyBackupCodec.Format.PRE26))
        val entity = LegacyProfileBackup.decode(payload, groups)
        assertThrows(IllegalArgumentException::class.java) {
            LegacyProfileBackup.decode(payload.copyOf(payload.size - 1), groups)
        }
        assertThrows(IllegalArgumentException::class.java) {
            LegacyProfileBackup.decode(payload + byteArrayOf(0), groups)
        }
        assertEquals(9L, entity.id)
        assertEquals(1L, entity.groupId)
        assertEquals(3, entity.type)
        val bean = entity.requireBean() as ShadowsocksRBean
        assertEquals("Legacy SSR", bean.name)
        assertEquals("fixture-only", bean.password)
        assertEquals("tcp,udp", bean.network())
    }

    private fun ninja(index: Int, network: String = "tcp", tls: Boolean = true, pass: Boolean = true): String = """
        - name: fixture-$index
          type: ninja
          server: ninja-$index.example
          port: 443
          method: aes-128-gcm
          password: fixture-password-$index
          node_password: fixture-node-$index
          tls: $tls
          servername: tls.example
          skip-cert-verify: false
          client-fingerprint: chrome
          network: $network
          ws-opts: {path: '/fixture%2Fpath?ed=0', headers: {Host: edge.example, X-Fixture: preserved}}
          pass: $pass
          pass-opts: {method: aes-128-gcm, password: fixture-pass, padding_mode: random, padding_min: 0, padding_random_max: 64}
          udp: true
    """.trimIndent().prependIndent("  ")

    @Test
    fun actual32NodePresetShapeReachesBothProductionAndTestFinalJson() = runBlocking<Unit> {
        // Attachment contains 32 nodes, not 33. Never load private attachments from tests/CI.
        val text = "proxies:\n" + (1..32).joinToString("\n") { ninja(it) }
        val nodes = RawUpdater.parseSubscription(text)!!
        assertEquals(32, nodes.size)
        for ((index, node) in nodes.withIndex()) {
            val bean = node as ConfigBean
            assertEquals("Ninja", bean.displayType())
            assertEquals("ninja-${index + 1}.example:443", bean.displayAddress())
            assertTrue(bean.canTCPing())
            assertTrue(bean.canICMPing())
            assertFalse(bean.canMapping())
            val imported = JsonParser.parseString(bean.config).asJsonObject
            // udp is a Clash capability hint, not a Ninja core option: no unsupported UDP promise.
            assertFalse(imported.has("udp"))
            for (testing in listOf(false, true)) {
                val out = outbound(finalJson(bean, testing))
                for ((key, value) in imported.entrySet()) assertEquals("lost $key", value, out[key])
                assertEquals("ninja", out["type"].asString)
                assertEquals(0, out.getAsJsonObject("pass_options")["padding_min"].asInt)
                assertFalse(out["skip_cert_verify"].asBoolean)
            }
        }
    }

    @Test
    fun wsTlsPassFalseAndNestedFieldsSurviveEditCloneShareExportAndCustomMerge() = runBlocking<Unit> {
        for (tls in listOf(false, true)) for (pass in listOf(false, true)) {
            val bean = RawUpdater.parseSubscription("proxies:\n" + ninja(1, "ws", tls, pass))!!.single() as ConfigBean
            val edited = JsonParser.parseString(bean.config).asJsonObject.apply {
                addProperty("server", "edited.example")
                addProperty("server_port", 8443)
            }
            bean.config = edited.toString()
            bean.refreshOutboundAddress()
            assertEquals("edited.example:8443", bean.displayAddress())
            val restored = parseUniversal(bean.toUniversalLink()) as ConfigBean
            assertEquals(edited, JsonParser.parseString(restored.config))
            assertEquals("edited.example", restored.serverAddress)
            restored.customOutboundJson = """{"ws_options":{"headers":{"X-Merged":"yes"}}}"""
            restored.customConfigJson = """{"log":{"level":"debug"}}"""
            for ((testing, exporting) in listOf(false to false, true to false, false to true)) {
                val root = finalJson(restored, testing, exporting)
                assertEquals("debug", root.getAsJsonObject("log")["level"].asString)
                val out = outbound(root)
                assertEquals(tls, out["tls"].asBoolean)
                assertEquals(pass, out["pass"].asBoolean)
                assertEquals("ws", out["network"].asString)
                val ws = out.getAsJsonObject("ws_options")
                assertEquals("/fixture%2Fpath?ed=0", ws["path"].asString)
                assertEquals("edge.example", ws.getAsJsonObject("headers")["Host"].asString)
                assertEquals("yes", ws.getAsJsonObject("headers")["X-Merged"].asString)
                assertEquals("fixture-pass", out.getAsJsonObject("pass_options")["password"].asString)
            }
        }
    }

    @Test
    fun mgMarkersAreNotLostAndPlainProtocolsRemainPlain() = runBlocking<Unit> {
        val yaml = """
            proxies:
              - {name: shanlian, type: anytls, server: any.example, port: 443, password: '00112233445566778899aabbccddeeff00112233445566778899aabbccddeeff#SL', sni: tls.example}
              - {name: viewTurbo, type: ss, server: ss.example, port: 443, cipher: aes-128-gcm, password: 'fixture-token#viewTurbo'}
              - {name: fastup, type: trojan, server: fast.example, port: 443, password: 'fixture-user#fastup', mpw: fixture-magic}
              - {name: explicit-fastup, type: fastup, server: fast.example, port: 443, password: fixture-user, mpw: fixture-magic}
              - {name: marker-x365, type: vless, server: x.example, port: 443, uuid: '00112233-4455-6677-8899-aabbccddeeff#x365', tls: true}
              - {name: explicit-x365, type: x365, server: x.example, port: 443, uuid: 00112233-4455-6677-8899-aabbccddeeff, tls: true}
              - {name: plain-trojan, type: trojan, server: plain.example, port: 443, password: plain}
              - {name: plain-vless, type: vless, server: plain.example, port: 443, uuid: 00112233-4455-6677-8899-aabbccddeeff, tls: true}
              - {name: oppa, type: oppa, server: oppa.example, port: 443, password: fixture-oppa, pre-connect: 4, sni: tls.example, skip-cert-verify: false, pin_sha256: 00112233445566778899aabbccddeeff00112233445566778899aabbccddeeff}
        """.trimIndent()
        val nodes = RawUpdater.parseSubscription(yaml)!!
        assertEquals(9, nodes.size)
        val types = listOf("anytls", "shadowsocks", "trojan", "trojan", "vless", "vless", "trojan", "vless", "oppa")
        for (testing in listOf(false, true)) {
            val out = nodes.map { outbound(finalJson(it.clone(), testing)) }
            assertEquals(types, out.map { it["type"].asString })
            assertEquals("00112233445566778899aabbccddeeff00112233445566778899aabbccddeeff#SL", out[0]["password"].asString)
            assertEquals("fixture-token#viewTurbo", out[1]["password"].asString)
            for (i in 2..3) {
                assertEquals("fixture-user#fastup", out[i]["password"].asString)
                assertEquals("fixture-magic", out[i]["mpw"].asString)
            }
            for (i in 4..5) assertTrue(out[i]["uuid"].asString.endsWith("#x365"))
            assertFalse(out[6].has("mpw"))
            assertEquals(4, out[8]["pre_connect"].asInt)
            assertEquals("00112233445566778899aabbccddeeff00112233445566778899aabbccddeeff", out[8]["pin_cert_sha256"].asString)
            assertTrue(out[8].getAsJsonObject("tls")["enabled"].asBoolean)
        }
        assertEquals("fixture-magic", (nodes[2].clone() as TrojanBean).mpw)
    }

    @Test
    fun unknownClashTypeFailsSnapshotInsteadOfSilentlyDroppingNode() = runBlocking<Unit> {
        val error = runCatching {
            RawUpdater.parseSubscription("proxies:\n${ninja(1)}\n  - {type: future-unknown, server: invalid.example, port: 443}")
        }.exceptionOrNull()
        assertNotNull(error)
        assertFalse(error!!.message.orEmpty().contains("fixture-password"))
    }

    @Test
    fun fastupShareAndVlessEncryptionRoundTripWithoutConfusingFlow() = runBlocking<Unit> {
        val fastup = io.nekohasekai.sagernet.fmt.trojan.parseTrojan(
            "trojan://fixture%23fastup@fast.example:443?mpw=fixture-magic&security=tls#fastup-uri"
        ).apply { initializeDefaultValues() }
        val shared = io.nekohasekai.sagernet.fmt.trojan.parseTrojan(fastup.toUriVMessVLESSTrojan(true))
            .apply { initializeDefaultValues() }
        assertEquals("fixture-magic", shared.mpw)
        assertEquals("fixture#fastup", shared.password)
        assertEquals("trojan", outbound(finalJson(shared, true))["type"].asString)
        val plain = fastup.clone().apply { mpw = "" }
        assertEquals("trojan", outbound(finalJson(plain, true))["type"].asString)
        val encrypted = RawUpdater.parseSubscription("""
            proxies:
              - {name: encryption-shape, type: x365, server: x.example, port: 443, uuid: 00112233-4455-6677-8899-aabbccddeeff, encryption: fixture-encryption, flow: xtls-rprx-vision, tls: true}
        """.trimIndent())!!.single() as io.nekohasekai.sagernet.fmt.v2ray.VMessBean
        val out = io.nekohasekai.sagernet.fmt.v2ray.buildSingBoxOutboundStandardV2RayBean(encrypted.clone(), false).asMap()
        assertEquals("fixture-encryption", out["encryption"])
        assertEquals("xtls-rprx-vision", out["flow"])
        assertTrue(encrypted.toUriVMessVLESSTrojan(false).contains("encryption=fixture-encryption"))
    }

    @Test
    fun x365KeepsXhttpTransportWhileOrdinaryVlessKeepsExistingAdapter() = runBlocking<Unit> {
        val yaml = """
            proxies:
              - name: x365-xhttp
                type: x365
                server: x.example
                port: 443
                uuid: 00112233-4455-6677-8899-aabbccddeeff
                tls: true
                network: xhttp
                xhttp-opts:
                  host: edge.example
                  path: /x365-path
                  mode: packet-up
                  extra: {headers: {X-Fixture: preserved}, no_sse_header: true, x_padding_bytes: 32-64}
        """.trimIndent()
        val bean = RawUpdater.parseSubscription(yaml)!!.single()
        for (testing in listOf(false, true)) {
            val out = outbound(finalJson(bean.clone(), testing))
            assertEquals("vless", out["type"].asString)
            val transport = out.getAsJsonObject("transport")
            assertEquals("xhttp", transport["type"].asString)
            assertEquals("edge.example", transport["host"].asString)
            assertEquals("/x365-path", transport["path"].asString)
            assertEquals("packet-up", transport["mode"].asString)
            assertTrue(transport["no_sse_header"].asBoolean)
            assertEquals("32-64", transport["x_padding_bytes"].asString)
            assertEquals("preserved", transport.getAsJsonObject("headers")["X-Fixture"].asString)
        }
        val plain = RawUpdater.parseSubscription(yaml.replace("type: x365", "type: vless"))!!.single()
        assertEquals("vless_xhttp", outbound(finalJson(plain, true))["type"].asString)
    }

    @Test
    fun markedClashRealityStreamOneUsesNativeFramingEvenForSavedProfiles() = runBlocking<Unit> {
        val id = "00112233-4455-4677-8899-aabbccddeeff"
        val yaml = """
            proxies:
              - {name: marked-stream-one, type: vless, server: node.invalid, port: 443,
                 uuid: '$id#x365', tls: true, servername: tls.invalid, client-fingerprint: chrome,
                 reality-opts: {public-key: '${"A".repeat(43)}', short-id: '0123456789abcdef'},
                 network: xhttp, xhttp-opts: {host: tls.invalid, path: /test, mode: stream-one}}
        """.trimIndent()
        val marked = RawUpdater.parseSubscription(yaml)!!.single() as io.nekohasekai.sagernet.fmt.v2ray.VMessBean
        assertEquals(0, marked.packetEncoding)
        marked.packetEncoding = 2 // A node saved by a previous build.
        val restored = marked.clone()
        for (testing in listOf(false, true)) {
            val out = outbound(finalJson(restored, testing))
            assertEquals("$id#x365", out["uuid"].asString)
            assertEquals("vless", out["type"].asString)
            assertEquals("", out["packet_encoding"]?.asString.orEmpty())
            assertEquals("stream-one", out.getAsJsonObject("transport")["mode"].asString)
            assertTrue(out.getAsJsonObject("tls").getAsJsonObject("reality")["enabled"].asBoolean)
        }
        val plain = RawUpdater.parseSubscription(yaml.replace("$id#x365", id))!!.single()
        val out = outbound(finalJson(plain, true))
        assertEquals(id, out["uuid"].asString)
        assertEquals("vless_xhttp", out["type"].asString)
        assertEquals("xudp", out["packet_encoding"].asString)
    }

    @Test
    fun heysocksUsesGatewayAndStripsOnlyLengthPrefixedAuth() = runBlocking<Unit> {
        val token = "ab".repeat(49)
        val yaml = """
            proxies:
              - {name: heysocks, type: xhttp, server: landing.example, port: 8443, gateway: 'gateway.example:9443', password: 'fixture-key:31$token', fake-net: {tcp: '${"cd".repeat(68)}'}}
        """.trimIndent()
        val bean = RawUpdater.parseSubscription(yaml)!!.single() as moe.matsuri.nb4a.proxy.xhttp.XhttpBean
        assertEquals("gateway.example:9443", bean.displayAddress())
        for (testing in listOf(false, true)) {
            val out = outbound(finalJson(bean, testing))
            assertEquals("xhttp", out["type"].asString)
            assertEquals("gateway.example", out["server"].asString)
            assertEquals(9443, out["server_port"].asInt)
            assertEquals(token, out["auth"].asString)
            assertEquals("cd".repeat(68), out["sess"].asString)
            assertFalse(out.has("tls"))
        }
        for (scheme in listOf("xhttp", "heysocks")) {
            val linked = moe.matsuri.nb4a.proxy.config.HeysocksImport.parseLink(
                "$scheme://gateway.example:9443?password=fixture-key&fake_net_tcp=${"cd".repeat(68)}&token=$token#heysocks-link"
            )
            assertEquals(token, outbound(finalJson(linked, true))["auth"].asString)
        }
        val split = moe.matsuri.nb4a.proxy.config.HeysocksImport.fromClash(mapOf(
            "gateway-server" to "split.example", "gateway-port" to 7443,
            "server" to "landing.example", "port" to 443,
            "password" to "key:31$token", "auth" to "ee".repeat(49),
        ))
        assertEquals("split.example:7443", split.displayAddress())
        assertEquals("ee".repeat(49), split.effectiveAuth())
    }

    @Test
    fun jsonMethodDoesNotMisclassifyNinjaAndFullGraphManualImportRetainsReferences() = runBlocking<Unit> {
        val original = RawUpdater.parseSubscription("proxies:\n" + ninja(1))!!.single() as ConfigBean
        val raw = RawUpdater.parseSubscription(original.config!!)!!.single() as ConfigBean
        assertEquals("Ninja", raw.displayType())
        val complete = finalJson(raw, false)
        val imported = RawUpdater.parseRaw(complete.toString())!!.single() as ConfigBean
        assertEquals(0, imported.type)
        assertEquals(complete, JsonParser.parseString(buildConfig(ProxyEntity().putBean(imported)).config))
        val subscription = RawUpdater.parseSubscription(complete.toString())!!
        assertEquals(1, subscription.size)
        assertEquals(1, (subscription.single() as ConfigBean).type)
        val future = original.config!!.replace("\"ninja\"", "\"future-protocol\"")
        assertEquals("future-protocol", JsonParser.parseString((RawUpdater.parseSubscription(future)!!.single() as ConfigBean).config).asJsonObject["type"].asString)
    }

    @Test
    fun oppaNodeLinksUseRawOutboundAndKeepPercentEncodedPassword() {
        val bean = PrivateOutboundImport.parseOppaNode(
            "oppa://fixture%2Bpassword%23suffix@oppa.example:443?preconnect=3&sni=tls.example&insecure=1&pin_sha256=00112233445566778899aabbccddeeff00112233445566778899aabbccddeeff#Oppa"
        )
        val out = outbound(finalJson(bean, true))
        assertEquals("fixture+password#suffix", out["password"].asString)
        assertEquals(3, out["pre_connect"].asInt)
        assertEquals("Oppa", bean.displayType())
        assertEquals("oppa.example:443", bean.displayAddress())
    }
    @Test
    fun legacyRawXhttpMigratesWithoutLosingMergeOrIdentity() {
        val raw = ConfigBean().apply {
            type = 1; name = "native-migration"
            config = """{"type":"xhttp","server":"gateway.example","server_port":9443,"password":"fixture-key:310102","sess":"${"cd".repeat(68)}","auth":"01020304","uuid":"decoy","connect_timeout":"9s"}"""
            customOutboundJson = """{"connect_timeout":"10s","auth":"05060708"}"""
            customConfigJson = """{"log":{"level":"debug"}}"""
            initializeDefaultValues()
        }
        val oldLink = raw.toUniversalLink()
        assertTrue(oldLink.startsWith("sn://config?"))
        val bean = parseUniversal(oldLink) as moe.matsuri.nb4a.proxy.xhttp.XhttpBean
        val entity = ProxyEntity(id = 321, groupId = 456, userOrder = 12, tx = 99).putBean(raw)
        assertSame(entity, entity.normalizeLegacyProtocol())
        assertEquals(321L, entity.id); assertEquals(456L, entity.groupId)
        assertEquals(12L, entity.userOrder); assertEquals(99L, entity.tx)
        assertEquals(ProxyEntity.TYPE_XHTTP, entity.type)
        assertNull(entity.configBean)
        assertEquals("fixture-key:310102", bean.password)
        assertEquals("cd".repeat(68), bean.sess)
        assertEquals("01020304", bean.auth)
        assertEquals(raw.customOutboundJson, bean.customOutboundJson)
        assertEquals(raw.customConfigJson, bean.customConfigJson)
        for ((testing, exporting) in listOf(false to false, true to false, false to true)) {
            val root = finalJson(bean.clone(), testing, exporting)
            val out = outbound(root)
            assertEquals("xhttp", out["type"].asString)
            assertEquals("gateway.example", out["server"].asString)
            assertEquals(9443, out["server_port"].asInt)
            assertEquals("10s", out["connect_timeout"].asString)
            assertEquals("05060708", out["auth"].asString)
            assertEquals("fixture-key:310102", out["password"].asString)
            assertEquals("cd".repeat(68), out["sess"].asString)
            assertEquals("debug", root.getAsJsonObject("log")["level"].asString)
            assertFalse(out.has("paddingLen")); assertFalse(out.has("landingServer"))
        }
        // Editing native fields is authoritative over old raw data, not a stale JSON overlay.
        bean.serverAddress = "edited.example"; bean.password = "edited-key"
        assertEquals("edited.example", outbound(finalJson(bean, true))["server"].asString)
        assertEquals("edited-key", outbound(finalJson(bean, true))["password"].asString)
    }

}
