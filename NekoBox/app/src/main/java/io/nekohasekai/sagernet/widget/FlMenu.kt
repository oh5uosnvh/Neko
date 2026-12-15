package io.nekohasekai.sagernet.widget

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Build
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.Menu
import android.view.MenuItem
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.drawable.DrawableCompat
import androidx.core.view.doOnLayout
import androidx.core.view.doOnPreDraw
import io.nekohasekai.sagernet.R
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The ONE list-menu engine behind every Neko popup entrance (spec §2/§4):
 *
 * - Single PopupWindow for the whole tree. A `▶` row never opens a second
 *   window; the submenu slides in inside THIS window (right -> left), with the
 *   surface height animating to the incoming page's measured height.
 * - Open: FlClash spring growing out of the real anchor (PopupEntrance).
 * - Close: shrink + fade, then the window is removed and the selection is
 *   delivered — a one-frame dismiss() is never used.
 * - Submenu pages carry a bold `‹ title` back row; returning re-reads the
 *   live MenuItem check states and never replays the entrance animation.
 * - Menu XML, callbacks, checkable semantics and enabling stay untouched;
 *   only presentation and motion are owned here.
 */
object FlMenu {
    /** Show one window for the whole menu tree and return it for lifecycle owners/tests. */
    fun show(anchor: View, menu: Menu, onItem: (MenuItem) -> Boolean): PopupWindow =
        showReserved(anchor, menu, onItem, null, null)

    fun showCompact(anchor: View, menu: Menu, onItem: (MenuItem) -> Boolean): PopupWindow =
        FlMenuPopup(anchor, menu, onItem, null, null, compact = true).also { it.show() }

    internal fun showNavigation(anchor: View, menu: Menu, onItem: (MenuItem) -> Boolean): FlMenuPopup =
        FlMenuPopup(anchor, menu, onItem, null, null, navigation = true).also { it.show() }

    fun showReserved(anchor: View, menu: Menu, onItem: (MenuItem) -> Boolean,
        onBeforeItem: ((MenuItem) -> Boolean)?,
        onCancelled: (() -> Unit)?, keepOpen: Set<Int> = emptySet()): PopupWindow {
        return FlMenuPopup(anchor, menu, onItem, onBeforeItem, onCancelled, keepOpen = keepOpen).also { it.show() }
    }
}

