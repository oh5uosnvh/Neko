package io.nekohasekai.sagernet.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ClipboardHttpImportTest {
    @Test fun subscriptionPathOpensTheEditorWithTheOriginalUrl() {
        val url = "https://192.0.2.1:5000/api/subscribe?token=sample%2Bkey&clash=3"
        assertEquals(ClipboardHttpImport(url, false), ClipboardHttpImport.from(" $url\n"))
    }

    @Test fun rootHttpUrlRequiresAnExplicitChoice() {
        for (url in listOf("http://192.0.2.1:8080", "https://u:p@example.test/?sni=tls.example.test", "https://example.test/?token=fixture")) {
            assertEquals(ClipboardHttpImport(url, true), ClipboardHttpImport.from(url))
        }
    }

    @Test fun nodeBatchesAndYamlRemainAvailableToTheFullParser() {
        assertNull(ClipboardHttpImport.from("https://a.test/ https://b.test/"))
        assertNull(ClipboardHttpImport.from("https://a.test/\nss://encoded"))
        assertNull(ClipboardHttpImport.from("vmess://encoded"))
        assertNull(ClipboardHttpImport.from("proxies: []"))
    }
}
