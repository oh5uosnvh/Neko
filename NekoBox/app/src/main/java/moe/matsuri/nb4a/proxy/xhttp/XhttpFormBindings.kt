package moe.matsuri.nb4a.proxy.xhttp

import androidx.preference.PreferenceDataStore
import moe.matsuri.nb4a.proxy.PreferenceBinding
import moe.matsuri.nb4a.proxy.PreferenceBindingManager
import moe.matsuri.nb4a.proxy.Type

/** Single field list shared by the native form and its load/save regression test. */
internal fun xhttpPreferenceBindings(cache: PreferenceDataStore? = null) = PreferenceBindingManager().apply {
    for (key in listOf("name", "serverAddress", "password", "sess", "auth", "uuid", "paddingLen", "landingServer"))
        add(PreferenceBinding(Type.Text, key, cacheOverride = cache))
    for (key in listOf("serverPort", "landingPort"))
        add(PreferenceBinding(Type.TextToInt, key, cacheOverride = cache))
}
