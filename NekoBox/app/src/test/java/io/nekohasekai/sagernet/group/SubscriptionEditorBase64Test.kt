package io.nekohasekai.sagernet.group

import java.util.Base64
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SubscriptionEditorBase64Test {
    @Test fun opensLegacyBase64VariantsWithoutNormalizingTheirLinks() = runBlocking {
        // These fixtures contain alphabet positions 62 and 63 and both kinds of short tail.
        val cases = listOf(
            "eDovL3gj77+/77+/P34=" to "x://x#\uFFFF\uFFFF?~",
            "eDovL3gj77-_77-_P34" to "x://x#\uFFFF\uFFFF?~",
            "\uFEFFeDovL3gj77+_\r\n77-/\tP34= =\n==" to "x://x#\uFFFF\uFFFF?~",
            // Okio ignored unused bits and accepted excess, missing, or spaced trailing '='.
            "eDovL3h" to "x://x",
            "eDovL3gjYf= \n=\t=" to "x://x#a",
            Base64.getEncoder().encodeToString("\uFEFF# 名前\r\nx://x#\uFFFD\n".toByteArray()) to
                "# 名前\r\nx://x#\uFFFD\n",
        )
        for ((encoded, plain) in cases) {
            assertEquals(plain, SubscriptionEditorFormat.storedLinks(encoded))
            val draft = SubscriptionEditorFormat.open(encoded, "sideband")
            assertEquals(SubscriptionEditorFormat.Draft(plain, SubscriptionEditorFormat.Format.LINKS, "sideband"), draft)
            assertEquals(draft, SubscriptionEditorFormat.edited(encoded, SubscriptionEditorFormat.Format.YAML, "sideband"))
        }
    }

    @Test fun malformedWrappersNeverYieldPartialStoredOrPastedLinks() {
        val link = "x://x#".toByteArray()
        val encoder = Base64.getEncoder()
        val malformedBytes = listOf(byteArrayOf(0xc3.toByte()), byteArrayOf(0xc0.toByte(), 0xaf.toByte()),
            byteArrayOf(0xed.toByte(), 0xa0.toByte(), 0x80.toByte()))
        val invalid = listOf("eDovL3gjA", "eDov=L3g", "eDovL3g=A", "eDovL3g!", "eDovL3g\u00a0",
            "eDov\u000bL3g", "eDov\uFEFFL3g", "====", encoder.encodeToString("x://ok\r\nnot a link".toByteArray())) +
            malformedBytes.map { encoder.encodeToString(link + it) }
        for (input in invalid) {
            assertNull(SubscriptionEditorFormat.storedLinks(input))
            assertEquals(input, SubscriptionEditorFormat.edited(input, SubscriptionEditorFormat.Format.YAML, null).text)
        }
    }
}
