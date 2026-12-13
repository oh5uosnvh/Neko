package io.nekohasekai.sagernet.ui

import android.Manifest.permission.POST_NOTIFICATIONS
import android.os.Build
import android.os.SystemClock
import android.view.Choreographer
import android.view.KeyEvent
import android.view.View
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.backup.BackupRepository
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.group.GroupDnsManagement
import io.nekohasekai.sagernet.group.GroupYamlSidebands
import io.nekohasekai.sagernet.group.RawUpdater
import io.nekohasekai.sagernet.widget.ConfigurationNodeList
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LocalMotionAcceptanceTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    @Test fun appendAllBackupsAndVisitEveryMainPageTwice() {
        val folder = fixtureDirectory("backups")
        val backups = folder.listFiles { file -> file.isFile && file.extension.equals("json", true) }
            .orEmpty().sortedBy { it.name }
        assertEquals(7, backups.size)
        assertTrue(SagerDatabase.proxyDao.getAllIds().isEmpty())
        val selection = BackupRepository.Selection(profiles = true, rules = true, settings = false)
        val appended = backups.map { file ->
            val plan = file.inputStream().use(BackupRepository::parse).let { BackupRepository.prepareRecovery(it, selection) }
            BackupRepository.append(plan).size
        }
        android.util.Log.i(TAG, "Appended groups per backup: $appended")
        assertTrue(appended.sum() > 0)
        val pages = listOf(
            R.id.nav_group to GroupFragment::class.java, R.id.nav_route to RouteFragment::class.java,
            R.id.nav_settings to SettingsFragment::class.java, R.id.nav_traffic to WebviewFragment::class.java,
            R.id.nav_tools to ToolsFragment::class.java, R.id.nav_logcat to LogcatFragment::class.java,
            R.id.nav_about to AboutFragment::class.java, R.id.nav_builtin_templates to BuiltInTemplatesFragment::class.java,
            R.id.nav_configuration to ConfigurationFragment::class.java,
        )
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            repeat(2) {
                for ((route, page) in pages) {
                    scenario.onActivity { host -> assertTrue(host.displayFragmentWithId(route)) }
                    await(scenario, page.simpleName) { host ->
                        host.supportFragmentManager.fragments.any { page.isInstance(it) && it.view?.isShown == true } &&
                            !host.pageSlideTransition.isRunning
                    }
                }
            }
        }
    }

    @Test fun importedYamlUrlTestKeepsScrollAndMenusResponsive() {
        val file = File(fixtureDirectory("yaml"), "__618.yaml")
        if (Build.VERSION.SDK_INT >= 33) {
            instrumentation.uiAutomation.grantRuntimePermission(instrumentation.targetContext.packageName, POST_NOTIFICATIONS)
        }
        assertTrue(file.isFile)
        assertTrue(SagerDatabase.proxyDao.getAllIds().isEmpty())
        val group = SagerDatabase.groupDao.createGroup(ProxyGroup(name = "YAML motion acceptance"))
        val ids = runBlocking(Dispatchers.IO) {
            val text = file.readText()
            val nodes = checkNotNull(RawUpdater.parseRaw(text, file.name))
            GroupDnsManagement.importProfiles(group, nodes, GroupYamlSidebands.read(text), text, file.name)
        }
        assertTrue(ids.size >= 20)
        DataStore.selectedGroup = group
        DataStore.hideFailedNodeCards = false
        DataStore.customNodeFilterEnabled = false
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var config: ConfigurationFragment
            lateinit var list: ConfigurationNodeList
            await(scenario, "imported cards") { host ->
                val page = host.supportFragmentManager.fragments.filterIsInstance<ConfigurationFragment>()
                    .firstOrNull { it.view?.isShown == true } ?: return@await false
                val cards = page.getCurrentGroupFragment()?.view?.findViewById<ConfigurationNodeList>(R.id.configuration_list)
                    ?: return@await false
                if (cards.adapter?.itemCount != ids.size || !cards.canScrollVertically(1)) return@await false
                config = page
                list = cards
                true
            }
            val frames = FrameGaps()
            try {
                scenario.onActivity {
                    frames.start()
                    val item = checkNotNull(config.toolbar.menu.findItem(R.id.action_url_test_all))
                    assertTrue(config.onMenuItemClick(item))
                    assertTrue(DataStore.runningTest)
                    list.fling(0, 12_000)
                }
                val menus = intArrayOf(R.id.compact_navigation_anchor, R.id.native_topbar_more,
                    R.id.native_topbar_add, R.id.native_topbar_groups)
                repeat(3) {
                    for (button in menus) {
                        scenario.onActivity {
                            assertTrue(DataStore.runningTest)
                            assertTrue(checkNotNull(config.requireView().findViewById<View>(button)).performClick())
                        }
                        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                        SystemClock.sleep(240)
                        scenario.onActivity { if (list.canScrollVertically(1)) list.fling(0, 12_000) }
                    }
                }
                await(scenario, "last node card") { !list.canScrollVertically(1) && list.canScrollVertically(-1) }
            } finally {
                scenario.onActivity { frames.stop() }
                android.util.Log.i(TAG, "YAML URL Test frame callbacks=${frames.count} maxGapMs=${frames.maxGapMs}")
            }
            assertTrue("Too few frame callbacks: ${frames.count}", frames.count >= 20)
            assertTrue("Main-thread frame gap: ${frames.maxGapMs} ms", frames.maxGapMs < 400L)
        }
    }

    private fun fixtureDirectory(name: String): File {
        assumeTrue(InstrumentationRegistry.getArguments().getString("nekoLocalAcceptance") == name)
        val context = instrumentation.targetContext
        check(context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0)
        return File(context.filesDir, "motion-acceptance/$name")
    }

    private fun await(scenario: ActivityScenario<MainActivity>, stage: String, ready: (MainActivity) -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 10_000
        do {
            var done = false
            scenario.onActivity { done = ready(it) }
            if (done) return
            SystemClock.sleep(16)
        } while (SystemClock.uptimeMillis() < deadline)
        throw AssertionError("Timed out waiting for $stage")
    }

    private class FrameGaps : Choreographer.FrameCallback {
        var count = 0
            private set
        var maxGapMs = 0L
            private set
        private var lastNs = 0L
        fun start() = Choreographer.getInstance().postFrameCallback(this)
        fun stop() = Choreographer.getInstance().removeFrameCallback(this)
        override fun doFrame(frameTimeNanos: Long) {
            if (lastNs != 0L) maxGapMs = maxOf(maxGapMs, (frameTimeNanos - lastNs) / 1_000_000L)
            count++
            lastNs = frameTimeNanos
            start()
        }
    }

    private companion object { const val TAG = "NekoMotionAcceptance" }
}
