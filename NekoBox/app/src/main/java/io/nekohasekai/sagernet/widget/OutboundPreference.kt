package io.nekohasekai.sagernet.widget

import android.content.Context
import android.util.AttributeSet
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.ProfileManager
import moe.matsuri.nb4a.ui.SimpleMenuPreference

class OutboundPreference
@JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null, defStyle: Int = R.attr.dropdownPreferenceStyle
) : SimpleMenuPreference(context, attrs, defStyle, 0) {

    init {
        setEntries(R.array.outbound_entry)
        setEntryValues(R.array.outbound_value)
    }

    // A profile is a second-level choice: selecting this row again opens the picker.
    override fun allowReselect(value: String): Boolean = key == io.nekohasekai.sagernet.Key.ROUTE_OUTBOUND && value == "3"

    fun refreshProfileSummary() = notifyChanged()

    override fun getSummary(): CharSequence? {
        if (value == "3") {
            val routeOutbound = DataStore.profileCacheStore.getLong(key + "Long") ?: 0
            if (routeOutbound > 0) {
                ProfileManager.getProfile(routeOutbound)?.let { ent ->
                    return io.nekohasekai.sagernet.ipinfo.AddressRedactor.beanTitle(
                        ent.requireBean(),
                        DataStore.hideNodeAddress,
                    )
                }
            }
        }
        return super.getSummary()
    }

}