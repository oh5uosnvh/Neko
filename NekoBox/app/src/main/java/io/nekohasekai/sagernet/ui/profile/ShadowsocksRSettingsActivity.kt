package io.nekohasekai.sagernet.ui.profile

import android.os.Bundle
import androidx.preference.EditTextPreference
import androidx.preference.PreferenceFragmentCompat
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.preference.EditTextPreferenceModifiers
import io.nekohasekai.sagernet.fmt.shadowsocksr.ShadowsocksRBean
import moe.matsuri.nb4a.proxy.PreferenceBinding
import moe.matsuri.nb4a.proxy.PreferenceBindingManager
import moe.matsuri.nb4a.proxy.Type

class ShadowsocksRSettingsActivity : ProfileSettingsActivity<ShadowsocksRBean>() {
    override fun createEntity() = ShadowsocksRBean()

    private val bindings = PreferenceBindingManager()
    init {
        listOf("name", "serverAddress", "method", "password", "protocol", "protocolParam", "obfs", "obfsParam", "network")
            .forEach { bindings.add(PreferenceBinding(Type.Text, it)) }
        bindings.add(PreferenceBinding(Type.TextToInt, "serverPort"))
    }

    override fun ShadowsocksRBean.init() = bindings.writeToCacheAll(this)

    override fun ShadowsocksRBean.serialize() = bindings.fromCacheAll(this)

    override fun PreferenceFragmentCompat.createPreferences(savedInstanceState: Bundle?, rootKey: String?) {
        addPreferencesFromResource(R.xml.shadowsocksr_preferences)
        bindings.setPreferenceFragment(this)
        findPreference<EditTextPreference>("serverPort")!!.setOnBindEditTextListener(EditTextPreferenceModifiers.Port)
        findPreference<EditTextPreference>("password")!!.summaryProvider = PasswordSummaryProvider
    }
}
