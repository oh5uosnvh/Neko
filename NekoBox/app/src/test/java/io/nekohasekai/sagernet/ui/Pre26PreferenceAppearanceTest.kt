package io.nekohasekai.sagernet.ui

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.*
import org.junit.Test
import org.w3c.dom.Element

class Pre26PreferenceAppearanceTest {
    private val main = File("src/main")
    private val android = "http://schemas.android.com/apk/res/android"
    private val app = "http://schemas.android.com/apk/res-auto"

    private fun xml(path: String): Element = DocumentBuilderFactory.newInstance()
        .apply { isNamespaceAware = true }.newDocumentBuilder()
        .parse(File(main, "res/$path")).documentElement

    private fun Element.elements(tag: String): List<Element> =
        getElementsByTagName(tag).let { nodes -> (0 until nodes.length).map { nodes.item(it) as Element } }

    @Test fun restoredIconsResolveAndIncludeTheDragControl() {
        val rows = xml("xml/global_preferences.xml").elements("*").associateBy { it.getAttributeNS(app, "key") }
        val icons = mapOf(
            "dragScrollSpeed" to "ic_baseline_speed_24",
            "isAutoConnect" to "ic_communication_phonelink_ring",
            "appTheme" to "ic_baseline_color_lens_24",
            "mtu" to "baseline_public_24",
            "logLevel" to "ic_baseline_bug_report_24",
            "proxyApps" to "ic_navigation_apps",
            "remoteDns" to "ic_action_dns",
        )
        for ((key, icon) in icons) {
            assertEquals("@drawable/$icon", rows.getValue(key).getAttributeNS(app, "icon"))
            assertTrue(File(main, "res/drawable/$icon.xml").isFile)
        }
    }

    @Test fun customRootCaUsesTheNeighboringRowsIconColumn() {
        val certificate = xml("xml/global_preferences.xml").elements("Preference")
            .single { it.getAttributeNS(app, "key") == "customRootCa" }
        assertEquals("@bool/config_materialPreferenceIconSpaceReserved",
            certificate.getAttributeNS(app, "iconSpaceReserved"))
    }

    @Test fun rowSelectorShowsKeyboardFocusWithoutPressedState() {
        val items = xml("drawable/pre26_preference_focus.xml").elements("item")
        assertEquals(2, items.size)
        assertEquals("true", items.first().getAttributeNS(android, "state_focused"))
        assertEquals("?attr/colorPrimary", items.first().elements("stroke").single().getAttributeNS(android, "color"))
        assertTrue(items.none { it.hasAttributeNS(android, "state_pressed") })
        assertEquals("@android:color/transparent", items.last().getAttributeNS(android, "drawable"))
        val title = xml("layout/preference_settings_card_heading.xml").elements("TextView")
            .single { it.getAttributeNS(android, "id") == "@android:id/title" }
        assertEquals("?attr/colorPrimary", title.getAttributeNS(android, "textColor"))
    }

    private fun styles() = xml("values/themes.xml").elements("style").associateBy { it.getAttribute("name") }

    private fun Element.item(name: String) = elements("item").single { it.getAttribute("name") == name }.textContent.trim()

    private fun source(path: String) = File(main, "java/io/nekohasekai/sagernet/$path.kt").readText()

