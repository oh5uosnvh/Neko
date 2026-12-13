package io.nekohasekai.sagernet.ui

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.os.Handler
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.PixelCopy
import android.view.Window
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.appcompat.widget.PopupMenu
import androidx.appcompat.widget.SearchView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import com.google.android.material.tabs.TabLayout
import io.nekohasekai.sagernet.GroupOrder
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.widget.ConfigurationNodeList
import io.nekohasekai.sagernet.widget.GroupPillTabLayout
import io.nekohasekai.sagernet.widget.GroupTabPill
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ConfigurationChromeInstrumentedTest {
    @Test fun groupDropdownHitAreaMatchesItsVisibleCircle() = onMain { context ->
        val root = LayoutInflater.from(context).inflate(R.layout.layout_group_list, null)
        val row = root.findViewById<View>(R.id.group_tab_bar)
        val strip = root.findViewById<GroupPillTabLayout>(R.id.group_tab)
        strip.addTab(strip.newTab().apply { GroupTabPill.bindTab(this, "Group") })
        val button = root.findViewById<View>(R.id.native_topbar_groups)
        row.visibility = View.VISIBLE
        val density = context.resources.displayMetrics.density
        layout(row, (360 * density).toInt(), (160 * density).toInt())
        val diameter = button.height
        assertTrue(diameter > (36 * density).toInt())
        assertEquals(strip.getChildAt(0).height, diameter)
        assertEquals(diameter, button.width)
        assertEquals(strip.top + strip.getChildAt(0).top, button.top)
        button.setOnClickListener { }
        val center = diameter / 2f
        fun touch(action: Int, x: Float, y: Float) = MotionEvent.obtain(0L, 0L, action, x, y, 0).let {
            try { button.dispatchTouchEvent(it) } finally { it.recycle() }
        }
        assertFalse(touch(MotionEvent.ACTION_DOWN, 1f, 1f))
        assertTrue(touch(MotionEvent.ACTION_DOWN, center, 1f))
        touch(MotionEvent.ACTION_UP, 1f, 1f)
        assertFalse(button.isPressed)
    }

    @Test fun toolbarButtonsKeepAccessibleLabelsWithoutVisualTooltips() = onMain { context ->
        val root = LayoutInflater.from(context).inflate(R.layout.layout_appbar, null)
        val toolbar = root.findViewById<androidx.appcompat.widget.Toolbar>(R.id.toolbar)
        toolbar.setNavigationIcon(R.drawable.ic_navigation_menu)
        toolbar.setNavigationContentDescription(R.string.topbar_drawer_desc)
        var taps = 0
        toolbar.setNavigationOnClickListener { taps++ }
        toolbar.inflateMenu(R.menu.add_group_menu)
        layout(root, 1080, 320)
        val navigation = (0 until toolbar.childCount).map(toolbar::getChildAt).single {
            it.contentDescription == context.getText(R.string.topbar_drawer_desc)
        }
        val search = checkNotNull(toolbar.findViewById<View>(R.id.action_search_groups))
        assertFalse(search.contentDescription.isNullOrEmpty())
        if (android.os.Build.VERSION.SDK_INT >= 26) {
            assertEquals(null, navigation.tooltipText)
            assertEquals(null, search.tooltipText)
        } else {
            assertFalse(navigation.isLongClickable)
            assertFalse(search.isLongClickable)
        }
        assertTrue(navigation.performClick())
        assertEquals(1, taps)
    }

    @Test fun subscriptionDecorationStaysWithTheUpdatingGroupAndClearsAfterItFinishes() = onMain { context ->
        val strip = configurationStrip(context)
        val tabs = listOf(11L, 22L).map { id ->
            strip.newTab().apply { GroupTabPill.bindTab(this, "Group $id") }
                .also { strip.addTab(it, strip.tabCount == 0) }
        }
        val labels = tabs.map { it.customView as GroupTabPill }
        labels[0].bindSubscription(strip, 11L)
        labels[1].bindSubscription(strip, 22L)
        layout(strip, 960, 160)
        strip.settleSelection(0)
        val row = strip.getChildAt(0)
        val views = listOf(strip, row) + tabs.map { it.view } + labels
        val geometry = views.map { listOf(it.left, it.width, it.scrollX) }
        val selectionScroll = strip.selectionScrollX(0)
        fun accentEdges(): Pair<Int, Int> {
            val attr = context.obtainStyledAttributes(intArrayOf(R.attr.colorMaterial300))
            val accent = try { attr.getColor(0, Color.TRANSPARENT) } finally { attr.recycle() }
            val frame = draw(strip)
            val label = labels[0]
            val y = row.top + tabs[0].view.top + label.top + label.height / 2
            val xs = (0 until frame.width).filter { frame.getPixel(it, y) == accent }
            frame.recycle()
            assertTrue("selected capsule was not drawn", xs.isNotEmpty())
            return xs.first() to xs.last()
        }
        val original = accentEdges()
        assertTrue(labels.none { it.hasUpdateDecoration })
        strip.renderSubscriptionUpdates(setOf(22L), animate = false)
        assertFalse(labels[0].hasUpdateDecoration)
        assertTrue(labels[1].hasUpdateDecoration)
        assertTrue(labels[1].updateExtension > 0f)
        assertEquals(0, strip.selectedTabPosition)
        strip.renderSubscriptionUpdates(setOf(11L, 22L), animate = false)
        assertTrue(labels.all { it.hasUpdateDecoration })
        val expanded = accentEdges()
        assertEquals(original.first, expanded.first)
        assertTrue(expanded.second > original.second)
        assertEquals(geometry, views.map { listOf(it.left, it.width, it.scrollX) })
        assertEquals(selectionScroll, strip.selectionScrollX(0))
        assertFalse("subscription animation requested layout", views.any { it.isLayoutRequested })
        strip.renderSubscriptionUpdates(emptySet(), animate = false)
        assertTrue(labels.none { it.hasUpdateDecoration })
        assertTrue(labels.all { it.updateExtension == 0f })
        assertEquals(original, accentEdges())
    }

    @Test fun rightmostSubscriptionExtendsLeftWithItsRingInsideTheViewport() = onMain { context ->
        val strip = configurationStrip(context).apply { layoutDirection = View.LAYOUT_DIRECTION_LTR }
        repeat(6) { index ->
            strip.addTab(strip.newTab().apply { GroupTabPill.bindTab(this, "Group $index") })
        }
        val tab = strip.getTabAt(strip.tabCount - 1)!!
        val pill = tab.customView as GroupTabPill
        pill.bindSubscription(strip, 42L)
        pill.setTextColor(Color.MAGENTA)
        val density = context.resources.displayMetrics.density
        layout(strip, (230 * density).toInt(), (64 * density).toInt())
        strip.settleSelection(tab.position)
        val end = strip.selectionScrollX(tab.position)
        assertTrue(end > 0)
        strip.scrollTo(end, 0)

        // Reproduce the translation normally applied by the parent when drawing a scrolled child.
        fun frame() = Bitmap.createBitmap(strip.width, strip.height, Bitmap.Config.ARGB_8888).also {
            val canvas = Canvas(it)
            canvas.translate(-strip.scrollX.toFloat(), 0f)
            strip.draw(canvas)
        }
        val attrs = context.obtainStyledAttributes(intArrayOf(R.attr.colorMaterial300))
        val accent = try { attrs.getColor(0, Color.TRANSPARENT) } finally { attrs.recycle() }
        val y = strip.getChildAt(0).top + tab.view.top + pill.top + pill.height / 2
        fun edges(bitmap: Bitmap): IntRange {
            val xs = (0 until bitmap.width).filter { bitmap.getPixel(it, y) == accent }
            assertTrue(xs.isNotEmpty())
            return xs.first()..xs.last()
        }
        val idle = frame()
        val before = try { edges(idle) } finally { idle.recycle() }
        strip.renderSubscriptionUpdates(setOf(42L), animate = false)
        val updated = frame()
        try {
            val after = edges(updated)
            assertEquals(before.last, after.last)
            assertEquals(before.first - pill.updateExtension, after.first.toFloat(), 1f)
            // Only ring dots carry magenta in the new slot. Check both halves of the ring.
            val ink = (after.first until before.first).filter { x ->
                (y - pill.height / 4..y + pill.height / 4).any { py ->
                    val color = updated.getPixel(x, py)
                    Color.red(color) - Color.green(color) > 35 && Color.blue(color) - Color.green(color) > 35
                }
            }
            assertTrue("missing or clipped update ring", ink.size >= 2 && ink.last() - ink.first() > pill.updateExtension * .5f)
            assertEquals(end, strip.scrollX)
        } finally { updated.recycle() }
        strip.renderSubscriptionUpdates(emptySet(), animate = false)
        val cleared = frame()
        try { assertEquals(before, edges(cleared)) } finally { cleared.recycle() }
    }

    @Test fun groupPickerUsesPhysicalRightEdgeEvenInAnOffsetWindow() {
        val window = Rect(240, 40, 740, 800)
        assertEquals(492, TopBarController.rightAlignedPickerLeft(window, 240, 8))
        assertEquals(248, TopBarController.rightAlignedPickerLeft(window, 484, 8))
    }

    @Test fun namesEllipsizeWithoutLosingTheGroupPickerCount() = onMain { context ->
        val exact = "\u897f".repeat(7)
        val name = exact.repeat(8)
        val strip = GroupPillTabLayout(context)
        val fit = strip.newTab().apply { GroupTabPill.bindTab(this, exact, limitGroupName = true) }
        val long = strip.newTab().apply { GroupTabPill.bindTab(this, name, limitGroupName = true) }
        assertEquals(exact, (fit.customView as GroupTabPill).text.toString())
        assertTrue((long.customView as GroupTabPill).text.endsWith("\u2026"))
        assertEquals(name, long.contentDescription.toString())

        val adapter = GroupPickerAdapter(context, listOf(ProxyGroup(id = 1L, name = name)),
            { 1L }, { ColorDrawable(Color.TRANSPARENT) }, Color.BLACK, Color.GRAY) { }
        adapter.updateCounts(mapOf(1L to 12345L))
        val holder = adapter.onCreateViewHolder(LinearLayout(context), 0)
        adapter.onBindViewHolder(holder, 0)
        val width = (214 * context.resources.displayMetrics.density).toInt()
        holder.row.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
        holder.row.layout(0, 0, holder.row.measuredWidth, holder.row.measuredHeight)
        assertTrue(holder.label.layout.getEllipsisCount(0) > 0)
        assertEquals("\u00b712345", holder.count.text.toString())
        assertEquals(0, holder.count.layout.getEllipsisCount(0))
        assertTrue(holder.count.width >= holder.count.paint.measureText(holder.count.text.toString()))
        assertEquals(name + "\u00b712345", holder.row.contentDescription.toString())
    }

    @Test fun originalSortCanBeRestoredWithoutChangingAppearanceOrNodeFiltering() = onMain { context ->
        val menu = PopupMenu(context, View(context)).apply { inflate(R.menu.add_profile_menu) }.menu
        val sorts = listOf(R.id.action_order_origin, R.id.action_order_by_name, R.id.action_order_by_delay)
        fun checkedSorts() = sorts.filter { menu.findItem(it).isChecked }
        val custom = menu.findItem(R.id.action_order_custom)
        val filter = menu.findItem(R.id.action_node_filter)
        val hidden = menu.findItem(R.id.action_hide_failed_nodes)
        val double = menu.findItem(R.id.action_layout_double)
        assertTrue(filter.isCheckable)
        filter.isChecked = true
        hidden.isChecked = true
        double.isChecked = true
        assertEquals(listOf(R.id.action_order_origin), checkedSorts())
        for ((order, expected) in listOf(
            GroupOrder.BY_DELAY to listOf(R.id.action_order_by_delay),
            GroupOrder.ORIGIN to listOf(R.id.action_order_origin),
            GroupOrder.BY_NAME to listOf(R.id.action_order_by_name),
            GroupOrder.CUSTOM to emptyList(),
            GroupOrder.CUSTOM_MANUAL to emptyList(),
            GroupOrder.ORIGIN to listOf(R.id.action_order_origin),
        )) {
            ConfigurationOrderMenu.apply(menu, order)
            assertEquals(expected, checkedSorts())
            assertEquals(NodeCardOrder.isCustom(order), custom.isChecked)
            assertTrue(sorts.all { menu.findItem(it).isVisible })
            assertTrue(filter.isChecked)
            assertTrue(hidden.isChecked)
            assertTrue(double.isChecked)
        }
    }

    @Test fun singleAndDualColumnsClipAtTheInitialCardTopAndRecoverOnScrollBack() = onMain { context ->
        assertFixedCardTop(context, 1)
        assertFixedCardTop(context, 2)
    }

    private fun assertFixedCardTop(context: Context, columns: Int) {
        val list = ConfigurationNodeList(context).apply {
            setBackgroundColor(Color.WHITE)
            clipToPadding = false
            setPadding(0, 64, 0, 0)
            setGroupCapsuleBottom(40)
            layoutManager = if (columns == 2) GridLayoutManager(context, 2) else LinearLayoutManager(context)
            adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
                override fun getItemCount() = 20
                override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
                    val card = View(parent.context).apply {
                        setBackgroundColor(Color.BLUE)
                        layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 50).apply {
                            setMargins(2, 8, 2, 2)
                        }
                    }
                    return object : RecyclerView.ViewHolder(card) {}
                }
                override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) = Unit
            }
        }
        layout(list, 240, 240)
        val baseline = 72
        for (position in 0 until columns) {
            assertEquals(baseline, list.findViewHolderForAdapterPosition(position)?.itemView?.top)
        }
        fun assertRowPixels(y: Int, color: Int) {
            val frame = draw(list)
            for (column in 0 until columns) {
                assertEquals(color, frame.getPixel(column * (list.width / columns) + 30, y))
            }
            frame.recycle()
        }
        assertRowPixels(baseline - 1, Color.WHITE)
        assertRowPixels(baseline, Color.BLUE)
        list.scrollBy(0, 24)
        assertRowPixels(baseline - 1, Color.WHITE)
        assertRowPixels(baseline, Color.BLUE)
        list.scrollBy(0, 31)
        assertRowPixels(baseline, Color.WHITE)
        list.scrollBy(0, -55)
        assertRowPixels(baseline - 1, Color.WHITE)
        assertRowPixels(baseline, Color.BLUE)
    }

    @Test fun sharedTrackAndSingleIndicatorInterpolateBetweenDifferentLabelWidths() = onMain { context ->
        val strip = GroupPillTabLayout(context).apply {
            tabMode = TabLayout.MODE_SCROLLABLE
            setBackgroundColor(Color.TRANSPARENT)
        }
        val short = strip.newTab().apply { GroupTabPill.bindTab(this, "A") }
        val long = strip.newTab().apply { GroupTabPill.bindTab(this, "Dedicated configuration 223") }
        strip.addTab(short)
        strip.addTab(long)
        strip.settleSelection(0)
        layout(strip, 960, 160)
        val shortLabel = short.customView as GroupTabPill
        val longLabel = long.customView as GroupTabPill
        assertEquals(1f, shortLabel.selectionWeight, 0f)
        assertEquals(0f, longLabel.selectionWeight, 0f)
        val attr = context.obtainStyledAttributes(intArrayOf(R.attr.colorMaterial300))
        val accent = try { attr.getColor(0, Color.TRANSPARENT) } finally { attr.recycle() }
        fun accentWidth(): Int {
            val frame = draw(strip)
            val y = strip.getChildAt(0).top + short.view.top + shortLabel.top + shortLabel.height / 2 - 5
            val width = (0 until frame.width).count { frame.getPixel(it, y) == accent }
            frame.recycle()
            return width
        }
        val start = accentWidth()
        strip.followSwipe(0, .5f)
        val middle = accentWidth()
        strip.settleSelection(1)
        layout(strip, 960, 160)
        val end = accentWidth()
        assertTrue(start > 0 && start < middle && middle < end)
        assertEquals(0f, shortLabel.selectionWeight, 0f)
        assertEquals(1f, longLabel.selectionWeight, 0f)
        val frame = draw(strip)
        val row = strip.getChildAt(0)
        assertEquals(ContextCompat.getColor(context, R.color.pre26_card_surface),
            frame.getPixel(row.right - row.height, row.top + row.height / 2))
        frame.recycle()
    }

    @Test fun tapAndSwipeBlendLabelsWithoutLayoutOrChangingTabSelection() = onMain { context ->
        val strip = configurationStrip(context)
        val name = "Fallback 汉字 👩‍💻 العربية with a very long suffix"
        val tabs = listOf("MMMMM", name, "Independent").map { label ->
            strip.newTab().apply { GroupTabPill.bindTab(this, label, limitGroupName = label == name) }
                .also { strip.addTab(it, strip.tabCount == 0) }
        }
        strip.settleSelection(0)
        layout(strip, 960, 160)
        val labels = tabs.map { it.customView as GroupTabPill }
        val row = strip.getChildAt(0)
        val views = listOf(strip, row) + tabs.map { it.view } + labels
        val widths = views.map { it.measuredWidth }
        val range = strip.scrollRange()
        val faces = labels.map { it.typeface }
        fun assertFrame(origin: Float, target: Float, other: Float = 0f) {
            assertEquals(listOf(origin, target, other), labels.map { it.selectionWeight })
            assertEquals(widths, views.map { it.measuredWidth })
            assertFalse("visual progress requested layout", views.any { it.isLayoutRequested })
            assertEquals(range, strip.scrollRange())
            assertEquals(faces, labels.map { it.typeface })
            assertEquals(0, strip.selectedTabPosition)
            assertTrue(tabs[0].view.isSelected)
            assertFalse(tabs[1].view.isSelected)
            assertEquals(name, tabs[1].view.contentDescription.toString())
            assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, labels[1].importantForAccessibility)
            val node = tabs[0].view.createAccessibilityNodeInfo()
            try {
                // Material exposes selection through its collection item metadata.
                assertTrue(node.collectionItemInfo?.isSelected == true)
            } finally { node.recycle() }
        }
        fun ink(label: GroupTabPill): Int {
            val frame = draw(label)
            var alpha = 0
            for (y in 0 until frame.height) for (x in 0 until frame.width) {
                alpha += Color.alpha(frame.getPixel(x, y))
            }
            frame.recycle()
            return alpha
        }

        val boldInk = ink(labels[0])
        strip.beginPageSelection(0, 1)
        assertFrame(1f, 0f)
        assertTrue("fallback label has no glyphs", ink(labels[1]) > 0)
        strip.renderPageSelection(.25f)
        assertFrame(.75f, .25f)
        val earlyInk = ink(labels[0])
        strip.renderPageSelection(.75f)
        assertFrame(.25f, .75f)
        val lateInk = ink(labels[0])
        strip.renderPageSelection(1f)
        assertFrame(0f, 1f)
        val regularInk = ink(labels[0])
        assertTrue("ink progression $boldInk, $earlyInk, $lateInk, $regularInk",
            boldInk > earlyInk && earlyInk > lateInk && lateInk > regularInk)

        strip.followSwipe(0, .375f, stretch = true)
        assertFrame(.625f, .375f)
        strip.followSwipe(1, .25f, stretch = true)
        assertFrame(0f, .75f, .25f)
        strip.followSwipe(0, .125f)
        assertFrame(.875f, .125f)
        strip.settleSelection(0)
        assertFrame(1f, 0f)
    }

    @Test fun configurationNavigationStretchesBetweenEqualWidthsWithoutEdgePlaceholders() = onMain { context ->
        val strip = configurationStrip(context)
        repeat(3) {
            strip.addTab(strip.newTab().apply { GroupTabPill.bindTab(this, "AAA") }, false)
        }
        layout(strip, 960, 160)
        assertEquals(0, strip.scrollRange())
        assertEquals(0, strip.getTabAt(0)!!.view.left)
        assertEquals(strip.width, strip.getTabAt(2)!!.view.right)
        val attr = context.obtainStyledAttributes(intArrayOf(R.attr.colorMaterial300))
        val accent = try { attr.getColor(0, Color.TRANSPARENT) } finally { attr.recycle() }
        fun accentWidth(): Int {
            val frame = draw(strip)
            val label = strip.getTabAt(0)!!.customView!!
            // Above the glyphs and below the top edge of the capsule.
            val y = strip.getTabAt(0)!!.view.top + label.top + 5
            return (0 until frame.width).count { frame.getPixel(it, y) == accent }.also { frame.recycle() }
        }
        strip.settleSelection(0)
        val start = accentWidth()
        strip.beginPageSelection(0, 1)
        strip.renderPageSelection(.5f)
        val middle = accentWidth()
        strip.renderPageSelection(1f)
        val end = accentWidth()
        assertTrue("on $start/$end, middle was $middle", start > 0 && middle > start && middle > end)
    }

    @Test fun overflowingTabsKeepBothRoundedEndsInTheViewport() = onMain { context ->
        val strip = configurationStrip(context)
        repeat(20) { index ->
            val name = if (index == 19) "Last group with a longer name" else "Group $index"
            strip.addTab(strip.newTab().apply { GroupTabPill.bindTab(this, name) }, false)
        }
        val density = context.resources.displayMetrics.density
        layout(strip, (240 * density).toInt(), (80 * density).toInt())
        val row = strip.getChildAt(0)
        assertTrue(row.width > strip.width)
        val color = ContextCompat.getColor(context, R.color.pre26_card_surface)
        for (offset in listOf(0, (row.width - strip.width) / 2, row.width - strip.width)) {
            strip.scrollTo(offset, 0)
            val frame = Bitmap.createBitmap(strip.width, strip.height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(frame)
            canvas.translate(-strip.scrollX.toFloat(), 0f)
            strip.draw(canvas)
            assertEquals(Color.TRANSPARENT, frame.getPixel(0, row.top))
            assertEquals(Color.TRANSPARENT, frame.getPixel(frame.width - 1, row.top))
            assertEquals(color, frame.getPixel(frame.width / 2, row.top + 3))
            val middleY = row.top + row.height / 2
            assertTrue(Color.alpha(frame.getPixel(1, middleY)) > 200)
            assertTrue(Color.alpha(frame.getPixel(frame.width - 2, middleY)) > 200)
            frame.recycle()
        }
        val lastPosition = strip.tabCount - 1
        val first = strip.getTabAt(0)!!.view
        val last = strip.getTabAt(lastPosition)!!.view
        assertEquals(0, strip.selectionScrollX(0))
        assertEquals(0, first.left)
        strip.scrollTo(strip.selectionScrollX(lastPosition), 0)
        assertEquals(strip.scrollRange(), strip.scrollX)
        assertEquals(strip.width, row.left + last.right - strip.scrollX)
        // A departing label must be clipped even when its animation crosses an end.
        strip.drawLeavingPills = { it.drawColor(Color.GREEN) }
        val frame = Bitmap.createBitmap(strip.width, strip.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(frame)
        canvas.translate(-strip.scrollX.toFloat(), 0f)
        strip.draw(canvas)
        assertEquals(Color.TRANSPARENT, frame.getPixel(0, row.top))
        assertEquals(Color.TRANSPARENT, frame.getPixel(frame.width - 1, row.top))
        assertEquals(Color.GREEN, frame.getPixel(frame.width / 2, row.top + row.height / 2))
        frame.recycle()
    }

    @Test fun emptySearchShowsThemeSpecificStroke() = onMain { context ->
        for ((mode, stroke) in listOf(Configuration.UI_MODE_NIGHT_NO to Color.BLACK,
            Configuration.UI_MODE_NIGHT_YES to Color.WHITE)) {
            val config = Configuration(context.resources.configuration).apply {
                uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or mode
            }
            val themed = ContextThemeWrapper(context.createConfigurationContext(config), R.style.Theme_SagerNet)
            val search = SearchView(themed)
            val scope = SearchScopeController()
            scope.attach(search, {}, {})
            assertTrue(search.query.isEmpty())
            val plate = search.findViewById<LinearLayout>(androidx.appcompat.R.id.search_plate)
            val button = (plate.getChildAt(plate.indexOfChild(
                search.findViewById<View>(androidx.appcompat.R.id.search_close_btn)) - 1) as LinearLayout).getChildAt(1)
            button.background.setBounds(0, 0, 100, 36)
            val bitmap = Bitmap.createBitmap(100, 36, Bitmap.Config.ARGB_8888)
            button.background.draw(Canvas(bitmap))
            assertEquals(stroke, bitmap.getPixel(50, 0))
            assertEquals(stroke, bitmap.getPixel(50, 35))
            bitmap.recycle()
            scope.detach()
        }
    }

    @SdkSuppress(minSdkVersion = 26)
    @Test fun groupLabelsAreVisibleOnTheHardwareWindowAtRestAndMidTransition() {
        ActivityScenario.launch(StunActivity::class.java).use { scenario ->
            lateinit var strip: GroupPillTabLayout
            lateinit var window: Window
            lateinit var labels: List<GroupTabPill>
            val background = Color.rgb(32, 32, 32)
            scenario.onActivity { activity ->
                val config = Configuration(activity.resources.configuration).apply {
                    uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or Configuration.UI_MODE_NIGHT_YES
                }
                val context = ContextThemeWrapper(activity.createConfigurationContext(config), R.style.Theme_SagerNet)
                window = activity.window
                strip = configurationStrip(context).apply {
                    setBackgroundColor(background)
                    val tabs = listOf("配置甲", "Group B").map { name ->
                        newTab().apply { GroupTabPill.bindTab(this, name) }.also { addTab(it, tabCount == 0) }
                    }
                    labels = tabs.map { it.customView as GroupTabPill }
                    assertTrue("dark labels must use their production foreground color",
                        labels.all { it.currentTextColor == Color.WHITE })
                    settleSelection(0)
                }
                // The strip comes from a nested XML layout. Move it out of that
                // container before attaching it to the real hardware window.
                (strip.parent as ViewGroup).removeView(strip)
                activity.setContentView(android.widget.FrameLayout(activity).apply {
                    addView(strip, android.widget.FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                        android.view.Gravity.CENTER_VERTICAL,
                    ))
                })
            }
            for (middle in listOf(false, true)) {
                val ready = CountDownLatch(1)
                scenario.onActivity {
                    if (middle) {
                        strip.beginPageSelection(0, 1)
                        strip.renderPageSelection(.5f)
                    }
                    // Allow the updated display list to be presented before copying it.
                    strip.postOnAnimation { strip.postOnAnimation { ready.countDown() } }
                    strip.invalidate()
                }
                assertTrue("no window frames", ready.await(3, TimeUnit.SECONDS))
                for ((index, label) in labels.withIndex()) {
                    val bounds = Rect()
                    scenario.onActivity {
                        assertTrue(label.isHardwareAccelerated)
                        assertEquals("centered label content scrolled outside its hardware viewport", 0, label.scrollX)
                        val position = IntArray(2)
                        label.getLocationInWindow(position)
                        bounds.set(position[0], position[1], position[0] + label.width, position[1] + label.height)
                    }
                    val bitmap = Bitmap.createBitmap(bounds.width(), bounds.height(), Bitmap.Config.ARGB_8888)
                    try {
                        val done = CountDownLatch(1)
                        var status = PixelCopy.ERROR_UNKNOWN
                        scenario.onActivity {
                            PixelCopy.request(window, bounds, bitmap, { status = it; done.countDown() }, Handler(Looper.getMainLooper()))
                        }
                        assertTrue(done.await(3, TimeUnit.SECONDS))
                        assertEquals(PixelCopy.SUCCESS, status)
                        val pixels = IntArray(bitmap.width * bitmap.height)
                        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                        assertTrue("label $index missing (mid-transition=$middle)", pixels.count {
                            Color.red(it) >= 165 && Color.green(it) >= 165 && Color.blue(it) >= 165
                        } >= 12)
                    } finally { bitmap.recycle() }
                }
            }
        }
    }

    private fun onMain(test: (Context) -> Unit) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            test(ContextThemeWrapper(instrumentation.targetContext, R.style.Theme_SagerNet))
        }
    }

    private fun configurationStrip(context: Context): GroupPillTabLayout =
        LayoutInflater.from(context).inflate(R.layout.layout_group_list, null)
            .findViewById<GroupPillTabLayout>(R.id.group_tab).apply {
                visibility = View.VISIBLE
                fillShortGroupRow = true
            }

    private fun layout(view: View, width: Int, height: Int) {
        view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.AT_MOST))
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
    }

    private fun draw(view: View): Bitmap = Bitmap.createBitmap(
        view.width, view.height, Bitmap.Config.ARGB_8888,
    ).also { view.draw(Canvas(it)) }
}
