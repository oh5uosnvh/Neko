package io.nekohasekai.sagernet.ui

import io.nekohasekai.sagernet.widget.CompactMenuGeometry
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.*
import org.junit.Test

/** JVM behavior + Android wiring contracts. Runs without Gradle/Android SDK. */
class CompactNavigationBehaviorTest {
    private val source = File("src/main/java/io/nekohasekai/sagernet")
    private fun code(path: String) = File(source, path).readText()
    private val android = "http://schemas.android.com/apk/res/android"

    @Test fun menuOrderIconsAndIndependentCheckGroups() {
        val xml = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            .newDocumentBuilder().parse(File("src/main/res/menu/main_drawer_menu.xml"))
        val items = xml.getElementsByTagName("item")
        val expected = listOf("configuration", "group", "route", "settings", "mode_rule",
            "mode_global", "logcat", "traffic", "tools", "about", "builtin_templates").map { "@+id/nav_$it" }
        assertEquals(expected, (0 until items.length).map {
            (items.item(it) as org.w3c.dom.Element).getAttributeNS(android, "id")
        })
        for (i in 0 until items.length) {
            val item = items.item(i) as org.w3c.dom.Element
            val icon = item.getAttributeNS(android, "icon").removePrefix("@drawable/")
            val drawable = File("src/main/res/drawable/$icon.xml").readText()
            assertTrue("$icon must remain a vector", drawable.contains("<vector"))
        }
        val groups = xml.getElementsByTagName("group")
        for (i in 0 until groups.length) assertEquals("all",
            (groups.item(i) as org.w3c.dom.Element).getAttributeNS(android, "checkableBehavior"))
    }

    @Test fun modeChecksSurviveEveryPageChange() {
        val rule = 101
        val global = 102
        for (mode in listOf(0, 1)) for (page in 1..9) {
            fun checked(id: Int) = CompactNavigationSelection.isChecked(id, page, mode, rule, global)
            assertTrue(checked(page))
            assertFalse(checked(if (page == 9) 1 else page + 1))
            assertEquals(mode != 1, checked(rule))
            assertEquals(mode == 1, checked(global))
            assertEquals(2, (1..9).count(::checked) + listOf(rule, global).count(::checked))
        }
    }

    @Test fun naturalWidthIncludesTextIconArrowAndSurfacePadding() {
        // Four Chinese glyphs at 15px + two row paddings + icon/gap + submenu arrow/gap.
        val measuredRow = 4 * 15 + 24 + 20 + 12 + 11 + 8
        assertEquals(147, CompactMenuGeometry.width(measuredRow, 12, 144, 360, 1080, 8))
        assertEquals(147, CompactMenuGeometry.width(measuredRow, 12, 144, 360, 320, 8))
        assertEquals(144, CompactMenuGeometry.width(60, 12, 144, 360, 1080, 8))
        assertEquals(360, CompactMenuGeometry.width(800, 12, 144, 360, 1080, 8))
    }

    @Test fun childPageDoesNotInflateRootAndCanShrinkBack() {
        fun width(row: Int) = CompactMenuGeometry.width(row, 12, 144, 360, 400, 8)
        val root = width(150)
        val child = width(280)
        assertEquals(162, root)
        assertEquals(292, child)
        assertEquals(root, width(150))
    }

    @Test fun narrowWindowsAndDensityClampSafely() {
        for (density in 1..4) for (viewportDp in listOf(1, 8, 32, 96, 144, 180, 240, 320, 600)) {
            val viewport = viewportDp * density
            val width = CompactMenuGeometry.width(800 * density, 12 * density,
                144 * density, 360 * density, viewport, 8 * density)
            assertTrue(width > 0)
            assertTrue(width <= viewport)
            for (desired in listOf(-500, 0, 100, 5000)) {
                val x = CompactMenuGeometry.x(desired, 21, 21 + viewport, width, 8 * density)
                assertTrue(x >= 21)
                assertTrue(x + width <= 21 + viewport)
            }
        }
    }

    @Test fun realFlMenuUsesNaturalRowsRatherThanScreenOrTreeWidth() {
        val fl = code("widget/FlMenu.kt")
        val measurement = fl.substringAfter("private fun measureWidth(").substringBefore("private fun pageHeight(")
        assertTrue(measurement.contains("rows.childCount"))
        assertTrue(measurement.contains("View.MeasureSpec.UNSPECIFIED"))
        assertTrue(measurement.contains("row.measuredWidth"))
        assertTrue(measurement.contains("CompactMenuGeometry.width"))
        assertFalse(measurement.contains("collect("))
        assertFalse(fl.contains("LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)"))
        assertFalse(fl.contains("maxLines = 1"))
        assertTrue(fl.contains("val width = measureWidth(next, screen)"))
        assertTrue(fl.contains("from.view.layoutParams = pageParams(outgoingWidth, start.height())"))
        assertTrue(fl.contains("moveSurface(envelope)"))
        assertTrue(fl.contains("moveSurface(motion.destination)"))
        val perFrame = fl.substringAfter("addUpdateListener { drawFrame(").substringBefore("addListener(")
        assertFalse(perFrame.contains("moveSurface"))
        assertFalse(perFrame.contains("requestLayout"))
        assertTrue(code("ui/AppCompatPopupWindowHelper.kt").contains("FlMenu.showReserved"))
    }