    @Test fun dayAndNightSwatchesReachTheCardListsAndSettingsEditors() {
        val swatches = mapOf(
            "values" to ("#EEECEF" to "#FCF8F9"),
            "values-night" to ("#121315" to "#252628"),
        )
        for ((qualifier, swatch) in swatches) {
            val colors = xml("$qualifier/pre26_card_colors.xml").elements("color").associateBy { it.getAttribute("name") }
            assertEquals(swatch.first, colors.getValue("pre26_card_canvas").textContent.trim())
            assertEquals(swatch.second, colors.getValue("pre26_card_surface").textContent.trim())
            val surge = xml("$qualifier/colors.xml").elements("color").associateBy { it.getAttribute("name") }
            assertEquals("@color/pre26_card_canvas", surge.getValue("surge_canvas").textContent.trim())
        }
        for (layout in listOf("route", "group", "profile_list", "config_settings", "settings_activity", "chain_settings")) {
            assertEquals("$layout canvas", "@color/surge_canvas", xml("layout/layout_$layout.xml").getAttributeNS(android, "background"))
        }
        for (layout in listOf("edit_config", "subscription_config")) {
            assertEquals("$layout canvas", "@color/pre26_card_canvas", xml("layout/layout_$layout.xml").getAttributeNS(android, "background"))
        }
        val appBar = xml("layout/layout_appbar.xml")
        assertEquals("@color/pre26_card_canvas", appBar.getAttributeNS(android, "background"))
        val toolbar = appBar.elements("*").single { it.getAttributeNS(android, "id") == "@+id/toolbar" }
        assertEquals("@color/pre26_card_canvas", toolbar.getAttributeNS(android, "background"))
        assertEquals(1, appBar.elements("*").size)
    }

    @Test fun appCompatAndMaterialDialogsShareTheCornerRadiusAndFill() {
        val styles = styles()
        val material = "ThemeOverlay.MaterialComponents.MaterialAlertDialog.SagerNet"
        val appCompat = "ThemeOverlay.SagerNet.AlertDialog"
        for (theme in listOf("Theme.SagerNet", "Theme.SagerNet.Dialog")) {
            assertEquals("@style/$appCompat", styles.getValue(theme).item("alertDialogTheme"))
            assertEquals("@style/$material", styles.getValue(theme).item("materialAlertDialogTheme"))
        }
        assertEquals(material, styles.getValue(appCompat).getAttribute("parent"))
        assertEquals("@drawable/pre26_dialog_background", styles.getValue(appCompat).item("android:windowBackground"))
        val radius = xml("drawable/pre26_dialog_background.xml").elements("corners")
            .single().getAttributeNS(android, "radius")
        assertEquals("@dimen/ui_unified_popup_radius", radius)
        assertEquals(radius, styles.getValue(material).item("android:dialogCornerRadius"))
        assertEquals("@color/pre26_card_surface", styles.getValue(material).item("colorSurface"))
        assertEquals("false", styles.getValue(material).item("elevationOverlayEnabled"))
        val fill = xml("drawable/pre26_dialog_background.xml").elements("solid").single()
        assertEquals("@color/pre26_card_surface", fill.getAttributeNS(android, "color"))
        val background = xml("drawable/pre26_dialog_background.xml")
        for (edge in listOf("Left", "Top", "Right", "Bottom")) {
            assertEquals("24dp", background.getAttributeNS(android, "inset$edge"))
        }
        val nestedField = xml("drawable/bg_pre26_inset_field.xml")
        assertEquals("@color/pre26_inset_surface", nestedField.elements("solid").single().getAttributeNS(android, "color"))
        assertEquals("@dimen/ui_unified_input_radius", nestedField.elements("corners").single().getAttributeNS(android, "radius"))
        assertEquals("0dp", xml("layout/layout_profile.xml").getAttributeNS(app, "strokeWidth"))
    }

    @Test fun inputDialogsRetainTheOriginalFieldSpacingAndBackground() {
        for (layout in listOf("password_dialog", "urltest_preference_dialog")) {
            val field = xml("layout/layout_$layout.xml")
                .elements("com.google.android.material.textfield.TextInputLayout").single()
            assertFalse(field.hasAttribute("style"))
            assertEquals("@color/pre26_card_surface", field.getAttributeNS(app, "boxBackgroundColor"))
            assertEquals("20dp", field.getAttributeNS(android, "layout_marginStart"))
            assertEquals("20dp", field.getAttributeNS(android, "layout_marginEnd"))
        }
        val editor = source("widget/CopyableEditTextPreferenceDialog")
        assertTrue(editor.contains("android.R.attr.editTextBackground"))
        assertTrue(editor.contains("LayerDrawable(arrayOf(fill, underline))"))
        assertTrue(editor.contains("InputType.TYPE_TEXT_FLAG_MULTI_LINE"))
        assertFalse(editor.contains("bg_pre26_inset_field"))
        assertFalse(editor.contains("et.setPaddingRelative"))
        assertTrue(editor.contains("return dialog.withPreferenceMotion()"))
        assertTrue(source("widget/ChoicePreferenceDialogs").contains("withDialogBackdrop().apply"))
    }

