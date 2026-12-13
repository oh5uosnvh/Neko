package io.nekohasekai.sagernet.ui

import android.Manifest.permission.POST_NOTIFICATIONS
import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.SystemClock
import android.view.View
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.fmt.socks.SOCKSBean
import io.nekohasekai.sagernet.ktx.applyDefaultValues
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GroupCardClipboardExportInstrumentedTest {
    @Test fun tappingClipboardOn226NodeGroupRequestsAPlainTextDocument() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        if (Build.VERSION.SDK_INT >= 33) {
            instrumentation.uiAutomation.grantRuntimePermission(instrumentation.targetContext.packageName, POST_NOTIFICATIONS)
        }
        val groups = SagerDatabase.groupDao
        val profiles = SagerDatabase.proxyDao
        val name = "Group export ${SystemClock.elapsedRealtimeNanos()}"
        val groupId = groups.createGroup(ProxyGroup(name = name, userOrder = groups.nextOrder() ?: 1L))
        val filter = IntentFilter(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            addDataType("text/plain")
        }
        // Intercept at the Android activity boundary; never write an external document.
        val chooser = instrumentation.addMonitor(filter, Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null), true)
        try {
            profiles.insert(List(226) { index ->
                ProxyEntity(groupId = groupId, userOrder = index + 1L).putBean(SOCKSBean().applyDefaultValues().apply {
                    this.name = "fixture $index"
                    serverAddress = "192.0.2.5"
                    serverPort = 1080
                })
            })
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { it.displayFragmentWithId(R.id.nav_group) }
                lateinit var holder: GroupFragment.GroupHolder
                var positioned = false
                await(scenario, "226-node group card") { host ->
                    val page = host.supportFragmentManager.fragments.filterIsInstance<GroupFragment>().singleOrNull()
                        ?: return@await false
                    val list = page.view?.findViewById<RecyclerView>(R.id.group_list) ?: return@await false
                    if (host.pageSlideTransition.isRunning || list.hasPendingAdapterUpdates() || list.isLayoutRequested) return@await false
                    val adapter = list.adapter ?: return@await false
                    val row = list.findViewHolderForItemId(groupId) as? GroupFragment.GroupHolder
                    if (row == null && !positioned) {
                        val position = (0 until adapter.itemCount).firstOrNull { adapter.getItemId(it) == groupId }
                            ?: return@await false
                        (list.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(position, 0)
                        positioned = true
                    }
                    val card = row ?: return@await false
                    val button = card.itemView.findViewById<View>(R.id.options) ?: return@await false
                    if (!button.isShown || !button.isClickable) return@await false
                    holder = card
                    assertTrue(button.performClick())
                    true
                }
                await(scenario, "Export submenu") {
                    val popup = holder.optionsPopup ?: return@await false
                    val entry = popup.visibleMenu.findViewById<View>(R.id.action_export) ?: return@await false
                    if (popup.isTransitioning || popup.visibleMenu.alpha < 1f) return@await false
                    assertTrue(entry.performClick())
                    true
                }
                await(scenario, "Clipboard command") {
                    val popup = holder.optionsPopup ?: return@await false
                    val entry = popup.visibleMenu.findViewById<View>(R.id.action_export_clipboard) ?: return@await false
                    if (popup.isTransitioning) return@await false
                    assertTrue(entry.performClick())
                    true
                }
                await(scenario, "TXT chooser request") { chooser.hits > 0 }
                assertEquals(1, chooser.hits)
            }
        } finally {
            instrumentation.removeMonitor(chooser)
            profiles.deleteByGroup(groupId)
            groups.deleteById(groupId)
        }
    }

    private fun await(scenario: ActivityScenario<MainActivity>, step: String, check: (MainActivity) -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 10_000L
        do {
            var ready = false
            scenario.onActivity { ready = check(it) }
            if (ready) return
            SystemClock.sleep(25)
        } while (SystemClock.uptimeMillis() < deadline)
        throw AssertionError("Timed out waiting for $step")
    }
}