    @Test fun manualProtocolPickerUsesMenuTimingNotTheEditorPreference() {
        val fl = code("widget/FlMenu.kt")
        val paging = fl.substringAfter("private fun switchPages(").substringBefore("private fun settlePage(")
        assertTrue(paging.contains("duration = PAGE_DURATION_MS"))
        assertTrue(paging.contains("interpolator = DecelerateInterpolator(1.5f)"))
        assertFalse(paging.contains("R.id.action_manual_input"))
        assertFalse(paging.contains("pageTransitionDurationMs"))
        assertFalse(paging.contains("UiPageMotion"))
    }

    @Test fun navigationLeftVectorAndSpacedThemeSelectedFrameRemainWired() {
        val fl = code("widget/FlMenu.kt")
        val row = fl.substringAfter("private fun row(item:")
        val text = row.indexOf("text = item.title")
        assertTrue(row.indexOf("\n            addIcon()") in 0 until text)
        assertFalse(fl.contains("if (navigation) addIcon()"))
        assertTrue(fl.contains("topMargin = dp(2)"))
        assertTrue(fl.contains("bottomMargin = dp(2)"))
        assertTrue(fl.contains("isSelected = item.isChecked"))
        assertTrue(row.contains("SelectedMenuBackground.outline(context, dp(12).toFloat())"))
        assertTrue(row.contains("DrawableCompat.setTint(drawable, titleColor)"))
        assertTrue(row.contains("setTextColor(if (item.isEnabled) titleColor else hintColor)"))
        assertFalse(row.contains("accentColor"))
        assertFalse(row.contains("Typeface.BOLD"))
        assertFalse(fl.contains("DialogBackdrop"))
        assertFalse(fl.contains("FLAG_DIM_BEHIND"))
        val frame = code("widget/SelectedMenuBackground.kt")
        assertTrue(frame.contains("fill: Int = Color.TRANSPARENT"))
        assertTrue(frame.contains("setColor(fill)"))
        assertTrue(frame.contains("setStroke("))
        assertTrue(frame.contains("card_stroke_width_selected"))
        assertTrue(frame.contains("R.attr.colorPrimary"))
        assertTrue(code("ui/MainActivity.kt").contains("CompactNavigationSelection.isChecked"))
    }

    @Test fun noSlidingDrawerAndLegacyCallbacksStillWork() {
        val host = code("widget/NavigationPopupHost.kt")
        assertTrue(host.contains("setDrawerLockMode(LOCK_MODE_LOCKED_CLOSED)"))
        assertEquals(4, Regex("override fun openDrawer").findAll(host).count())
        assertEquals(4, Regex("onOpenNavigation\\?\\.invoke\\(\\)").findAll(host).count())
        val layout = File("src/main/res/layout/layout_main.xml").readText()
        assertTrue(layout.contains("NavigationPopupHost"))
        assertFalse(layout.contains("com.google.android.material.navigation.NavigationView"))
        assertTrue(layout.contains("android:id=\"@+id/vpn_control_bar\""))
        assertFalse(layout.contains("android:id=\"@+id/fab\""))
        assertFalse(layout.contains("android:id=\"@+id/stats\""))
        val main = code("ui/MainActivity.kt")
        assertTrue(main.contains("binding.drawerLayout.onOpenNavigation = { showNavigationPopup() }"))
        assertTrue(code("ui/TopBarController.kt").contains("showNavigationPopup(anchor)"))
    }

    @Test fun routeReloadAndLifecycleCancellationArePreserved() {
        val main = code("ui/MainActivity.kt")
        val switch = main.substringAfter("fun switchRouteMode(targetMode: Int) {")
            .substringBefore("private fun retainedConfigurationFragment")
        val prompt = switch.substringAfter("else if (state.canStop)")
        assertFalse(prompt.substringBefore("setAction(").contains("DataStore.routeMode = targetMode"))
        assertFalse(prompt.substringBefore("setAction(").contains("reloadService("))
        assertTrue(prompt.contains("Snackbar.LENGTH_INDEFINITE"))
        assertTrue(prompt.contains("setAction(R.string.route_mode_restart)"))
        assertTrue(prompt.substringAfter("setAction(").contains("DataStore.routeMode = targetMode"))
        assertTrue(prompt.substringAfter("setAction(").contains("ReloadReason.RouteModeChanged"))
        val stop = main.substringAfter("override fun onStop() {").substringBefore("super.onStop()")
        assertTrue(stop.contains("cancelNavigationPopup()"))
        assertTrue(stop.contains("cancelBindingRetry()"))
        assertTrue(main.contains("override fun onSaveInstanceState(outState: Bundle) {\n        cancelNavigationPopup()"))
        assertTrue(main.contains("activeToolbarFragment()?.onBackPressed() == true"))
        val fl = code("widget/FlMenu.kt")
        assertTrue(fl.contains("if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M)"))
        assertFalse(fl.contains("context.getColor("))
        assertTrue(fl.contains("ContextCompat.getColor("))
    }
}