    @Test fun layoutCardsAndInsetFieldsAreBorderless() {
        for (layout in File(main, "res/layout").listFiles().orEmpty().filter { it.extension == "xml" }) {
            val root = xml("layout/${layout.name}")
            val materialCard = "com.google.android.material.card.MaterialCardView"
            val cards = root.elements(materialCard) + listOf(root).filter { it.tagName == materialCard }
            for (card in cards) {
                val stroke = card.getAttributeNS(app, "strokeWidth")
                assertTrue("${layout.name}: $stroke", stroke.isEmpty() || stroke == "0dp")
            }
        }
        val insetInput = styles().getValue("Widget.NekoPro.InsetInput")
        assertEquals("0dp", insetInput.item("boxStrokeWidth"))
        assertEquals("0dp", insetInput.item("boxStrokeWidthFocused"))
        assertEquals("@color/pre26_inset_surface", insetInput.item("boxBackgroundColor"))
    }

    @Test fun listMenusShareTheNodeCardSwatchAndUnifiedRadius() {
        val styles = styles()
        val background = xml("drawable/bg_surge_popup_menu.xml")
        val fill = background.elements("solid").single()
        assertEquals("@color/pre26_card_surface", fill.getAttributeNS(android, "color"))
        assertEquals(fill.getAttributeNS(android, "color"),
            xml("layout/layout_profile.xml").getAttributeNS(app, "cardBackgroundColor"))
        assertEquals("@dimen/ui_unified_popup_radius",
            background.elements("corners").single().getAttributeNS(android, "radius"))
        for (theme in listOf("Theme.SagerNet", "ThemeOverlay.NekoPro.PopupMenu")) {
            val style = styles.getValue(theme).item("listPopupWindowStyle").removePrefix("@style/")
            assertEquals("@drawable/bg_surge_popup_menu", styles.getValue(style).item("android:popupBackground"))
        }
        assertEquals("@color/surge_surface", styles.getValue("Theme.SagerNet").item("colorSurface"))
        val preference = File(main, "java/moe/matsuri/nb4a/ui/SimpleMenuPreference.kt").readText()
        val choice = source("widget/ChoiceMenuPopup")
        val flMenu = source("widget/FlMenu")
        val appearance = source("widget/MenuAppearance")
        val picker = source("ui/TopBarController")
        assertTrue(preference.contains("findViewById<TextView>(android.R.id.title)"))
        assertTrue(preference.contains("ChoiceMenuPopup(target, title,"))
        assertTrue(choice.contains("MenuAppearance.popupBackground(context)"))
        assertTrue(choice.contains("showAsDropDown(anchor, horizontalOffset("))
        assertTrue(flMenu.contains("MenuAppearance.popupSurfaceColor(anchor.context)"))
        assertTrue(appearance.contains("ContextCompat.getColor(context, R.color.pre26_card_surface)"))
        assertTrue(appearance.contains("getDimension(R.dimen.ui_unified_popup_radius)"))
        assertTrue(picker.contains("MenuAppearance.popupBackground(context)"))
        for (ordinaryMenu in listOf(choice, flMenu, picker, source("widget/AnimatedPopupWindow"))) {
            assertFalse(ordinaryMenu.contains("DialogBackdrop"))
            assertFalse(ordinaryMenu.contains("acquireChoiceBackdrop"))
        }
        val radius = xml("values/ui_unified.xml").elements("dimen")
            .single { it.getAttribute("name") == "ui_unified_popup_radius" }
        assertEquals("22dp", radius.textContent.trim())
    }

