package io.nekohasekai.sagernet.group

import io.nekohasekai.sagernet.fmt.socks.SOCKSBean
import io.nekohasekai.sagernet.fmt.shadowsocks.ShadowsocksBean
import io.nekohasekai.sagernet.fmt.trojan.TrojanBean
import io.nekohasekai.sagernet.fmt.v2ray.VMessBean
import io.nekohasekai.sagernet.ktx.parseConfigNodeLinks
import java.io.File
import kotlinx.coroutines.runBlocking
import moe.matsuri.nb4a.proxy.xhttp.XhttpBean
import moe.matsuri.nb4a.proxy.xhttp.toUri
import okio.ByteString.Companion.encodeUtf8
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.Test
import org.yaml.snakeyaml.Yaml

class GroupYamlScriptTest {
    companion object {
        @BeforeClass @JvmStatic fun requireHostBuild() {
            // Android's Gradle unit tests do not load Android-ABI libraries on the host JVM.
            // The standalone CMake host build sets this flag when running the suite.
            assumeTrue(System.getProperty("group.export.testNativeScript") == "true")
        }
    }

    private val bundled: String
        get() = listOf(File("src/main/assets"), File("NekoBox/app/src/main/assets"))
            .map { it.resolve("built-in-templates/conversion.txt") }.first { it.isFile }.readText()

    @Test fun exactBundledScriptHandlesBothPhasesAndPrivatePassThrough() {
        val script = GroupYamlScript(bundled)
        val rawVless = "vless://00000000-0000-0000-0000-000000000001#x365@one.example.test:443"
        val privateLink = "heysocks://one.example.test:443?_clash_opts=opaque"
        val results = script.links(sequenceOf(
            "heysocks://ONE.example.test:0x1bb?password=p%2521&udp_over_tcp=%2574rue&path=%2Fa#%E9%A6%99%E6%B8%AF",
            "xhttp://[2001:db8::1]:443?cipher=fixture",
            "xhttp://one.example.test:443?foo=unknown",
            rawVless, privateLink, "opaque value",
        ))
        val (hey, ip) = script.nodes(results.take(2).map { (it as GroupYamlScript.LinkResult.Node).fields })
        assertEquals("香港", hey["name"])
        assertEquals("one.example.test:443", hey["gateway"])
        assertEquals(443, hey["port"])
        assertEquals("p%21", hey["password"])
        assertEquals(true, hey["udp"])
        assertEquals(mapOf("path" to "/a"), hey["xhttp-opts"])
        assertEquals("2001:db8::1", ip["server"])
        assertNull(results[2])
        assertEquals(GroupYamlScript.LinkResult.Text(rawVless.replace("#", "%23")), results[3])
        assertEquals(GroupYamlScript.LinkResult.Text(privateLink), results[4])
        assertEquals(GroupYamlScript.LinkResult.Text("opaque value"), results[5])
    }

    @Test fun editableScriptRewritesFeedThenEditsNativeAndScriptNodes() = runBlocking {
        val calls = mutableListOf<String>()
        val script = """
            let called = false;
            const main = (input) => {
              if (called) throw new Error('shared state');
              called = true;
              if (input.phase === 'links') return {links: input.links.map(({text, scheme}) => {
                if (scheme === 'alias') return {text: 'socks5' + text.slice(5), scheme: 'ignored'};
                if (scheme === 'special') return {node: {type: 'socks5', name: 'direct', server: 'two.test', port: 1080}};
                return null;
              })};
              return {nodes: input.nodes.reverse().map(node => ({...node, name: 'duplicate'}))};
            };
        """.trimIndent()
        val text = "ALIAS://one.test:1080\nspecial://fixture\nunknown://skip"
        val result = GroupYamlExport.fromSource(text.encodeUtf8().base64(), { error("local") },
            { "proxies: [{name: duplicate}]" }, { script }) { link ->
            calls += link
            socks("parsed")
        }
        assertEquals(listOf("socks5://one.test:1080"), calls)
        assertEquals(1, result.omitted)
        assertEquals(listOf("duplicate", "duplicate 01", "duplicate 02"), proxies(result).map { it["name"] })
        assertEquals(listOf(null, "two.test", "one.test"), proxies(result).map { it["server"] })
    }

