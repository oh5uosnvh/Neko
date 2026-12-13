package io.nekohasekai.sagernet.ui

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Test

class ConfigurationChineseLabelsTest {
    private val appDir = generateSequence(File(System.getProperty("user.dir"))) { it.parentFile }
        .flatMap { sequenceOf(it, File(it, "app"), File(it, "NekoBox/app")) }
        .first { File(it, "src/main/res/values-zh-rCN").isDirectory }

    @Test
    fun groupSearchAndJumpHaveChineseLabelsWithoutDuplicateNames() {
        val strings = mutableMapOf<String, String>()
        File(appDir, "src/main/res/values-zh-rCN").listFiles()!!
            .filter { it.extension == "xml" }.forEach { file ->
                val nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder()
                    .parse(file).getElementsByTagName("string")
                for (index in 0 until nodes.length) {
                    val node = nodes.item(index) as org.w3c.dom.Element
                    val name = node.getAttribute("name")
                    check(strings.put(name, node.textContent) == null) { "Duplicate Chinese string: $name" }
                }
            }
        assertEquals("分组", strings["search_scope_group"])
        assertEquals("全局", strings["search_scope_global"])
        assertEquals("跳转分组", strings["jump_to_group"])
        assertEquals("搜索", strings["search"])
    }
}
