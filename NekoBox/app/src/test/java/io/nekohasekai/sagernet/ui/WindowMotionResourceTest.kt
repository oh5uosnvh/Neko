package io.nekohasekai.sagernet.ui

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

class WindowMotionResourceTest {
    private val main = File("src/main")
    private val res = File(main, "res")
    private val android = "http://schemas.android.com/apk/res/android"
    private val animationStyle = "android:windowAnimationStyle"

    private fun xml(file: File): Element = DocumentBuilderFactory.newInstance()
        .apply { isNamespaceAware = true }.newDocumentBuilder().parse(file).documentElement

    private fun Element.children(): List<Element> = childNodes.let { nodes ->
        (0 until nodes.length).mapNotNull { nodes.item(it) as? Element }
    }

    private fun Element.items() = children().associate { it.getAttribute("name") to it.textContent.trim() }
    private fun Element.androidAttr(name: String) = getAttributeNS(android, name)

    private fun stylesIn(dir: File) = dir.listFiles().orEmpty().filter { it.extension == "xml" }
        .flatMap { xml(it).children().filter { element -> element.tagName == "style" } }

    private val styles by lazy { stylesIn(File(res, "values")).associateBy { it.getAttribute("name") } }
    private fun motion(style: String, item: String): Element {
        val ref = styles.getValue(style).items().getValue("android:$item")
        assertTrue(ref, ref.startsWith("@anim/"))
        return xml(File(res, ref.removePrefix("@") + ".xml"))
    }

    @Test fun activityHandoffsKeepBothWindowsOpaqueAndInheritTaskMotion() {
        val name = "Animation.UiUnified.Activity"
        val style = styles.getValue(name)
        assertEquals("@android:style/Animation.Activity", style.getAttribute("parent"))
        val phases = setOf("activityOpenEnterAnimation", "activityOpenExitAnimation",
            "activityCloseEnterAnimation", "activityCloseExitAnimation")
        assertEquals(phases.map { "android:$it" }.toSet(), style.items().keys)
        for (phase in phases) {
            val anim = motion(name, phase)
            assertEquals(phase, "alpha", anim.tagName)
            assertEquals("0", anim.androidAttr("duration"))
            assertEquals(1f, anim.androidAttr("fromAlpha").toFloat(), 0f)
            assertEquals(1f, anim.androidAttr("toAlpha").toFloat(), 0f)
            assertTrue(anim.children().isEmpty())
        }
    }

    @Test fun onlyInWindowContentGrowsAndFadesOverTheCanvas() {
        val anim = xml(File(res, "anim/ui_page_content_enter.xml"))
        assertEquals("set", anim.tagName)
        assertEquals("false", anim.androidAttr("fillAfter"))
        assertEquals("false", anim.androidAttr("shareInterpolator"))
        val parts = anim.children()
        assertEquals(listOf("alpha", "scale"), parts.map { it.tagName }.sorted())
        parts.forEach {
            assertEquals("375", it.androidAttr("duration"))
            assertEquals("", it.androidAttr("startOffset"))
        }
        val alpha = parts.single { it.tagName == "alpha" }
        assertEquals("@interpolator/ui_page_enter_progress", alpha.androidAttr("interpolator"))
        assertEquals(.65f, alpha.androidAttr("fromAlpha").toFloat(), 0f)
        assertEquals(1f, alpha.androidAttr("toAlpha").toFloat(), 0f)
        val scale = parts.single { it.tagName == "scale" }
        assertEquals("@android:interpolator/fast_out_slow_in", scale.androidAttr("interpolator"))
        for (axis in listOf("X", "Y")) {
            assertEquals("50%", scale.androidAttr("pivot$axis"))
            assertEquals(.982f, scale.androidAttr("from${axis}Scale").toFloat(), 0f)
            assertEquals(1f, scale.androidAttr("to${axis}Scale").toFloat(), 0f)
        }
    }

    @Test fun preferenceInputsAndChoicesGrowInAndShrinkOutWithoutChangingOtherWindows() {
        for (enter in listOf(true, false)) {
            val event = if (enter) "Enter" else "Exit"
            val parts = motion("Animation.UiUnified.Preference", "window${event}Animation").children()
            val alpha = parts.single { it.tagName == "alpha" }
            val scale = parts.single { it.tagName == "scale" }
            for (endpoint in listOf("from", "to")) {
                val visible = (endpoint == "to") == enter
                assertEquals(if (visible) 1f else 0f, alpha.androidAttr("${endpoint}Alpha").toFloat(), 0f)
                for (axis in listOf("X", "Y")) assertEquals(if (visible) 1f else .982f,
                    scale.androidAttr("${endpoint}${axis}Scale").toFloat(), 0f)
            }
        }
    }

