package io.nekohasekai.sagernet.ui

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.*
import org.junit.Test
import org.w3c.dom.Element

class ProfileCardAppearanceTest {
    private val main = File("src/main")
    private val android = "http://schemas.android.com/apk/res/android"
    private val app = "http://schemas.android.com/apk/res-auto"

    private fun resource(path: String): Element = DocumentBuilderFactory.newInstance()
        .apply { isNamespaceAware = true }.newDocumentBuilder()
        .parse(File(main, "res/$path")).documentElement

    private fun dimension(path: String, name: String): String {
        val nodes = resource("values/$path.xml").getElementsByTagName("dimen")
        return (0 until nodes.length).map { nodes.item(it) as Element }
            .single { it.getAttribute("name") == name }.textContent.trim()
    }

    @Test fun ordinaryCardAndSharedProfileLayoutUseTheReferenceRadius() {
        assertEquals("22dp", dimension("ui_unified", "ui_unified_card_radius"))
        assertEquals("@dimen/ui_unified_card_radius", dimension("dimens_profile_card", "profile_card_corner_radius"))
        assertEquals("@dimen/profile_card_corner_radius", resource("layout/layout_profile.xml")
            .getAttributeNS(app, "cardCornerRadius"))
    }

    @Test fun selectionChangesOnlyTheThemeColoredOutlineInBothLayouts() {
        val profile = resource("layout/layout_profile.xml")
        assertEquals("0dp", profile.getAttributeNS(app, "strokeWidth"))
        assertEquals("?attr/colorPrimary", profile.getAttributeNS(app, "strokeColor"))
        assertEquals("@color/pre26_card_surface", profile.getAttributeNS(app, "cardBackgroundColor"))
        val title = profile.getElementsByTagName("io.nekohasekai.sagernet.widget.ProfileNameTextView").item(0) as Element
        val about = resource("layout/layout_about.xml").getElementsByTagName("TextView")
        val reference = (0 until about.length).map { about.item(it) as Element }
            .single { it.getAttributeNS(android, "text") == "@string/about_project_name" }
        assertEquals(reference.getAttributeNS(android, "fontFamily"), title.getAttributeNS(android, "fontFamily"))
        assertEquals("@dimen/profile_card_name_text_size", title.getAttributeNS(android, "textSize"))
        assertEquals("14sp", dimension("dimens_profile_card", "profile_card_name_text_size"))
        assertEquals("2", title.getAttributeNS(android, "maxLines"))
        assertEquals("end", title.getAttributeNS(android, "ellipsize"))
        assertEquals("@color/surge_text_primary", title.getAttributeNS(android, "textColor"))
        val fragment = File(main, "java/io/nekohasekai/sagernet/ui/ConfigurationFragment.kt").readText()
        val rendering = fragment.substringAfter("private fun applySelected(selected: Boolean) {")
            .substringBefore('}').trim()
        assertEquals("card.strokeWidth = if (selected) selectedStrokeWidth else 0", rendering)
        assertTrue(fragment.contains(".inflate(R.layout.layout_profile, parent, false)"))
        assertEquals("2dp", dimension("dimens_configuration_native", "card_stroke_width_selected"))
    }

    @Test fun shareMenuHasOnlyThreeDirectNodeLinkActions() {
        val menu = resource("menu/profile_share_menu.xml")
        assertEquals(0, menu.getElementsByTagName("menu").length)
        val items = menu.getElementsByTagName("item")
        assertEquals(listOf("action_standard_qr", "action_standard_clipboard", "action_node_link_file"),
            (0 until items.length).map { (items.item(it) as Element).getAttributeNS(android, "id").substringAfter('/') })
    }
}
