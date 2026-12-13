package io.nekohasekai.sagernet.ui

import org.junit.Assert.assertThrows
import org.junit.Test

class JsonProfileConfigTest {
    @Test fun acceptsEmptyDraftAndNestedJsonObjects() {
        validateJsonProfileConfig("")
        validateJsonProfileConfig(" \n\t")
        validateJsonProfileConfig("{\"outbounds\":[{\"type\":\"direct\",\"tag\":\"escaped\\\"quote\"}],\"dns\":{}}")
    }

    @Test fun rejectsNonObjectAndMalformedDrafts() {
        for (text in listOf("[]", "null", "{", "{\"outbounds\":[1,]}", "{} {}", "{unquoted:1}")) {
            assertThrows(text, Exception::class.java) { validateJsonProfileConfig(text) }
        }
    }
}
