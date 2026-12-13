package io.nekohasekai.sagernet.group

import com.google.gson.JsonParser
import io.nekohasekai.sagernet.fmt.hysteria.HysteriaBean
import io.nekohasekai.sagernet.fmt.shadowsocks.ShadowsocksBean
import io.nekohasekai.sagernet.fmt.ssh.SSHBean
import io.nekohasekai.sagernet.fmt.trojan.TrojanBean
import io.nekohasekai.sagernet.fmt.tuic.TuicBean
import io.nekohasekai.sagernet.fmt.v2ray.VMessBean
import moe.matsuri.nb4a.proxy.anytls.AnyTLSBean
import moe.matsuri.nb4a.proxy.config.ConfigBean
import moe.matsuri.nb4a.proxy.xhttp.XhttpBean
import org.junit.Assert.*
import org.junit.Test

class GroupCredentialTest {
    private fun credentialWriter(bean: io.nekohasekai.sagernet.fmt.AbstractBean) =
        (credentialTarget(bean) as? CredentialTarget.Writable)?.write

    @Test fun mixedGroupSkipsKeyOnlyNodesWithoutConsumingALine() {
        val wg = io.nekohasekai.sagernet.fmt.wireguard.WireGuardBean().apply { privateKey = "untouched" }
        val chain = io.nekohasekai.sagernet.fmt.internal.ChainBean()
        val nodes = listOf(TrojanBean(), wg, TrojanBean(), chain, TrojanBean())
        val inspect = GroupCredentialPass(null)
        nodes.forEach { assertFalse(inspect.visit(credentialTarget(it))) }
        inspect.finish()
        assertTrue(nodes.filterIsInstance<TrojanBean>().all { it.password == null })
        val pass = GroupCredentialPass(CredentialDraft.parse("a\nb", true))
        assertEquals(listOf(true, false, true, false, true), nodes.map { pass.visit(credentialTarget(it)) })
        pass.finish()
        assertEquals(listOf("a", "b", "a"), nodes.filterIsInstance<TrojanBean>().map { it.password })
        assertEquals("untouched", wg.privateKey)
        val empty = GroupCredentialPass(null)
        empty.visit(credentialTarget(chain))
        assertThrows(GroupCredentialPass.Ineligible::class.java) { empty.finish() }
        assertThrows(GroupCredentialPass.Ineligible::class.java) { pass.visit(credentialTarget(XhttpBean())) }
    }

    @Test fun linesAreLiteralAndCyclingIsExplicit() {
        for (invalid in listOf("", " \t", "a\n", "\na", "a\n \nb")) {
            for (cycle in listOf(false, true)) assertNull(CredentialDraft.parse(invalid, cycle))
        }
        assertNull(CredentialDraft.parse("a\r\nb", false))
        val uniform = CredentialDraft.parse(" a ", false)!!
        assertEquals(" a ", uniform[128])
        val cycle = CredentialDraft.parse("a\r\nb\nc", true)!!
        assertEquals(listOf("a", "b", "c", "a", "b"), (0..4).map { cycle[it] })
    }

    @Test fun onlyProtocolCredentialChangesAndWholeSuffixSurvives() {
        val vless = VMessBean().apply { alterId = -1; uuid = "old#X365:extra#more"; type = "xhttp" }
        credentialWriter(vless)!!("new") // ordinary VLESS transport, not private XHTTP
        assertEquals("new#X365:extra#more", vless.uuid)
        credentialWriter(vless)!!("other#x365:from-paste")
        assertEquals("other#X365:extra#more", vless.uuid)
        val trojan = TrojanBean().apply { password = "old#FastUP#tail"; uuid = "unused"; mpw = "secondary" }
        credentialWriter(trojan)!!("new")
        assertEquals("new#FastUP#tail", trojan.password)
        assertEquals("unused", trojan.uuid)
        assertEquals("secondary", trojan.mpw)
        for (suffix in listOf("#VT:tail", "#viewTurbo#tail", "")) {
            val ss = ShadowsocksBean().apply { password = "old$suffix" }
            credentialWriter(ss)!!("new")
            assertEquals("new$suffix", ss.password)
        }
        val sl = AnyTLSBean().apply { password = "old#sL/more" }
        credentialWriter(sl)!!("new")
        assertEquals("new#sL/more", sl.password)
        val hy = HysteriaBean().apply { protocolVersion = 2; obfuscation = "secondary" }
        credentialWriter(hy)!!("new")
        assertEquals("new", hy.authPayload)
        assertEquals("secondary", hy.obfuscation)
        val tuic = TuicBean().apply { uuid = "identity" }
        credentialWriter(tuic)!!("new")
        assertEquals("new", tuic.token)
        assertEquals("identity", tuic.uuid)
    }

    private fun raw(text: String) = ConfigBean().apply { type = 1; config = text }

    @Test fun rawOutboundUsesOnlyKnownTopLevelField() {
        val oppa = raw("""{"type":"oppa","password":"old","tls":{"password":"other"},"option":3}""")
        credentialWriter(oppa)!!("new")
        val out = JsonParser.parseString(oppa.config).asJsonObject
        assertEquals("new", out["password"].asString)
        assertEquals("other", out["tls"].asJsonObject["password"].asString)
        assertEquals(3, out["option"].asInt)
        val vless = raw("""{"type":"vless","uuid":"old#x365-d","transport":{"type":"xhttp"}}""")
        credentialWriter(vless)!!("new")
        assertEquals("new#x365-d", JsonParser.parseString(vless.config).asJsonObject["uuid"].asString)
    }

    @Test fun rejectsAmbiguousSpecialAndMalformedNodes() {
        for (type in listOf("ninja", "xhttp", "unknown")) {
            assertSame(CredentialTarget.Blocked, credentialTarget(raw("""{"type":"$type","password":"old"}""")))
        }
        assertNull(credentialWriter(raw("{")))
        assertNull(credentialWriter(raw("""{"type":"oppa","password":{}}""")))
        assertNull(credentialWriter(raw("""{"type":"oppa","password":"old"}""").apply { type = 0 }))
        assertSame(CredentialTarget.Blocked, credentialTarget(XhttpBean()))
        assertSame(CredentialTarget.NotApplicable, credentialTarget(SSHBean().apply { authType = SSHBean.AUTH_TYPE_PRIVATE_KEY }))
        assertNull(credentialWriter(TrojanBean().apply { customOutboundJson = """{"type":"ninja"}""" }))
    }
}