internal class FlMenuPopup(
    private val anchor: View,
    private val menu: Menu,
    private val onItem: (MenuItem) -> Boolean,
    private val onBeforeItem: ((MenuItem) -> Boolean)?,
    private val onCancelled: (() -> Unit)?,
    private val navigation: Boolean = false,
    private val compact: Boolean = false,
    private val keepOpen: Set<Int> = emptySet(),
    private val onDismissed: (() -> Unit)? = null,
) : PopupWindow(anchor.context) {
    private val density = anchor.context.resources.displayMetrics.density
    private fun dp(value: Int) = (value * density + .5f).toInt()

    private val popupFill = MenuAppearance.popupSurfaceColor(anchor.context)
    private val stateSurface = MenuAppearance.surfaceColor(anchor.context)
    private val titleColor = themeColor(android.R.attr.textColorPrimary)
    private val hintColor = themeColor(android.R.attr.textColorSecondary)
    private val accentColor = themeColor(androidx.appcompat.R.attr.colorPrimary)
    private val pressedColor = ColorUtils.blendARGB(stateSurface, accentColor, .16f)
    
    private val surface = PageSurface(anchor.context, popupFill).apply {
        setPadding(dp(6), dp(6), dp(6), dp(6))
        layoutDirection = anchor.layoutDirection
        keyHandler = ::dispatchPageKey
    }
    // The physical window never moves during a submenu slide. Only its child frame
    // changes; WindowManager cannot start a separate move animation on older APIs.
    private val host = FrameLayout(anchor.context).apply { clipChildren = false }
    internal val visibleMenu: View get() = surface
    private val paged = (0 until menu.size()).any { menu.getItem(it).hasSubMenu() }
    private var opening = true
    private var afterOpen: (() -> Unit)? = null
    private val pager = FrameLayout(anchor.context)
    private var current: Page? = null
    private val pageStack = ArrayDeque<Page>()
    private var transitioning = false
    internal val isTransitioning: Boolean get() = transitioning
    private var exiting = false
    private var pendingItem: MenuItem? = null
    private var reservationActive = false
    private fun cancelReservation() {
        if (!reservationActive) return
        reservationActive = false
        onCancelled?.invoke()
    }
    private var exitCompleted = false
    private var aboveAnchor = false
    private var anchorEdgeY: Int? = null
    private var pageAnimator: ValueAnimator? = null
    private var pageTransition: PageTransition? = null
    private var removed = false
    private val anchorAttach = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) = Unit
        override fun onViewDetachedFromWindow(v: View) = cancelImmediately()
    }

    private class Page(
        val view: ScrollView,
        val title: CharSequence?,
        val menu: Menu,
    )

    private data class PageTransition(val from: Page, val next: Page, val destination: Rect)

    init {
        contentView = if (paged) host else surface
        isFocusable = true
        isOutsideTouchable = true
        inputMethodMode = INPUT_METHOD_NOT_NEEDED
        setTouchInterceptor { _, event ->
            // The stationary host is larger than the painted menu. Its transparent
            // margins are outside space both at rest and during a slide.
            if (event.actionMasked == MotionEvent.ACTION_DOWN && paged &&
                !surface.contains(event.x.toInt() - surface.left, event.y.toInt() - surface.top)) {
                dismiss()
                true
            } else false
        }
        setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        elevation = if (paged) 0f else dp(8).toFloat()
        if (paged) surface.elevation = dp(8).toFloat()
        animationStyle = 0
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            enterTransition = null
            exitTransition = null
        }
        setOnDismissListener {
            // Only our animated exit owns a pending selection. A window can also
            // be dismissed by PopupWindow itself (outside touch, anchor detach,
            // lifecycle); those paths must cancel rather than invoke business
            // callbacks on a stale card/fragment.
            val item = if (exitCompleted) pendingItem else null
            removed = true
            pendingItem = null
            exitCompleted = false
            stopPageAnimation()
            PopupEntrance.cancel(surface)
            anchor.removeOnAttachStateChangeListener(anchorAttach)
            onDismissed?.invoke()
            if (item != null) {
                reservationActive = false
                dispatchItem(item)
            } else cancelReservation()
        }
    }

    private fun themeColor(attr: Int, fallback: Int = titleColor): Int {
        val value = TypedValue()
        return if (anchor.context.theme.resolveAttribute(attr, value, true)) {
            if (value.resourceId != 0) ContextCompat.getColor(anchor.context, value.resourceId) else value.data
        } else fallback
    }

    fun show() {
        check(anchor.isAttachedToWindow && anchor.windowToken != null) {
            "FlMenu anchor must be attached to a window before showing"
        }
        val page = buildPage(menu, null)
        current = page
        surface.addView(pager, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT).apply { gravity = Gravity.LEFT or Gravity.TOP })
        pager.addView(page.view, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        val screen = visibleFrame()
        val width = measureWidth(page, screen)
        val location = IntArray(2)
        anchor.getLocationOnScreen(location)

        // Measure against the real anchor room before choosing the popup side.
        page.view.measure(
            View.MeasureSpec.makeMeasureSpec((width - surface.paddingLeft - surface.paddingRight).coerceAtLeast(1), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        val contentHeight = max(page.view.measuredHeight, dp(48))
        val below = screen.bottom - location[1] - anchor.height
        val above = location[1] - screen.top
        val room = max(below, above) - dp(16)
        // contentHeight is the page's inner height. Include both surface
        // paddings in the PopupWindow height; omitting the bottom padding clips
        // the last row against the rounded border (especially on submenu pages).
        val surfacePadding = surface.paddingTop + surface.paddingBottom
        val viewportHeight = (screen.height() - dp(16)).coerceAtLeast(1)
        val height = (contentHeight + surfacePadding)
            .coerceAtMost(room.coerceAtLeast(dp(96)).coerceAtMost(viewportHeight))
        val x = popupX(width, screen)
        val y: Int
        if (below >= height + dp(8) || below >= above) {
            y = min(location[1] + anchor.height + dp(2), screen.bottom - height - dp(8))
            aboveAnchor = false
        } else {
            y = max(location[1] - dp(2) - height, screen.top + dp(8))
            aboveAnchor = true
        }
        val window = if (paged) screen else Rect(x, y, x + width, y + height)
        this.width = window.width()
        this.height = window.height()
        if (paged) host.addView(surface, frameParams(Rect(x - window.left, y - window.top,
            x - window.left + width, y - window.top + height)))
        val root = anchor.rootView
        val origin = windowOrigin(root)
        anchor.addOnAttachStateChangeListener(anchorAttach)
        try {
            showAtLocation(root, Gravity.TOP or Gravity.LEFT, window.left - origin[0], window.top - origin[1])
        } catch (e: RuntimeException) {
            anchor.removeOnAttachStateChangeListener(anchorAttach)
            throw e
        }
        surface.isFocusableInTouchMode = true
        surface.requestFocus()
        if (paged) host.doOnPreDraw {
            // Correct any platform fitting against the actual decor origin before first paint.
            val fitted = IntArray(2).also(host::getLocationOnScreen)
            val dx = window.left - fitted[0]
            val dy = window.top - fitted[1]
            if (dx != 0 || dy != 0) {
                surface.offsetLeftAndRight(dx)
                surface.offsetTopAndBottom(dy)
                surface.layoutParams = frameParams(Rect(surface.left, surface.top, surface.right, surface.bottom))
            }
        }
        PopupEntrance.animate(surface, aboveAnchor, anchor) {
            opening = false
            val action = afterOpen
            afterOpen = null
            if (!exiting) action?.invoke()
        }
    }

    private fun visibleFrame() = Rect().also {
        anchor.getWindowVisibleDisplayFrame(it)
        if (it.width() <= 0 || it.height() <= 0) it.set(0, 0,
            anchor.resources.displayMetrics.widthPixels, anchor.resources.displayMetrics.heightPixels)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            // An edge-to-edge host's visible frame can extend into bars that
            // WindowManager avoids when fitting this floating popup. Fit both
            // endpoints here so growing the window cannot move its anchor edge.
            val metrics = anchor.context.getSystemService(WindowManager::class.java).currentWindowMetrics
            val insets = metrics.windowInsets.getInsets(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            val bounds = metrics.bounds
            val safe = Rect(
                bounds.left + insets.left,
                bounds.top + insets.top,
                bounds.right - insets.right,
                bounds.bottom - insets.bottom,
            )
            it.intersect(safe)
        }
    }

    // showAtLocation/update take offsets in the attached parent window, while
    // the anchor and visible frame above are measured in screen coordinates.
    private fun windowOrigin(root: View): IntArray {
        val screen = IntArray(2).also(root::getLocationOnScreen)
        val window = IntArray(2).also(root::getLocationInWindow)
        return intArrayOf(screen[0] - window[0], screen[1] - window[1])
    }

    private fun popupX(width: Int, screen: Rect): Int {
        val location = IntArray(2)
        anchor.getLocationOnScreen(location)
        val rtl = anchor.layoutDirection == View.LAYOUT_DIRECTION_RTL
        val alignLeft = if (navigation) !rtl else rtl
        val desired = if (alignLeft) location[0] else location[0] + anchor.width - width
        return CompactMenuGeometry.x(desired, screen.left, screen.right, width, dp(8))
    }

    /** Measure ONLY this page, without weights or MATCH_PARENT inflating the probe.
     * Descendant titles cannot force a short root overflow menu to screen width.
     */
    private fun measureWidth(page: Page, screen: Rect): Int {
        val rows = page.view.getChildAt(0) as ViewGroup
        var natural = 0
        for (i in 0 until rows.childCount) {
            val row = rows.getChildAt(i)
            row.measure(View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            natural = max(natural, row.measuredWidth)
        }
        return CompactMenuGeometry.width(natural, surface.paddingLeft + surface.paddingRight,
            dp(if (compact) 96 else 144), dp(360), screen.width(), dp(8))
    }

    private fun pageHeight(page: Page, width: Int, screen: Rect, edgeY: Int): Int {
        page.view.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        val content = max(page.view.measuredHeight, dp(48))
        val available = if (aboveAnchor) edgeY - screen.top - dp(8)
            else screen.bottom - edgeY - dp(8)
        return (content + surface.paddingTop + surface.paddingBottom)
            .coerceAtMost(available.coerceAtLeast(1))
    }

    private fun frameParams(rect: Rect) = FrameLayout.LayoutParams(rect.width(), rect.height(),
        Gravity.TOP or Gravity.LEFT).apply { leftMargin = rect.left; topMargin = rect.top }

    private fun moveSurface(bounds: Rect) {
        val location = IntArray(2).also(host::getLocationOnScreen)
        surface.layoutParams = frameParams(Rect(bounds).apply { offset(-location[0], -location[1]) })
    }

    private fun popupBounds(): Rect {
        val location = IntArray(2).also(surface::getLocationOnScreen)
        return Rect(location[0], location[1], location[0] + surface.width, location[1] + surface.height)
    }

    /** One menu level as a scrollable page of rows. */
    private fun buildPage(level: Menu, title: CharSequence?): Page {
        val context = anchor.context
        val rows = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        if (title != null) rows.addView(backRow(title))
        var any = false
        var previousGroup = 0
        for (i in 0 until level.size()) {
            val item = level.getItem(i)
            if (!item.isVisible) continue
            if (any && item.groupId != previousGroup && item.groupId in dividedGroups) {
                rows.addView(View(context).apply {
                    background = GradientDrawable().apply {
                        setColor(Color.TRANSPARENT)
                        setStroke(dp(1), hintColor, dp(4).toFloat(), dp(3).toFloat())
                        alpha = 115
                    }
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(2)).apply {
                    setMargins(dp(12), dp(3), dp(12), dp(3))
                })
            }
            previousGroup = item.groupId
            any = true
            rows.addView(row(item), rowLayoutParams())
        }
        if (!any) rows.addView(rowPlaceholder())
        val scroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            isFillViewport = false
            clipToPadding = false
            setPadding(0, 0, 0, 0)
            addView(rows, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        return Page(scroll, title, level)
    }

    private fun rowLayoutParams() = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
    ).apply { topMargin = dp(2); bottomMargin = dp(2) }

    private fun dispatchPageKey(event: KeyEvent): Boolean {
        val closeDirection = if (surface.layoutDirection == View.LAYOUT_DIRECTION_RTL)
            KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT
        if (event.keyCode != KeyEvent.KEYCODE_BACK && event.keyCode != KeyEvent.KEYCODE_ESCAPE &&
            (!navigation || event.keyCode != closeDirection)) return false
        if (event.action == KeyEvent.ACTION_UP && !event.isCanceled && !transitioning && !exiting) {
            if (current?.title != null) popPage() else dismiss()
        }
        return true
    }

    private fun rowPlaceholder(): View = TextView(anchor.context).apply {
        setPadding(dp(12), dp(12), dp(12), dp(12))
        setTextColor(hintColor)
        textSize = 14f
        text = ""
    }

    private fun backRow(title: CharSequence): View {
        val context = anchor.context
        return LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(48)
            setPaddingRelative(dp(12), dp(10), dp(12), dp(10))
            isClickable = true
            isFocusable = true
            contentDescription = title
            background = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_pressed), round(pressedColor))
                addState(intArrayOf(), round(Color.TRANSPARENT))
            }
            addView(SubmenuBackIcon(context, titleColor), LinearLayout.LayoutParams(dp(20), dp(24)))
            addView(TextView(context).apply {
                text = title
                setTextColor(titleColor)
                textSize = 15f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(10) })
            setOnClickListener { if (!transitioning && !exiting) popPage() }
        }
    }

    /** Reflect an asynchronous eligibility check without delaying the rest of the menu. */
    fun setItemVisible(id: Int, visible: Boolean) {
        val item = menu.findItem(id) ?: return
        if (item.isVisible == visible) return
        item.isVisible = visible
        val page = current ?: return
        val itemIndex = (0 until page.menu.size()).firstOrNull { page.menu.getItem(it) === item } ?: return
        val rows = page.view.getChildAt(0) as LinearLayout
        if (!visible) {
            rows.findViewById<View>(id)?.let(rows::removeView)
            return
        }
        // Eligibility can arrive after the export submenu has already been built.
        val next = (itemIndex + 1 until page.menu.size()).firstNotNullOfOrNull { index ->
            rows.findViewById<View>(page.menu.getItem(index).itemId)
        }
        rows.addView(row(item), next?.let(rows::indexOfChild) ?: rows.childCount, rowLayoutParams())
    }

    /** Reflect an asynchronous eligibility check without delaying the rest of the menu. */
    fun setItemEnabled(id: Int, enabled: Boolean) {
        val item = menu.findItem(id) ?: return
        item.isEnabled = enabled
        val old = current?.view?.findViewById<View>(id) ?: return
        val rows = old.parent as LinearLayout
        val index = rows.indexOfChild(old)
        rows.removeViewAt(index)
        rows.addView(row(item), index, old.layoutParams)
    }

    private fun row(item: MenuItem): View {
        val context = anchor.context
        val hasChildren = item.hasSubMenu()
        return LinearLayout(context).apply {
            id = item.itemId
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(40)
            setPaddingRelative(dp(12), dp(8), dp(12), dp(8))
            isEnabled = item.isEnabled
            isFocusable = item.isEnabled
            isSelected = item.isChecked
            contentDescription = item.title
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            alpha = if (item.isEnabled) 1f else .45f
            background = StateListDrawable().apply {
                if (item.isCheckable) {
                    addState(intArrayOf(android.R.attr.state_selected),
                        SelectedMenuBackground.outline(context, dp(12).toFloat()))
                }
                addState(intArrayOf(android.R.attr.state_pressed), round(pressedColor))
                addState(intArrayOf(android.R.attr.state_focused), round(pressedColor))
                addState(intArrayOf(), round(Color.TRANSPARENT))
            }

            fun addIcon() {
                item.icon?.let { original ->
                    val drawable = original.constantState?.newDrawable()?.mutate() ?: original.mutate()
                    DrawableCompat.setTint(drawable, titleColor)
                    addView(ImageView(context).apply {
                        setImageDrawable(drawable)
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    }, LinearLayout.LayoutParams(dp(20), dp(20)).apply {
                        marginEnd = dp(12)
                    })
                }
            }
            addIcon()

            addView(TextView(context).apply {
                text = item.title
                setTextColor(if (item.isEnabled) titleColor else hintColor)
                textSize = 15f
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

            if (hasChildren) addView(TextView(context).apply {
                text = "▶"
                setTextColor(hintColor)
                textSize = 11f
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(8) })

            setOnClickListener {
                if (transitioning || exiting || !item.isEnabled || !item.isVisible) return@setOnClickListener
                when {
                    hasChildren -> pushPage(item)
                    item.itemId in keepOpen -> {
                        dispatchItem(item)
                        current?.menu?.let { level ->
                            repeat(level.size()) { index ->
                                val entry = level.getItem(index)
                                current?.view?.findViewById<View>(entry.itemId)?.isSelected = entry.isChecked
                            }
                        }
                    }
                    else -> {
                        // Reserve test requests NOW, before the visible 200ms exit,
                        // so a second popup cannot launch another test in that gap.
                        if (onBeforeItem?.invoke(item) == false) return@setOnClickListener
                        reservationActive = onBeforeItem != null
                        pendingItem = item
                        dismissAnimated()
                    }
                }
            }
        }
    }

    private fun round(color: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(12).toFloat()
    }

    // ------------------------------------------------------------- page paging

    private fun pushPage(item: MenuItem) {
        if (transitioning || exiting) return
        if (opening) {
            if (afterOpen == null) afterOpen = { pushPage(item) }
            return
        }
        val sub = item.subMenu ?: return
        pageStack.addLast(current ?: return)
        switchPages(buildPage(sub, item.title), forward = true)
    }

    private fun popPage() {
        if (transitioning || exiting) return
        // Only submenu pages carry a title; the root page never slides back.
        val current = current ?: return
        if (current.title == null) return
        // Return to the actual parent, not always the root. Rebuilding the
        // parent page also re-reads live checked/enabled/visible states.
        val parent = pageStack.removeLastOrNull() ?: return
        switchPages(buildPage(parent.menu, parent.title), forward = false)
    }

    private fun switchPages(next: Page, forward: Boolean) {
        val from = current ?: return
        if (transitioning) return
        transitioning = true
        current = next
        val rtl = anchor.layoutDirection == View.LAYOUT_DIRECTION_RTL
        val direction = if (rtl) -1f else 1f
        val start = popupBounds()
        // Capture the first laid-out edge once for the lifetime of this popup.
        // WindowManager can fit the window differently from the show request.
        val edgeY = anchorEdgeY ?: (if (aboveAnchor) start.bottom else start.top).also { anchorEdgeY = it }
        val screen = visibleFrame()
        val width = measureWidth(next, screen)
        val innerWidth = (width - surface.paddingLeft - surface.paddingRight).coerceAtLeast(1)
        val targetHeight = pageHeight(next, innerWidth, screen, edgeY)
        val targetX = popupX(width, screen)
        val targetY = if (aboveAnchor) edgeY - targetHeight else edgeY
        val end = Rect(targetX, targetY, targetX + width, targetY + targetHeight)
        val envelope = Rect(start).apply { union(end) }
        val motion = PageTransition(from, next, end)
        pageTransition = motion

        // Freeze both scroll viewports for the duration of the slide.
        val pad = surface.paddingTop + surface.paddingBottom
        val outgoingWidth = (start.width() - surface.paddingLeft - surface.paddingRight).coerceAtLeast(1)
        fun pageParams(w: Int, h: Int) = FrameLayout.LayoutParams(w, (h - pad).coerceAtLeast(1), Gravity.LEFT or Gravity.TOP)
        from.view.layoutParams = pageParams(outgoingWidth, start.height())
        from.view.setBackgroundColor(popupFill)
        next.view.setBackgroundColor(popupFill)
        val params = pageParams(innerWidth, targetHeight)
        surface.requestFocus()
        if (forward) {
            next.view.translationX = direction * envelope.width()
            pager.addView(next.view, params)
        } else {
            pager.addView(next.view, 0, params)
        }
        fun drawFrame(f: Float, originX: Int, originY: Int) {
            fun lerp(a: Int, b: Int) = (a + (b - a) * f).roundToInt()
            val x = lerp(start.left, end.left) - originX
            val y = lerp(start.top, end.top) - originY
            surface.render(x, y, lerp(start.right, end.right) - originX, lerp(start.bottom, end.bottom) - originY)
            pager.translationX = x.toFloat()
            pager.translationY = y.toFloat()
            if (forward) next.view.translationX = direction * envelope.width() * (1f - f)
            else from.view.translationX = direction * envelope.width() * f
        }
        // Relayout the inner surface only at setup/settle. Start after both frozen pages
        // have been laid out in the envelope. The animator only changes draw properties.
        drawFrame(0f, start.left, start.top)
        moveSurface(envelope)
        surface.doOnLayout {
            if (pageTransition !== motion) return@doOnLayout
            val fitted = popupBounds()
            drawFrame(0f, fitted.left, fitted.top)
            val animator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = PAGE_DURATION_MS
                interpolator = DecelerateInterpolator(1.5f)
                addUpdateListener { drawFrame(it.animatedFraction, fitted.left, fitted.top) }
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        pageAnimator = null
                        settlePage(motion)
                    }
                })
            }
            pageAnimator = animator
            animator.start()
        }
    }

    private fun settlePage(motion: PageTransition) {
        pager.removeView(motion.from.view)
        motion.next.view.translationX = 0f
        moveSurface(motion.destination)
        surface.doOnLayout {
            if (pageTransition !== motion) return@doOnLayout
            surface.reset()
            pager.translationX = 0f
            pager.translationY = 0f
            pageTransition = null
            transitioning = false
        }
    }

    private fun stopPageAnimation() {
        pageAnimator?.removeAllListeners()
        pageAnimator?.removeAllUpdateListeners()
        pageAnimator?.cancel()
        pageAnimator = null
        pageTransition = null
        transitioning = false
    }

    // Selection closes after the visible exit; platform Back/outside cancellation
    // clears a staged choice instead of executing a stale action.
    fun dismissAnimated() = beginClose(true)

    override fun dismiss() {
        if (exiting) {
            pendingItem = null
            cancelReservation()
            return
        }
        beginClose(false)
    }

    private fun beginClose(deliverSelection: Boolean) {
        if (removed || exiting) return
        if (!deliverSelection) {
            pendingItem = null
            cancelReservation()
        }
        exiting = true
        stopPageAnimation()
        if (!isShowing) {
            cancelImmediately()
            return
        }
        PopupEntrance.exit(surface, aboveAnchor, anchor) {
            exitCompleted = deliverSelection
            super.dismiss()
        }
    }

    fun cancelImmediately() {
        pendingItem = null
        cancelReservation()
        exitCompleted = false
        exiting = true
        stopPageAnimation()
        PopupEntrance.cancel(surface)
        anchor.removeOnAttachStateChangeListener(anchorAttach)
        super.dismiss()
        removed = true
    }

    private fun dispatchItem(item: MenuItem) {
        // MenuBuilder's normal dispatch preserves item listeners, menu-level
        // callbacks, intents and checked/exclusive-group semantics. Only when
        // that dispatch is unhandled do we invoke this popup's business hook.
        val handled = current?.menu?.performIdentifierAction(item.itemId, 0) == true
        if (!handled) onItem(item)
    }

    companion object {
        const val PAGE_DURATION_MS = 300L
        private val dividedGroups = setOf(
            R.id.group_layout_items, R.id.group_node_visibility,
            R.id.group_quick_export, R.id.group_quick_cleanup,
        )
    }
}

