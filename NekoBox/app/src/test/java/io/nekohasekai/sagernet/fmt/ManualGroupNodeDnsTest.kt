package io.nekohasekai.sagernet.fmt

import com.esotericsoftware.kryo.io.ByteBufferInput
import com.esotericsoftware.kryo.io.ByteBufferOutput
import com.google.gson.JsonParser
import io.nekohasekai.sagernet.database.ProxyGroup
import org.junit.Assert.assertEquals
import org.junit.Test

class ManualGroupNodeDnsTest {
    @Test fun restoredGroupBindsTcpFallbackOrderedHttpsRuleAndBothAliasesToTheNodeResolver() {
        val group = ProxyGroup(id = 38, dohOverride = """
            proxy-server-nameserver: [tcp://resolver.example:8080]
            proxy-server-nameserver-policy: {'+.video.example': [https://dns1.example/dns-query, https://192.0.2.10/dns-query, https://192.0.2.11/dns-query]}
        """.trimIndent(), hostsOverride = "node.example: edge.example\nedge.example: cdn.video.example")
        val bytes = ByteBufferOutput(1024, -1).also(group::serializeToBuffer).toBytes()
        val restored = ProxyGroup().apply { deserializeFromBuffer(ByteBufferInput(bytes)) }
        val tcp = TcpEntryDnsConfig.load(restored, object : ConfigBuildEnvironment {})
        val json = requireNotNull(tcp.forHost("node.example"))
        val dns = JsonParser.parseString(json).asJsonObject.getAsJsonObject("dns")
        val byTag = dns.getAsJsonArray("servers").map { it.asJsonObject }.associateBy { it["tag"].asString }
        assertEquals("dns-group-38", dns["final"].asString)
        val resolver = byTag.getValue(dns["final"].asString)
        assertEquals("neko-policy", resolver["type"].asString)
        val hosts = resolver.getAsJsonObject("hosts")
        assertEquals("edge.example", hosts.getAsJsonArray("node.example").single().asString)
        assertEquals("cdn.video.example", hosts.getAsJsonArray("edge.example").single().asString)

        val fallback = byTag.getValue(resolver.getAsJsonArray("fallback").single().asString)
        assertEquals("tcp", fallback["type"].asString)
        assertEquals("resolver.example", fallback["server"].asString)
        assertEquals(8080, fallback["server_port"].asInt)
        val rule = resolver.getAsJsonArray("server_rules").single().asJsonObject
        assertEquals("+.video.example", rule["pattern"].asString)
        val endpoints = rule.getAsJsonArray("servers").map {
            val endpoint = byTag.getValue(it.asString)
            "${endpoint["type"].asString}://${endpoint["server"].asString}${endpoint["path"].asString}"
        }
        assertEquals(listOf("https://dns1.example/dns-query", "https://192.0.2.10/dns-query",
            "https://192.0.2.11/dns-query"), endpoints)
    }
}