    @Test fun startingAndRuntimeFullScreenThemesUseTheSameCanvasUnderBothSystemBars() {
        for (name in listOf("Theme.Start", "Theme.SagerNet")) {
            val items = styles.getValue(name).items()
            for (key in listOf("windowBackground", "statusBarColor", "navigationBarColor")) {
                assertEquals("$name $key", "@color/surge_canvas", items["android:$key"])
            }
        }
        for (dir in listOf("values", "values-night")) {
            val colors = listOf("colors.xml", "pre26_card_colors.xml").flatMap {
                xml(File(res, "$dir/$it")).children()
            }.associate { it.getAttribute("name") to it.textContent.trim() }
            val canvasRef = colors.getValue("surge_canvas")
            assertTrue(canvasRef, canvasRef.startsWith("@color/"))
            val canvas = colors.getValue(canvasRef.removePrefix("@color/"))
            assertTrue("$dir $canvas", Regex("#(?:[0-9A-Fa-f]{6}|[fF]{2}[0-9A-Fa-f]{6})").matches(canvas))
        }
    }

    @Test fun runtimeActivityThemesAndEditorWindowsUseTheCorrectStyleWithoutQualifierOverrides() {
        val activity = "@style/Animation.UiUnified.Activity"
        val expected = mapOf(
            "Theme.Start" to activity,
            "Theme.SagerNet" to activity,
            "Theme.SagerNet.Dialog" to "@style/Animation.UiUnified.DialogActivity",
            "ThemeOverlay.NekoPro.BottomChoiceSheet" to "@style/Animation.NekoPro.BottomSheet",
            "ThemeOverlay.NekoPro.LargeEditorSheet" to "@style/Animation.UiUnified.LargeEditor",
            "ThemeOverlay.MaterialComponents.MaterialAlertDialog.SagerNet" to "@style/Animation.UiUnified.Dialog",
        )
        for ((name, animation) in expected) assertEquals(name, animation, styles.getValue(name).items()[animationStyle])
        for ((name, style) in styles.filterKeys { it.startsWith("Theme.SagerNet.") && it !in expected }) {
            assertEquals(name, null, style.items()[animationStyle])
            assertTrue(name, !style.hasAttribute("parent")) // Inherits the dotted preset/custom theme family.
        }
        val checked = expected.keys + styles.keys.filter { it.startsWith("Theme.SagerNet.") || it.startsWith("Animation.UiUnified.") } +
            setOf("Theme.Start", "Animation.NekoPro.BottomSheet")
        for (dir in res.listFiles().orEmpty().filter { it.isDirectory && it.name.startsWith("values-") }) {
            assertTrue(dir.name, stylesIn(dir).none { it.getAttribute("name") in checked })
        }
    }

    @Test fun largeEditorKeepsChoiceWindowChromeButUsesTheFlClashSlide() {
        val choice = "ThemeOverlay.NekoPro.BottomChoiceSheet"
        val editor = styles.getValue("ThemeOverlay.NekoPro.LargeEditorSheet")
        assertEquals(choice, editor.getAttribute("parent"))
        assertEquals(setOf(animationStyle), editor.items().keys)
        val src = File(main, "java/io/nekohasekai/sagernet/ui/LargeEditorSheet.kt").readText()
        assertTrue(src.substringBefore("internal class BottomChoiceSheet").contains("R.style.ThemeOverlay_NekoPro_BottomChoiceSheet"))
        assertTrue(src.substringAfter("internal class LargeEditorSheet").contains("theme = R.style.ThemeOverlay_NekoPro_LargeEditorSheet"))
        val slide = mapOf("Enter" to ("100%p" to "0"), "Exit" to ("0" to "100%p"))
        val curves = mapOf("Enter" to listOf(0.215, 0.61, 0.355, 1.0), "Exit" to listOf(0.645, 0.0, 0.785, 0.39))
        for ((event, endpoints) in slide) {
            val anim = motion("Animation.UiUnified.LargeEditor", "window${event}Animation")
            assertEquals("translate", anim.tagName)
            assertTrue(anim.children().isEmpty())
            assertEquals("300", anim.androidAttr("duration"))
            assertEquals(endpoints, anim.androidAttr("fromYDelta") to anim.androidAttr("toYDelta"))
            val curveRef = anim.androidAttr("interpolator")
            assertTrue(curveRef.startsWith("@interpolator/"))
            val curve = xml(File(res, curveRef.removePrefix("@") + ".xml"))
            assertEquals("pathInterpolator", curve.tagName)
            assertEquals(curves.getValue(event), listOf("X1", "Y1", "X2", "Y2").map {
                curve.androidAttr("control$it").toDouble()
            })
        }
        val originalChoice = mapOf("Enter" to (240 to ("100%p" to "0")), "Exit" to (160 to ("0" to "100%p")))
        for ((event, spec) in originalChoice) {
            val anim = motion("Animation.NekoPro.BottomSheet", "window${event}Animation")
            assertEquals("translate", anim.tagName)
            assertEquals(spec.first, anim.androidAttr("duration").toInt())
            assertEquals(spec.second, anim.androidAttr("fromYDelta") to anim.androidAttr("toYDelta"))
        }
    }
}
