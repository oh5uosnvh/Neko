package io.nekohasekai.sagernet.group

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RawYamlSourceTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun retainsExactYamlAndRejectsLinksAndJson() {
        val yaml = "\uFEFF# keep\r\nproxies: []\r\n"
        assertEquals(yaml, RawYamlSource.retain(yaml))
        assertNull(RawYamlSource.retain("socks5://node.example:1080\r\n"))
        assertNull(RawYamlSource.retain("{\"outbounds\": []}\r\n"))
    }

    @Test fun classifiesYamlStructureRatherThanToolbarHints() {
        val flow = "\uFEFF# flow\r\n{proxies: [], 'proxy-groups': []}\r\n"
        assertEquals(flow, RawYamlSource.retain(flow))
        val directives = "%YAML 1.1\r\n---\r\n# unchanged\r\nproxies: []\r\n"
        assertEquals(directives, RawYamlSource.retain(directives))
        for (invalid in listOf("", "# proxies: []", "proxies: [", "proxies: null", "dns: {}",
            "foo: arbitrary", "c29ja3M1Oi8vbm9kZS5leGFtcGxlOjEwODA=", "{\"proxies\":[]}")) {
            assertNull(invalid, RawYamlSource.retain(invalid))
        }
    }

    @Test fun storeKeepsOriginalYamlWhenLocalEditorChangesBody() {
        val store = SubscriptionConfigFileStore(temp.newFolder())
        val source = "proxies:\r\n  - {name: exact, type: socks5, server: node.example, port: 1080}\r\n"
        store.save(1, source, "imported")
        store.save(1, "socks5://node.example:1080#edited\n", SubscriptionConfigFileStore.LOCAL_EDIT_USER_AGENT)
        assertEquals(source, store.read(1)!!.rawYamlForExport())
    }
}