/** Rounded visible bounds inside the fixed transition window, updated without requestLayout. */
private class PageSurface(context: Context, color: Int) : FrameLayout(context) {
    private val fill = MenuAppearance.background(context, color)
    private val radius = resources.getDimension(R.dimen.ui_unified_popup_radius)
    private var hasFrame = false
    var keyHandler: ((KeyEvent) -> Boolean)? = null

    init {
        setWillNotDraw(false)
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                if (hasFrame) outline.setRoundRect(fill.bounds, radius)
                else outline.setRoundRect(0, 0, width, height, radius)
            }
        }
        clipToOutline = true
    }

    fun contains(x: Int, y: Int) = if (hasFrame) fill.bounds.contains(x, y) else x in 0 until width && y in 0 until height

    override fun dispatchKeyEvent(event: KeyEvent): Boolean =
        keyHandler?.invoke(event) == true || super.dispatchKeyEvent(event)

    fun render(left: Int, top: Int, right: Int, bottom: Int) {
        if (hasFrame && fill.bounds.let { it.left == left && it.top == top && it.right == right && it.bottom == bottom }) return
        hasFrame = true
        fill.setBounds(left, top, right, bottom)
        invalidateOutline()
        invalidate()
    }

    fun reset() {
        hasFrame = false
        invalidateOutline()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!hasFrame) fill.setBounds(0, 0, width, height)
        fill.draw(canvas)
    }
}
