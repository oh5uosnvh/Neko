package moe.matsuri.nb4a.proxy.xhttp

import androidx.preference.PreferenceDataStore
import io.nekohasekai.sagernet.fmt.trojan.TrojanBean
import moe.matsuri.nb4a.proxy.PreferenceBinding
import moe.matsuri.nb4a.proxy.Type
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class NativeFormBindingsTest {
    private class Cache : PreferenceDataStore() {
        val values = mutableMapOf<String, String?>()
        override fun putString(key: String, value: String?) { values[key] = value }
        override fun getString(key: String, defValue: String?): String? = values[key] ?: defValue
    }
    private fun source(path: String): File = sequenceOf(File("src/main/$path"), File("app/src/main/$path"))
        .first { it.isFile }

    @Test fun nativeFormLoadsSavesReopensEveryVisibleField() {
        val bean = XhttpBean().apply {
            serverAddress = "gateway.example"; serverPort = 9443
            password = "fixture-key"; sess = "aa".repeat(68); auth = "01020304"
            uuid = "fixture-decoy"; landingServer = "landing.example"; landingPort = 8443
            initializeDefaultValues()
        }
        val cache = Cache()
        val bindings = xhttpPreferenceBindings(cache)
        bindings.writeToCacheAll(bean)
        assertEquals(bean.password, cache.values["password"])
        assertEquals("9443", cache.values["serverPort"])
        cache.putString("password", "edited-key"); cache.putString("serverPort", "7443")
        cache.putString("sess", ""); cache.putString("auth", "")
        bindings.fromCacheAll(bean)
        val reopened = bean.clone()
        val nextCache = Cache()
        xhttpPreferenceBindings(nextCache).writeToCacheAll(reopened)
        assertEquals(cache.values, nextCache.values)
        assertEquals("edited-key", reopened.password); assertEquals(7443, reopened.serverPort)
        val xml = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            .newDocumentBuilder().parse(source("res/xml/xhttp_preferences.xml"))
        val fields = xml.getElementsByTagName("EditTextPreference")
        val appNamespace = "http://schemas.android.com/apk/res-auto"
        val elements = (0 until fields.length).map { fields.item(it) as org.w3c.dom.Element }
        val keys = elements.map { it.getAttributeNS(appNamespace, "key") }
        assertEquals(bindings.items.map { it.cacheName }.toSet(), keys.toSet())
        assertEquals(listOf("name", "serverAddress", "serverPort", "password", "sess", "auth",
            "uuid", "paddingLen", "landingServer", "landingPort"), keys)
        assertTrue(elements.all { it.hasAttributeNS(appNamespace, "icon") })
        assertTrue(elements.last().parentNode === elements[elements.lastIndex - 1].parentNode)
        assertTrue(elements.takeLast(2).all { it.getAttributeNS(appNamespace, "selectable") == "false" })
        for (key in listOf("password", "sess", "auth")) {
            assertEquals("true", elements[keys.indexOf(key)].getAttributeNS(appNamespace, "useSimpleSummaryProvider"))
        }
    }

    @Test fun mpwBindingActuallyLoadsSavesAndSurvivesKryoReopen() {
        val bean = TrojanBean().apply { password = "fixture#fastup"; mpw = "original"; initializeDefaultValues() }
        val cache = Cache()
        val binding = PreferenceBinding(Type.Text, "mpw", bean = bean, cacheOverride = cache)
        binding.writeToCache(); assertEquals("original", cache.values["mpw"])
        cache.putString("mpw", "edited+/#")
        binding.fromCache()
        val reopened = bean.clone()
        binding.bean = reopened; binding.writeToCache()
        assertEquals("edited+/#", reopened.mpw); assertEquals("edited+/#", cache.values["mpw"])
        val activity = source("java/io/nekohasekai/sagernet/ui/profile/StandardV2RaySettingsActivity.kt").readText()
        assertTrue(activity.contains("private val mpw = pbm.add(PreferenceBinding(Type.Text, \"mpw\"))"))
        assertTrue(activity.contains("mpw.disable = bean !is TrojanBean"))
        val xml = source("res/xml/standard_v2ray_preferences.xml").readText()
        assertTrue(xml.contains("app:key=\"mpw\"")); assertFalse(xml.contains("app:key=\"npw\""))
    }
}
