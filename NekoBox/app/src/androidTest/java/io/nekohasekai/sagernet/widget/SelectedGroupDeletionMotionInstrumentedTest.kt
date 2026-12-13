package io.nekohasekai.sagernet.widget

import android.Manifest.permission.POST_NOTIFICATIONS
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Build
import android.os.SystemClock
import android.view.View
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.material.tabs.TabLayout
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.groupAfterRemoval
import io.nekohasekai.sagernet.ui.MainActivity
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs
import kotlin.math.roundToInt

@RunWith(AndroidJUnit4::class)
class SelectedGroupDeletionMotionInstrumentedTest {
    @Test fun selectedAccentShrinksAndAdjacentTabMovesAndReveals() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        if (Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.grantRuntimePermission(
            instrumentation.targetContext.packageName, POST_NOTIFICATIONS,
        )
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var strip: GroupPillTabLayout
            lateinit var motion: GroupPillMotion
            val ids = (1L..7L).toList()
            val deleted = 4L
            val fallback = requireNotNull(groupAfterRemoval(ids, deleted, deleted))
            assertEquals(3L, fallback)
            val tabs = linkedMapOf<Long, TabLayout.Tab>()
            var accent = 0
            scenario.onActivity { host ->
                assumeTrue(host.motionEnabled())
                strip = GroupPillTabLayout(host).apply {
                    tabMode = TabLayout.MODE_SCROLLABLE
                    fillShortGroupRow = true
                }
                motion = GroupPillMotion(strip)
                for (id in ids) {
                    val tab = strip.newTab()
                    GroupTabPill.bindTab(tab, "Example $id")
                    strip.addTab(tab, false)
                    tabs[id] = tab
                }
                val attr = host.obtainStyledAttributes(intArrayOf(R.attr.colorMaterial300))
                try { accent = attr.getColor(0, Color.BLUE) } finally { attr.recycle() }
                host.findViewById<FrameLayout>(android.R.id.content).addView(strip, FrameLayout.LayoutParams(
                    (225 * host.resources.displayMetrics.density).roundToInt(), FrameLayout.LayoutParams.WRAP_CONTENT,
                ))
                strip.selectTab(tabs.getValue(deleted), false)
                strip.settleSelection(tabs.getValue(deleted).position)
            }
            await(scenario) { strip.isLaidOut && !strip.isLayoutRequested }
            var capturedOldAccent = false
            var observedMove = false
            var observedReveal = false
            val listener = ViewTreeObserver.OnPreDrawListener {
                val draw = strip.drawLeavingPills
                if (draw != null) {
                    val progress = strip.mutationSelectionProgress
                    val adjacent = tabs.getValue(fallback)
                    val pill = adjacent.customView as GroupTabPill
                    if (progress in .15f.. .85f) {
                        observedMove = observedMove || abs(adjacent.view.translationX) > .1f
                        observedReveal = observedReveal || pill.selectionWeight == progress
                    }
                    if (!capturedOldAccent && progress == 0f) {
                        val frame = Bitmap.createBitmap(strip.width, strip.height, Bitmap.Config.ARGB_8888)
                        try {
                            draw(Canvas(frame))
                            val pixels = IntArray(frame.width * frame.height)
                            frame.getPixels(pixels, 0, frame.width, 0, 0, frame.width, frame.height)
                            capturedOldAccent = pixels.any { it == accent }
                        } finally { frame.recycle() }
                    }
                }
                true
            }
            try {
                scenario.onActivity {
                    strip.scrollTo(strip.selectionScrollX(tabs.getValue(deleted).position), 0)
                    motion.change(tabs.toMap(), ids.filterNot { id -> id == deleted }, fallback, true, update = {
                        strip.removeTab(requireNotNull(tabs.remove(deleted)))
                        tabs.toMap()
                    }, alignSelection = { strip.selectTab(tabs.getValue(fallback), false) })
                    assertEquals(0f, strip.mutationSelectionProgress, 0f)
                    strip.viewTreeObserver.addOnPreDrawListener(listener)
                }
                await(scenario) { !strip.isViewportLocked }
                scenario.onActivity {
                    assertTrue("Removing the selected tab must retain a snapshot of its accent", capturedOldAccent)
                    assertTrue("The neighboring tab must move into place", observedMove)
                    assertTrue("The new selection must have an intermediate visual weight", observedReveal)
                    assertEquals(tabs.getValue(fallback).position, strip.selectedTabPosition)
                    assertEquals(strip.selectionScrollX(strip.selectedTabPosition), strip.scrollX)
                    assertEquals(1f, strip.mutationSelectionProgress, 0f)
                    assertNull(strip.drawLeavingPills)
                }
            } finally {
                scenario.onActivity {
                    strip.viewTreeObserver.removeOnPreDrawListener(listener)
                    motion.finish()
                }
            }
        }
    }

    private fun await(scenario: ActivityScenario<MainActivity>, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 5_000L
        do {
            var ready = false
            scenario.onActivity { ready = condition() }
            if (ready) return
            SystemClock.sleep(16)
        } while (SystemClock.uptimeMillis() < deadline)
        fail("Timed out waiting for selected group deletion animation")
    }
}