    @Test fun routeEditorUsesSharedCardsWithAllPreferencesInOrder() {
        assertTrue(source("ui/RouteSettingsActivity").contains(
            "class MyPreferenceFragmentCompat : Pre26PreferenceFragment()"))
        val screen = xml("xml/route_preferences.xml")
        val category = screen.elements("PreferenceCategory").single()
        assertEquals("@string/cag_route", category.getAttributeNS(app, "title"))
        assertEquals(listOf("routeName", "serverConfig", ""),
            screen.elements("*").filter { it.parentNode == screen }.map { it.getAttributeNS(app, "key") })
        assertEquals(listOf("routePackages", "routeDomain", "routeIP", "routePort", "routeSource",
            "routeSourcePort", "routeNetwork", "routeProtocol", "routeOutbound"),
            category.elements("*").map { it.getAttributeNS(app, "key") })
    }

    @Test fun routeCardUsesReleaseSpacingAndClickablePlainTextOutbound() {
        val card = xml("layout/layout_route_item.xml")
        val views = card.elements("*").associateBy { it.getAttributeNS(android, "id") }
        val outbound = views.getValue("@+id/route_outbound")
        val toggle = views.getValue("@+id/enable")
        assertEquals("@style/RouteCardElevated", card.getAttribute("style"))
        assertEquals("4dp", card.getAttributeNS(android, "layout_margin"))
        val routeStyle = xml("values/route_unified.xml").elements("style")
            .single { it.getAttribute("name") == "RouteCardElevated" }
        val routeItems = routeStyle.elements("item").associate { it.getAttribute("name") to it.textContent.trim() }
        assertEquals("@dimen/day_card_elevation", routeItems["cardElevation"])
        assertEquals("@dimen/ui_unified_card_radius", routeItems["cardCornerRadius"])
        assertEquals("@color/pre26_card_surface", routeItems["cardBackgroundColor"])
        val warning = xml("layout/layout_empty_route.xml")
        assertEquals(card.getAttribute("style"), warning.getAttribute("style"))
        assertEquals(card.getAttributeNS(android, "layout_margin"), warning.getAttributeNS(android, "layout_margin"))
        assertEquals("bottom", (toggle.parentNode as Element).getAttributeNS(android, "gravity"))
        assertEquals("2dp", toggle.getAttributeNS(android, "layout_marginBottom"))
        assertEquals("12dp", outbound.getAttributeNS(android, "layout_marginBottom"))
        assertEquals("TextView", outbound.tagName)
        assertFalse(outbound.hasAttributeNS(android, "background"))
        assertTrue(source("ui/RouteFragment").contains("routeOutbound.setOnClickListener"))
    }

    @Test fun singleAndDualColumnNodeSpacingAndDayShadows() {
        val profile = xml("layout/layout_profile.xml")
        val bind = source("ui/ConfigurationFragment").substringAfter("override fun onBindViewHolder(holder: ConfigurationHolder, position: Int)")
            .substringBefore("override fun onViewAttachedToWindow")
        assertTrue(Regex("getDimensionPixelSize\\(\\s*(?://[^\\n]*\\n\\s*)*R\\.dimen\\.rule_card_vertical_margin,?\\s*\\)").containsMatchIn(bind))
        assertFalse(bind.contains("profile_grid_card_margin"))
        assertTrue(bind.contains("margins.topMargin = verticalMargin"))
        assertTrue(bind.contains("margins.bottomMargin = verticalMargin"))
        assertEquals("@dimen/day_card_elevation", profile.getAttributeNS(app, "cardElevation"))
        fun elevation(resource: String) = xml(resource).elements("dimen")
            .single { it.getAttribute("name") == "day_card_elevation" }.textContent.trim()
        assertEquals("@dimen/route_card_elevation", elevation("values/settings_cards.xml"))
        assertEquals("0dp", elevation("values-night/settings_cards.xml"))
    }
}
