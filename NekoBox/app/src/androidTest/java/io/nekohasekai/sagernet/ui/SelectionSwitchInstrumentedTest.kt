package io.nekohasekai.sagernet.ui

import android.Manifest.permission.POST_NOTIFICATIONS
import android.app.Activity
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.View
import android.view.ViewTreeObserver
import android.widget.CompoundButton
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.nekohasekai.sagernet.BuildConfig
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.RuleEntity
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.databinding.LayoutAppsItemBinding
import io.nekohasekai.sagernet.utils.PackageCache
import io.nekohasekai.sagernet.widget.ReferenceSwitch
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SelectionSwitchInstrumentedTest {
    @Test fun perAppProxyRowAnimatesAndRebindsWithoutChangingSelection() {
        val original = DataStore.individual
        val proxyApps = DataStore.proxyApps
        try {
            DataStore.individual = ""
            checkApps(AppManagerActivity::class.java) { DataStore.individual }
        } finally {
            DataStore.individual = original
            DataStore.proxyApps = proxyApps
        }
    }

    @Test fun routePackageRowAnimatesAndRebindsWithoutChangingSelection() {
        val original = DataStore.routePackages
        try {
            DataStore.routePackages = ""
            checkApps(AppListActivity::class.java) { DataStore.routePackages }
        } finally {
            DataStore.routePackages = original
        }
    }

    private fun <A : Activity> checkApps(activity: Class<A>, stored: () -> String) = withMotion {
        ActivityScenario.launch(activity).use { scenario ->
            scenario.onActivity { it.findViewById<CompoundButton>(R.id.show_system_apps).isChecked = true }
            lateinit var list: RecyclerView
            lateinit var holder: RecyclerView.ViewHolder
            lateinit var row: LayoutAppsItemBinding
            lateinit var selected: Set<String>
            val midFrame = CountDownLatch(1)
            awaitUi(scenario, "attached and populated app list") { host ->
                list = host.findViewById(R.id.list)
                holder = list.findViewHolderForAdapterPosition(0) ?: return@awaitUi false
                if (!list.isShown || !holder.itemView.isLaidOut || list.hasPendingAdapterUpdates() ||
                    (list.adapter?.itemCount ?: 0) < 2) return@awaitUi false
                row = LayoutAppsItemBinding.bind(holder.itemView)
                val toggle = row.root.findViewById<ReferenceSwitch>(R.id.itemcheck)
                assertSettled(toggle, false)
                assertTrue(row.root.isCheckable && row.root.isClickable)
                assertFalse(toggle.isClickable || toggle.isFocusable)
                assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, toggle.importantForAccessibility)
                selected = packagesFor(row)
                assertTrue(row.root.performClick())
                assertTrue(row.root.isChecked && toggle.isChecked)
                assertEquals(selected, stored().lines().toSet())
                // Observe an actual draw traversal, including the adapter's UID selection payload.
                toggle.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
                    override fun onPreDraw(): Boolean {
                        if (toggle.thumbFraction > 0f && toggle.thumbFraction < 1f &&
                            toggle.trackFraction > 0f && toggle.trackFraction < 1f) {
                            toggle.viewTreeObserver.removeOnPreDrawListener(this)
                            midFrame.countDown()
                        }
                        return true
                    }
                })
                true
            }
            assertTrue("No intermediate thumb and track frame after row tap", midFrame.await(5, TimeUnit.SECONDS))
            awaitUi(scenario, "selection payload and motion finished") {
                !list.hasPendingAdapterUpdates() && !row.itemcheck.isAnimating
            }
            scenario.onActivity {
                assertSettled(row.itemcheck, true)
                // Bind another package to this very holder, attached and laid out. Detaching it
                // first would let onDetachedFromWindow hide a missing owner key in the adapter.
                @Suppress("UNCHECKED_CAST")
                val adapter = list.adapter as RecyclerView.Adapter<RecyclerView.ViewHolder>
                val other = (1 until adapter.itemCount).first { position ->
                    adapter.onBindViewHolder(holder, position)
                    row.desc.text.toString().substringBeforeLast(" (") !in selected
                }
                assertSettled(row.itemcheck, false)
                assertFalse(row.root.isChecked)
                assertEquals("Binding must not persist a selection", selected, stored().lines().toSet())
                val otherPackages = packagesFor(row)
                assertTrue(row.root.performClick())
                assertEquals(selected + otherPackages, stored().lines().toSet())
                // Recycle during that click's animation. A is checked too, but must not inherit
                // B's partly completed visual transition just because both booleans agree.
                adapter.onBindViewHolder(holder, 0)
                assertSettled(row.itemcheck, true)
                assertTrue(row.root.isChecked)
                assertTrue(row.root.performClick())
                assertEquals("Only B's UID remains selected (position $other)", otherPackages, stored().lines().toSet())
            }
        }
    }

    private fun packagesFor(row: LayoutAppsItemBinding): Set<String> {
        val name = row.desc.text.toString().substringBeforeLast(" (")
        val packages = PackageCache.installedPackages
        val uid = requireNotNull(packages.getValue(name).applicationInfo).uid
        return packages.filter { (pkg, info) -> pkg != BuildConfig.APPLICATION_ID && info.applicationInfo?.uid == uid }.keys
    }

    @Test fun recycledRouteSwitchBindsSilentlyThenWritesOnlyTheBoundRule() {
        val rules = SagerDatabase.rulesDao
        val before = RuleEntity(name = "Switch fixture A", enabled = false, userOrder = -2)
        val after = RuleEntity(name = "Switch fixture B", enabled = true, userOrder = -1)
        before.id = rules.createRule(before)
        try {
            after.id = rules.createRule(after)
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            if (Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.grantRuntimePermission(
                instrumentation.targetContext.packageName, POST_NOTIFICATIONS)
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { it.displayFragmentWithId(R.id.nav_route) }
                awaitUi(scenario, "bound route fixture") { host ->
                    val list = host.findViewById<RecyclerView>(R.id.route_list) ?: return@awaitUi false
                    val adapter = list.adapter ?: return@awaitUi false
                    val position = (1 until adapter.itemCount).firstOrNull { adapter.getItemId(it) == before.id }
                        ?: return@awaitUi false
                    val holder = list.findViewHolderForAdapterPosition(position) as? RouteFragment.RuleAdapter.RuleHolder
                    if (holder == null) { list.scrollToPosition(position); return@awaitUi false }
                    if (!holder.itemView.isLaidOut || host.pageSlideTransition.isRunning) return@awaitUi false
                    val toggle = holder.itemView.findViewById<ReferenceSwitch>(R.id.enable)
                    assertSettled(toggle, false)
                    var bindEvents = 0
                    toggle.setOnCheckedChangeListener { _, _ -> bindEvents++ }
                    holder.bind(after)
                    assertEquals("Previous listener ran during bind", 0, bindEvents)
                    assertSettled(toggle, true)
                    assertEquals(after.name, toggle.contentDescription)
                    assertTrue("Bound route switch accepts clicks", toggle.isEnabled && toggle.isClickable)
                    toggle.performClick() // CompoundButton toggles before dispatching an optional OnClickListener.
                    assertFalse(after.enabled)
                    assertFalse(toggle.isChecked)
                    true
                }
                await("B disabled in database") { rules.getById(after.id)?.enabled == false }
                assertEquals(false, rules.getById(before.id)?.enabled)
            }
        } finally {
            if (after.id != 0L) rules.deleteById(after.id)
            rules.deleteById(before.id)
        }
    }

    private fun assertSettled(toggle: ReferenceSwitch, checked: Boolean) {
        assertEquals(checked, toggle.isChecked)
        assertFalse("Recycled row is still animating", toggle.isAnimating)
        val end = if (checked) 1f else 0f
        assertEquals(end, toggle.thumbFraction, 0f)
        assertEquals(end, toggle.trackFraction, 0f)
    }

    private fun <A : Activity> awaitUi(scenario: ActivityScenario<A>, label: String, ready: (A) -> Boolean) =
        await(label) {
            var done = false
            scenario.onActivity { done = ready(it) }
            done
        }

    private fun await(label: String, ready: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + 12_000
        while (!ready()) {
            if (SystemClock.uptimeMillis() >= end) fail("Timed out: $label")
            SystemClock.sleep(24)
        }
    }

    private fun withMotion(block: () -> Unit) {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        fun settings(command: String) = ParcelFileDescriptor.AutoCloseInputStream(
            automation.executeShellCommand("settings $command")).bufferedReader().use { it.readText().trim() }
        val key = "global animator_duration_scale"
        val previous = settings("get $key")
        try {
            settings("put $key 1.0")
            block()
        } finally {
            settings(if (previous == "null") "delete $key" else "put $key $previous")
        }
    }
}