    @Test fun bundledScriptExportsNativeModesFromRawAndEncodedUserinfo() = runBlocking {
        val uuid = "9a000001-0000-4000-8000-000000000001"
        val blackstone = XhttpBean().apply {
            initializeDefaultValues()
            serverAddress = "xhttp.example.test"
            serverPort = 8443
            name = "Independent"
            password = "fixture%23key:310203"
            sess = "cd".repeat(68)
            auth = "0203"
            paddingLen = "12-61"
            outboundExtraJson = """{"connect_timeout":"9s"}"""
        }
        val source = listOf(
            "vless://$uuid#x365@vless.example.test:443?type=xhttp&mode=stream-up#First",
            "x365://$uuid%23x365@vless.example.test:443#Second",
            "ss://aes-128-gcm:fixture#viewTurbo@ss.example.test:1443#Third",
            "ss://aes-128-gcm:fixture%23viewTurbo@ss.example.test:1443#Fourth",
            "trojan://fixture#fastup@fast.example.test:2443?mpw=fixture-mpw#Fifth",
            "fastup://fixture%23fastup@fast.example.test:2443?mpw=fixture-mpw#Sixth",
            blackstone.toUri(),
        ).joinToString("\n").encodeUtf8().base64()
        val result = GroupYamlExport.fromSource(source, { error("local") }, { "mode: rule" }, { bundled }) {
            parseConfigNodeLinks(it).singleOrNull()
        }
        assertEquals(0, result.omitted)
        val nodes = checkNotNull(RawUpdater.parseRaw(checkNotNull(result.document)))
        assertEquals(7, nodes.size)
        assertTrue((nodes[0] as VMessBean).isX365)
        assertEquals("stream-up", (nodes[0] as VMessBean).xhttpMode)
        assertEquals("$uuid#x365", (nodes[1] as VMessBean).uuid)
        for (index in 2..3) assertEquals("fixture#viewTurbo", (nodes[index] as ShadowsocksBean).password)
        for (index in 4..5) {
            val fastup = nodes[index] as TrojanBean
            assertEquals("fixture#fastup", fastup.password)
            assertEquals("fixture-mpw", fastup.mpw)
        }
        val standalone = nodes.last() as XhttpBean
        assertEquals(blackstone.serverAddress, standalone.serverAddress)
        assertEquals(blackstone.serverPort, standalone.serverPort)
        assertEquals(blackstone.password, standalone.password)
        assertEquals(blackstone.sess, standalone.sess)
        assertEquals(blackstone.auth, standalone.auth)
        assertEquals(blackstone.paddingLen, standalone.paddingLen)
        assertEquals(blackstone.outboundExtraJson, standalone.outboundExtraJson)
        assertEquals("", standalone.landingServer)
        assertEquals(0, standalone.landingPort)
    }

    @Test fun localNodesUseNodesPhaseAndOriginalYamlBypassesAllTemplates() = runBlocking {
        val result = GroupYamlExport.fromSource(null, { listOf(socks("local"), socks("discard")) },
            { "mode: rule" }, { "const main = ({nodes}) => ({nodes: [{...nodes[0],name:'edited'}]})" }) {
            error("native link parser")
        }
        assertEquals(1, result.omitted)
        assertEquals("edited", proxies(result).single()["name"])
        val original = "\uFEFF# comment\r\nproxies: []\r\n"
        assertEquals(original, GroupYamlExport.fromSource(original, { error("nodes") }, { error("config") },
            { error("script") }) { error("links") }.document)
    }

    @Test fun onlyCoreJavaScriptIsAvailable() {
        val script = GroupYamlScript("""
            function main(input) {
              const forbidden = ['java', 'Java', 'Packages', 'android', 'fetch', 'XMLHttpRequest', 'WebSocket',
                  'require', 'process', 'std', 'os', 'readFile', 'loadScript', 'console', 'document',
                  'Atomics', 'SharedArrayBuffer', 'Promise'];
              if (forbidden.some(name => typeof globalThis[name] !== 'undefined')) throw Error('capability');
              return input;
            }
        """.trimIndent())
        assertEquals(listOf(GroupYamlScript.LinkResult.Text("socks5://example.test:1080")),
            script.links(sequenceOf("socks5://example.test:1080")))
        reject("import * as os from 'os'; function main(input) { return input; }")
        reject("function main() { return import('os'); }")
        reject("async function main(input) { return input; }")
    }

    @Test(timeout = 15_000) fun errorsAndLimitsAreBoundedAndRedacted() {
        reject("function main(input) { throw Error(input.links[0].text); }")
        reject("function main( {")
        reject("const wrongEntryPoint = 1;")
        reject("while (true) {}")
        reject("function main() { while (true) {} }")
        reject("function main() { return {get links() { while (true) {} }}; }")
        reject("function main() { while (true) { /^(a+)+b$/.test('a'.repeat(500)); } }")
        reject("function main() { const f = () => f(); return f(); }")
        reject("function main() { return {links:[{text:'a'.repeat(64*1024*1024)}]}; }")
        reject("function main() { return {links:[{text:'a'.repeat(3*1024*1024)}]}; }")
        reject("function main() { const x = {}; x.links = x; return x; }")
        reject("function main() { let x = {}; for (let i=0; i<40; i++) x = {x}; return {links:[x]}; }")
        reject("function main() { return {links: []}; }")
        reject("function main(input) { return input; }", "a".repeat(2 * 1024 * 1024))
        reject(" ".repeat(256 * 1024 + 1))
        assertEquals(1, GroupYamlScript(bundled).links(sequenceOf("socks5://ok.test:1080")).size)
    }

    private fun reject(source: String, text: String = "socks5://user:fixture-secret@one.test:1080") {
        val error = assertThrows(IllegalStateException::class.java) { GroupYamlScript(source).links(sequenceOf(text)) }
        assertEquals("YAML export conversion failed", error.message)
        assertNull(error.cause)
    }

    private fun socks(label: String) = SOCKSBean().apply {
        initializeDefaultValues()
        name = label
        serverAddress = "one.test"
        serverPort = 1080
    }

    private fun proxies(result: GroupYamlExport.Result): List<Map<*, *>> {
        val yaml = Yaml().load<Map<*, *>>(checkNotNull(result.document))
        return (yaml["proxies"] as List<*>).map { it as Map<*, *> }
    }
}
