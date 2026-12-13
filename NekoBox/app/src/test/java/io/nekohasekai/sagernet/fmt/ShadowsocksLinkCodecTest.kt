package io.nekohasekai.sagernet.fmt

import io.nekohasekai.sagernet.fmt.shadowsocks.parseShadowsocks
import io.nekohasekai.sagernet.fmt.shadowsocks.toUri
import okio.ByteString.Companion.encodeUtf8
import org.junit.Assert.assertEquals
import org.junit.Test

class ShadowsocksLinkCodecTest {
    @Test fun decodesSip002AndLegacyLinksAndUsesTheSameUnpaddedExport() {
        val credentials = "aes-128-gcm:fixture"
        val userInfo = credentials.encodeUtf8().base64()
        val legacy = "$credentials@ss.example:8443".encodeUtf8().base64()
        val canonical = "ss://${userInfo.trimEnd('=')}@ss.example:8443#SS"
        val inputs = listOf(canonical, "ss://$userInfo@ss.example:8443#SS", "ss://$legacy#SS",
            "ss://$credentials@ss.example:8443#SS")
        for (input in inputs) {
            val bean = parseShadowsocks(input).apply { initializeDefaultValues() }
            assertEquals("aes-128-gcm", bean.method)
            assertEquals("fixture", bean.password)
            assertEquals("ss.example", bean.serverAddress)
            assertEquals(canonical, bean.toUri())
        }
    }
}
