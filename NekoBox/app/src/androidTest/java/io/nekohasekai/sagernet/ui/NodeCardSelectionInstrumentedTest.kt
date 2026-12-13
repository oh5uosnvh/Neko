package io.nekohasekai.sagernet.ui

import android.os.SystemClock
import android.view.View
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.android.material.card.MaterialCardView
import io.nekohasekai.sagernet.GroupOrder
import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.bg.BaseService.State
import io.nekohasekai.sagernet.database.*
import io.nekohasekai.sagernet.ktx.applyDefaultValues
import moe.matsuri.nb4a.proxy.config.ConfigBean
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NodeCardSelectionInstrumentedTest {
    @Test fun switchAndStopRefreshVisibleAndRecycledCards() {
        val store = DataStore.configurationStore
        val saved = listOf(Key.PROFILE_GROUP, Key.PROFILE_ID, Key.PROFILE_CURRENT).associateWith(store::getLong)
        val oldState = DataStore.serviceState
        val groups = SagerDatabase.groupDao
        val dao = SagerDatabase.proxyDao
        val group = groups.createGroup(ProxyGroup(name = "Card selection fixture", order = GroupOrder.ORIGIN,
            userOrder = groups.nextOrder() ?: 1L))
        try {
            val ids = dao.insertAndGetIds((1..60).map { i -> ProxyEntity(groupId = group, userOrder = i.toLong()).apply {
                putBean(ConfigBean().applyDefaultValues().apply { name = "Hong Kong $i" })
            } })
            DataStore.selectedGroup = group
            DataStore.selectedProxy = ids[0]
            DataStore.currentProfile = ids[0]
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var list: RecyclerView
                fun card(id: Long) = list.findViewHolderForItemId(id)?.itemView as? MaterialCardView
                fun check(id: Long, selected: Boolean, edit: Boolean, delete: Boolean) {
                    val row = checkNotNull(card(id))
                    assertEquals(selected, row.strokeWidth > 0)
                    assertEquals(edit, row.findViewById<View>(R.id.edit).isEnabled)
                    assertEquals(delete, row.findViewById<View>(R.id.remove).isEnabled)
                }
                await(scenario) { host ->
                    val page = host.supportFragmentManager.fragments.filterIsInstance<ConfigurationFragment>()
                        .singleOrNull()?.getCurrentGroupFragment() ?: return@await false
                    list = page.view?.findViewById<RecyclerView>(R.id.configuration_list) ?: return@await false
                    card(ids[0])?.visibility == View.VISIBLE && card(ids[1])?.visibility == View.VISIBLE
                }
                scenario.onActivity { host ->
                    host.stateChanged(State.Connecting, null, null)
                    check(ids[0], true, false, false)
                    // The tap changes the selection before the selector acknowledges the new outbound.
                    DataStore.selectedProxy = ids[1]
                    check(ids[0], false, false, false)
                    check(ids[1], true, true, false)
                    DataStore.currentProfile = ids[1] // committed by :bg before the real callback
                    host.cbSelectorUpdate(ids[1])
                    check(ids[0], false, true, true)
                    check(ids[1], true, false, false)
                    list.setItemViewCacheSize(0)
                    list.scrollToPosition(ids.lastIndex)
                }
                await(scenario) { card(ids[1]) == null && card(ids.last())?.visibility == View.VISIBLE }
                scenario.onActivity { host ->
                    check(ids.last(), false, true, true)
                    host.stateChanged(State.Stopping, null, null)
                    list.scrollToPosition(0)
                }
                await(scenario) { card(ids[0])?.visibility == View.VISIBLE && card(ids[1])?.visibility == View.VISIBLE }
                scenario.onActivity { host ->
                    check(ids[0], false, true, true)
                    check(ids[1], true, false, false)
                    host.stateChanged(State.Stopped, null, null)
                    check(ids[1], true, true, false)
                }
            }
        } finally {
            DataStore.serviceState = oldState
            saved.forEach { (key, value) -> store.putLong(key, value) }
            SagerDatabase.instance.runInTransaction { dao.deleteByGroup(group); groups.deleteById(group); Unit }
        }
    }

    private fun await(scenario: ActivityScenario<MainActivity>, ready: (MainActivity) -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 10_000
        do {
            var done = false
            scenario.onActivity { done = ready(it) }
            if (done) return
            SystemClock.sleep(16)
        } while (SystemClock.uptimeMillis() < deadline)
        fail("Timed out waiting for bound fixture cards")
    }
}
