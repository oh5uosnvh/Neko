package io.nekohasekai.sagernet.group

import io.nekohasekai.sagernet.ktx.parseConfigNodeLinks
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.yaml.snakeyaml.Yaml

class GroupExportNativeLinkTest {
    @Test fun storedLinksUseTheSameParserAsTheGroupEditor() = runBlocking {
        val result = GroupYamlExport.fromSource(
            "socks5://fixture-user:fixture-pass@node.example.test:1080#%E9%A6%99%E6%B8%AF%2001\n" +
                "socks4://legacy.example.test:1080#unsupported\n" +
                "unknown://omitted.example.test/",
            readLocalNodes = { error("stored links must be preferred") },
            readTemplate = { "mode: rule" },
            parseLink = { parseConfigNodeLinks(it).singleOrNull() },
        )
        val document = checkNotNull(result.document)
        val config: Map<*, *> = Yaml().load(document)
        val node = (config["proxies"] as List<*>).single() as Map<*, *>
        assertEquals("香港 01", node["name"])
        assertEquals("socks5", node["type"])
        assertEquals("fixture-user", node["username"])
        assertEquals("fixture-pass", node["password"])
        assertEquals("node.example.test", node["server"])
        assertEquals(2, result.omitted)
        assertFalse(document.contains("omitted.example.test"))
    }
}
