package io.nekohasekai.sagernet.fmt.openvpn

import android.os.Bundle
import androidx.preference.EditTextPreference
import androidx.preference.PreferenceFragmentCompat
import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.preference.EditTextPreferenceModifiers
import io.nekohasekai.sagernet.ktx.applyDefaultValues
import io.nekohasekai.sagernet.ui.profile.ProfileSettingsActivity
import moe.matsuri.nb4a.proxy.PreferenceBinding
import moe.matsuri.nb4a.proxy.PreferenceBindingManager
import moe.matsuri.nb4a.proxy.Type

class OpenVPNSettingsActivity : ProfileSettingsActivity<OpenVPNBean>() {
    private val pbm=PreferenceBindingManager(); private val fields=listOf("name","serverAddress","serverPort","mode","network","username","password","address","certificate","tlsServerName","tlsInsecure","mtu","advancedJson").map { pbm.add(PreferenceBinding(if (it=="serverPort"||it=="mtu") Type.TextToInt else if (it=="tlsInsecure") Type.Bool else Type.Text,it)) }
    override fun createEntity()=OpenVPNBean().applyDefaultValues()
    override fun OpenVPNBean.init()=pbm.writeToCacheAll(this)
    override fun OpenVPNBean.serialize(){pbm.fromCacheAll(this);initializeDefaultValues()}
    override fun PreferenceFragmentCompat.createPreferences(savedInstanceState: Bundle?,rootKey:String?){setPreferencesFromResource(R.xml.openvpn_preferences,rootKey);pbm.setPreferenceFragment(this);findPreference<EditTextPreference>(Key.SERVER_PORT)?.setOnBindEditTextListener(EditTextPreferenceModifiers.Port)}
}
