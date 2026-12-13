package io.nekohasekai.sagernet.ui

import android.os.Bundle
import android.view.View
import androidx.core.content.ContextCompat
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceScreen
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.widget.SettingsCardAdapter

/** Shared presentation for Settings and all preference-based editors. */
abstract class Pre26PreferenceFragment : PreferenceFragmentCompat() {
    override fun onCreateAdapter(preferenceScreen: PreferenceScreen) =
        SettingsCardAdapter(preferenceScreen)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        (activity as? ThemedActivity)?.let(ConfigurationEditorMotion::contentReady)
        setDivider(null)
        setDividerHeight(0)
        listView.apply {
            isVerticalScrollBarEnabled = false
            setBackgroundColor(ContextCompat.getColor(context, R.color.pre26_card_canvas))
        }
    }
}
