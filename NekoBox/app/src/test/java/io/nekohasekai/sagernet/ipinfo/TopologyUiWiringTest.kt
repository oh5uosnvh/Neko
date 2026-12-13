package io.nekohasekai.sagernet.ipinfo

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Source-contract checks supplement the Android-free policy behavior tests (not a UI runtime test). */
class TopologyUiWiringTest {
    private val appDir: File = generateSequence(File(System.getProperty("user.dir"))) { it.parentFile }
        .flatMap { dir -> sequenceOf(dir, File(dir, "app"), File(dir, "NekoBox/app")) }
        .first { File(it, "src/main/java/io/nekohasekai/sagernet/ui/ConfigurationFragment.kt").isFile }
    private val source = File(appDir,
        "src/main/java/io/nekohasekai/sagernet/ui/ConfigurationFragment.kt").readText()

    @Test
    fun obsoleteHeaderIsAbsentFromLayoutAndCallbacks() {
        val layout = File(appDir, "src/main/res/layout/layout_group_list.xml").readText()
        assertFalse(layout.contains("surge_status_card"))
        assertFalse(source.contains("refreshSurgeStatusHeader"))
        assertFalse(source.contains("surgeActiveIpSummary"))
    }

    @Test
    fun controllerDoesNotProbeOrClearHistoricalTopology() {
        assertTrue(source.contains("fun onActiveNodeConnectedRefreshIp() = Unit"))
        for (obsolete in listOf("requestNodeIpInfo", "probeGroupIpInfo", "clearLegacyExitIpInfo",
            "migrateTopologyAddressSplit", "updateIpInfo", "hideTopologyInformation")) {
            assertFalse("Retired topology controller: $obsolete", source.contains(obsolete))
        }
        assertTrue(source.contains("profileName.text = proxyEntity.displayName()"))
    }

    @Test
    fun hiddenAddressIsNeitherReadNorAnimated() {
        val bindAddress = source.substringAfter("fun bindAddress(", "").substringBefore("fun attachLatency()")
        assertTrue(bindAddress.contains("val hidden = DataStore.hideNodeAddress"))
        assertTrue(bindAddress.contains("if (pf.alwaysShowAddress && !hidden) entity.displayAddress() else null"))
        assertTrue(bindAddress.contains("addressMotion.bind(endpoint, animate && !hidden, keepMotion && !hidden)"))
    }

    @Test
    fun protocolCanShrinkWithoutDisplacingLatency() {
        val doc = javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File(appDir, "src/main/res/layout/layout_profile.xml"))
        val elements = doc.getElementsByTagName("*")
        val views = (0 until elements.length).map { elements.item(it) as org.w3c.dom.Element }
            .associateBy { it.getAttribute("android:id").substringAfter('/') }
        fun children(id: String) = views.getValue(id).childNodes.let { nodes ->
            (0 until nodes.length).mapNotNull { nodes.item(it) as? org.w3c.dom.Element }
                .map { it.getAttribute("android:id").substringAfter('/') }
        }
        assertEquals(listOf("profile_type", "profile_status_slot"), children("status_row"))
        assertEquals(listOf("profile_status"), children("profile_status_slot"))
        assertFalse(views.containsKey("profile_ip_probe"))
        assertFalse(views.containsKey("profile_ip_info"))
        assertEquals("uniform", views.getValue("profile_type").getAttribute("app:autoSizeTextType"))
        assertEquals("1", views.getValue("profile_type").getAttribute("android:maxLines"))
        assertTrue(source.contains("profileType.contentDescription = fullProtocol"))
        assertEquals("@color/node_protocol_ink", views.getValue("profile_type").getAttribute("android:textColor"))
        assertEquals("1", views.getValue("profile_type").getAttribute("android:layout_weight"))
        assertEquals("56dp", views.getValue("profile_status").getAttribute("android:minWidth"))
        assertEquals("io.nekohasekai.sagernet.widget.EndpointTextView", views.getValue("profile_address").tagName)
        assertEquals("io.nekohasekai.sagernet.widget.ProfileNameTextView", views.getValue("profile_name").tagName)
        assertTrue(children("title_row").containsAll(listOf("traffic_text", "edit", "double_column_menu", "share", "remove")))
        val actions = source.substringAfter("private fun bindActions(")
        assertTrue(actions.contains("val showActions = !select\n"))
        assertTrue(actions.contains("dualColumnMenu.isVisible = showActions && isDualColumn"))
        assertTrue(actions.contains("editButton.isVisible = showActions && !isDualColumn"))
        assertTrue(actions.contains("removeButton.isVisible = showActions && !isDualColumn"))
        assertFalse(views.keys.any { it.startsWith("profile_speed") || it.startsWith("profile_action") })
        assertTrue(source.contains("val displayedId = review?.displayedGroupId ?: adapter.groupList.getOrNull(groupPager.currentItem)?.id"))
        assertTrue(source.contains("PrivateDnsDialogHelper.showForCurrentGroup(this, groupId = displayedId)"))
    }

}
