package io.nekohasekai.sagernet.group

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EditableGroupConfigValidationTest {
    private val yaml = "\uFEFF# test profile\r\nproxies:\r\n  - {name: Sample, type: socks5, server: proxy.example, port: 1080}\r\n"
    private val json = """{"outbounds":[{"type":"socks","tag":"Sample","server":"proxy.example","server_port":1080}]}"""
    private val links = "# sample\r\nsocks5://proxy.example:1080#Sample\r\n"

    @Test
    fun acceptsEachEditableSourceFormat() = runBlocking {
        for (text in listOf(yaml, json, links)) {
            assertEquals(1, RawUpdater.validateEditableConfig(text).size)
        }
    }

    @Test
    fun rejectsPartialSourcesBeforeTheyCanReplaceGroupNodes() = runBlocking {
        for (text in listOf(
            "$yaml  - {name: Invalid, type: unknown, server: bad.example, port: 1080}\r\n",
            yaml.replace("port: 1080", "port: 1080, port: 1081"),
            "$json trailing data",
            "${links}unknown://proxy.example:1080\r\n",
            "# no nodes\n",
        )) {
            assertTrue(runCatching { RawUpdater.validateEditableConfig(text) }.isFailure)
        }
    }
}
