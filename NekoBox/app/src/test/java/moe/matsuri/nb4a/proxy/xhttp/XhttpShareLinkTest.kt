package moe.matsuri.nb4a.proxy.xhttp

import moe.matsuri.nb4a.proxy.config.HeysocksImport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class XhttpShareLinkTest {
    @Test fun defaultNodeUsesPre26WireSpelling() {
        val canonical = "xhttp://gateway.example:10051?password=fixture:key2&sess=abcd#Test%20Node"
        val prior = "xhttp://gateway.example:10051?password=fixture%3Akey2&sess=abcd&padding_len=8-64&landing_port=0#Test%20Node"
        for (input in listOf(canonical, prior)) {
            val bean = HeysocksImport.parseLink(input)
            assertEquals("fixture:key2", bean.password)
            assertEquals(canonical, bean.toUri())
        }
    }

    @Test fun explicitMetadataAndReservedCharactersSurvive() {
        val bean = HeysocksImport.parseLink("xhttp://[2001:db8::1]:10051?password=key:ab%26%23%2B&padding_len=4-8&landing_port=8443#Test")
        val uri = bean.toUri()
        assertTrue(uri.contains("password=key:ab%26%23%2B"))
        val copy = HeysocksImport.parseLink(uri)
        assertEquals("key:ab&#+", copy.password)
        assertEquals("4-8", copy.paddingLen)
        assertEquals(8443, copy.landingPort)
        assertEquals("2001:db8::1", copy.serverAddress)
    }
}
