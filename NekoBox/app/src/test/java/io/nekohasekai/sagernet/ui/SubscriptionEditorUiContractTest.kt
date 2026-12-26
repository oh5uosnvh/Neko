package io.nekohasekai.sagernet.ui

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

class SubscriptionEditorUiContractTest {
    private val main = File("src/main")

    private fun source(name: String) = File(main, "java/io/nekohasekai/sagernet/ui/$name.kt").readText()

    private fun chineseStrings(name: String): Map<String, String> {
        val nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File(main, "res/values-zh-rCN/$name.xml")).getElementsByTagName("string")
        return (0 until nodes.length).associate { index ->
            val node = nodes.item(index) as Element
            node.getAttribute("name") to node.textContent.replace("\\\"", "\"")
        }
    }

    @Test fun batchEditorOpensExpandedAndDoesNotAttachFieldErrors() {
        val source = source("BatchSubscriptionLinksDialog")
        assertTrue(source.contains("alwaysExpanded = true"))
        assertTrue(source.contains("secondaryIcon = R.drawable.ic_action_paste"))
        assertTrue(source.contains("secondaryLabel = R.string.batch_links_paste"))
        assertFalse(source.contains("sheet.input.error"))
        assertEquals("一行一个订阅链接", chineseStrings("batch_import_input").getValue("batch_links_hint"))
        assertEquals(BatchSubscriptionLinks.Result.TooLong,
            BatchSubscriptionLinks.parse("x".repeat(BatchSubscriptionLinks.MAX_INPUT_CHARS + 1)))
    }

    @Test fun regexEditorUsesCenteredHeaderAndOneExampleForBothFields() {
        val editor = source("GroupSettingsActivity").substringAfter("groupFilterEditor.setOnPreferenceClickListener")
            .substringBefore("groupType.setOnPreferenceChangeListener")
        assertTrue(editor.contains("centerTitle = true, alwaysExpanded = true"))
        assertTrue(editor.contains("hint = getString(R.string.group_filter_example)"))
        assertTrue(editor.contains("includeInput?.let { addPattern(R.string.group_filter_include, it) }"))
        assertTrue(editor.contains("excludeInput?.let { addPattern(R.string.group_filter_exclude, it) }"))
        assertTrue(editor.contains("current.mode == io.nekohasekai.sagernet.group.GroupNodeFilterMode.INCLUDE"))
        assertTrue(editor.contains("current.mode == io.nekohasekai.sagernet.group.GroupNodeFilterMode.EXCLUDE"))
        assertTrue(editor.contains("includePattern = includeInput?.text?.toString() ?: current.includePattern"))
        assertTrue(editor.contains("excludePattern = excludeInput?.text?.toString() ?: current.excludePattern"))
        assertTrue(editor.contains("(includeInput ?: excludeInput)?.error"))
        assertFalse(editor.contains("group_filter_prompt"))
        assertEquals("示例:香港|新加坡 或 香港\"iepl\"|新加坡",
            chineseStrings("group_node_filter").getValue("group_filter_example"))
    }
}
