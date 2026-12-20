package io.nekohasekai.sagernet.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ProcessSearchPreferenceTest {
    @Test fun alwaysFindProcessSummaryOnlyWarnsAboutBattery() {
        val resources = File("src/main/res/values-zh-rCN")
        val path = if (resources.isDirectory) File(resources, "process_search.xml")
            else File("NekoBox/app/src/main/res/values-zh-rCN/process_search.xml")
        val resource = path.readText()
        assertTrue(resource.contains("开启后会增加耗电。"))
        assertFalse(resource.contains("每条受支持连接"))
    }
}
