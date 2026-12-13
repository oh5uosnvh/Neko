package io.nekohasekai.sagernet.ui

import io.nekohasekai.sagernet.group.GroupClipboardExport
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupCardClipboardExportTest {
    @Test fun groupOverflowUsesTheSameTxtFallbackAsExplicitFileExport() {
        val source = File("src/main/java/io/nekohasekai/sagernet/ui/GroupFragment.kt").readText()
        val clipboard = source.substringAfter("R.id.action_export_clipboard -> {")
            .substringBefore("R.id.action_export_file -> {")
        val file = source.substringAfter("R.id.action_export_file -> {").substringBefore("R.id.action_clear -> {")
        val encoder = source.substringAfter("private suspend fun groupExport(").substringBefore("private val exportProfiles")
        assertTrue(clipboard.contains("groupExport(groupId, clipboardOnly = true)"))
        assertTrue(clipboard.contains("GroupClipboardExport.deliver(links, openFile = { openGroupExportDocument(groupId, name) })"))
        assertTrue(file.contains("openGroupExportDocument(menuGroup.id, menuGroup.displayName())"))
        val guard = encoder.indexOf("!GroupClipboardExport.canEncode(rows.size.toLong())")
        assertTrue(guard in 0 until encoder.indexOf("snapshot.link(node)"))
    }

    @Test fun twoHundredCopiesButTwoHundredOneAndTwoHundredTwentySixChooseTxt() {
        for (size in listOf(200L, 201L, 226L)) {
            var encoded = 0
            var offeredTxt = 0
            var clipboard = "sentinel"
            val payload = GroupClipboardExport.payloadOrNull(size) { encoded++; "synthetic links" }
            GroupClipboardExport.deliver(payload, { offeredTxt++ }) { clipboard = it }
            assertEquals(if (size == 200L) 1 else 0, encoded)
            assertEquals(if (size == 200L) 0 else 1, offeredTxt)
            assertEquals(if (size == 200L) "synthetic links" else "sentinel", clipboard)
        }
    }
}
