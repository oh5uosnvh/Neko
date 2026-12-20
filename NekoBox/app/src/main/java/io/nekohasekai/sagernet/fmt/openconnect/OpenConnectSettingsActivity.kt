package io.nekohasekai.sagernet.fmt.openconnect

import android.os.Bundle
import androidx.preference.PreferenceFragmentCompat
import io.nekohasekai.sagernet.ktx.applyDefaultValues
import io.nekohasekai.sagernet.ui.profile.ProfileSettingsActivity
import moe.matsuri.nb4a.proxy.PreferenceBinding
import moe.matsuri.nb4a.proxy.PreferenceBindingManager
import moe.matsuri.nb4a.proxy.Type

class OpenConnectSettingsActivity : ProfileSettingsActivity<OpenConnectBean>() {
 private val pbm=PreferenceBindingManager(); private val fields=listOf("name","serverAddress","serverPort","flavor","username","password","tokenMode","tokenSecret","tlsServerName","tlsInsecure","noUdp","mtu","advancedJson").map { pbm.add(PreferenceBinding(if(it=="serverPort"||it=="mtu")Type.TextToInt else if(it=="tlsInsecure"||it=="noUdp")Type.Bool else Type.Text,it)) }
 override fun createEntity()=OpenConnectBean().applyDefaultValues(); override fun OpenConnectBean.init()=pbm.writeToCacheAll(this); override fun OpenConnectBean.serialize(){pbm.fromCacheAll(this);initializeDefaultValues()}
 override fun PreferenceFragmentCompat.createPreferences(savedInstanceState:Bundle?,rootKey:String?){setPreferencesFromResource(R.xml.openconnect_preferences,rootKey);pbm.setPreferenceFragment(this)}
}
