package io.nekohasekai.sagernet.ui

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.text.InputType
import android.text.TextUtils
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewTreeObserver
import android.view.Window
import android.view.WindowManager
import android.view.animation.AnimationUtils
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.OverScroller
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.annotation.StyleRes
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDialog
import androidx.appcompat.widget.AppCompatEditText
import androidx.appcompat.widget.AppCompatImageButton
import androidx.appcompat.widget.AppCompatTextView
import androidx.appcompat.widget.ButtonBarLayout
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsAnimationCompat
import androidx.core.view.isVisible
import androidx.core.widget.NestedScrollView
import androidx.core.widget.TextViewCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.snackbar.Snackbar
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.widget.useCardSurface
import io.nekohasekai.sagernet.widget.motionEnabled
import io.nekohasekai.sagernet.widget.withDialogBackdrop
import kotlin.math.roundToInt

/** Shared modal chrome for large editors and scrollable bottom choices. */
internal open class RoundedBottomSheet(
    activity: AppCompatActivity,
    @StringRes title: Int,
    private val anchor: View? = null,
    private val heightFraction: Float = 1f,
    private val parentSheet: RoundedBottomSheet? = null,
    @StyleRes theme: Int = R.style.ThemeOverlay_NekoPro_BottomChoiceSheet,
    private val editorDetents: Boolean = false,
    private val alwaysExpanded: Boolean = false,
) : AppCompatDialog(activity, theme) {
    private val sideMargin = activity.resources.getDimensionPixelSize(R.dimen.settings_card_inset)
    private val bottomMargin = activity.resources.getDimensionPixelSize(R.dimen.settings_card_gap)
    private val screenPosition = IntArray(2)
    private val anchorRect = Rect()
    private var sheetInsets = WindowInsetsCompat.CONSUMED
    private var allowDismiss = true
    private var manualExpansion = false
    private var editingWithIme = false
    private var expansion = if (alwaysExpanded) 1f else 0f
    private var detentTarget = expansion
    private var detentAnimator: ValueAnimator? = null
    private var animatedIme: WindowInsetsCompat? = null
    private var imeAnimation: WindowInsetsAnimationCompat? = null
    protected val panel = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        background = editorShape(
            activity.editorColor(R.color.pre26_card_surface),
            resources.getDimension(R.dimen.ui_unified_card_radius),
        )
        clipToOutline = true
        isFocusableInTouchMode = true
        // Keep touches in the sheet, including its padding, out of the backdrop.
        isClickable = true
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val parentScrimAlpha = parentSheet?.let { parent ->
        val percent = parent.context.resources.getInteger(R.integer.dialog_backdrop_dim_percent)
        (255 * percent / 100f).roundToInt()
    } ?: 0
    private val parentScrim = parentSheet?.let { ColorDrawable(Color.BLACK).apply { alpha = 0 } }
    private val resizeScrim = View.OnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
        parentScrim?.setBounds(0, 0, view.width, view.height)
    }
    private var parentScrimShown = false
    private var parentScrimAttached = false
    private var parentScrimAnimator: ValueAnimator? = null
    private var parentLift = 0
    private val backdrop: FrameLayout = object : FrameLayout(activity) {
        private val anchorLayout = ViewTreeObserver.OnGlobalLayoutListener { requestLayout() }
        private var parentTree: ViewTreeObserver? = null

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            // Ancestor layout (e.g. hiding the editor's IME) can move the row without resizing it.
            parentTree = parentSheet?.panel?.viewTreeObserver?.also { it.addOnGlobalLayoutListener(anchorLayout) }
            showParentScrim(windowVisibility == View.VISIBLE)
        }

        override fun onWindowVisibilityChanged(visibility: Int) {
            super.onWindowVisibilityChanged(visibility)
            showParentScrim(visibility == View.VISIBLE && isAttachedToWindow)
        }

        override fun onDetachedFromWindow() {
            parentTree?.takeIf { it.isAlive }?.removeOnGlobalLayoutListener(anchorLayout)
            parentTree = null
            showParentScrim(false)
            detentAnimator?.cancel()
            detentAnimator = null
            animatedIme = null
            imeAnimation = null
            editingWithIme = false
            manualExpansion = false
            expansion = if (alwaysExpanded) 1f else 0f
            detentTarget = expansion
            sheetInsets = WindowInsetsCompat.CONSUMED
            super.onDetachedFromWindow()
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            // Measure and place the card with the same margins. Changing parent padding
            // from a layout listener can clip children still positioned by the old pass.
            updatePanelMargins(this, MeasureSpec.getSize(heightMeasureSpec))
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }

    init {
        supportRequestWindowFeature(Window.FEATURE_NO_TITLE)
        setTitle(title)
        window?.let { window ->
            window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                window.isNavigationBarContrastEnforced = false
            }
            WindowCompat.setDecorFitsSystemWindows(window, false)
            @Suppress("DEPRECATION") // API 21–29 infer the IME inset from adjustResize.
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
            WindowCompat.getInsetsController(window, window.decorView).apply {
                val hostBars = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
                isAppearanceLightStatusBars = hostBars.isAppearanceLightStatusBars
                isAppearanceLightNavigationBars = hostBars.isAppearanceLightNavigationBars
            }
        }
        backdrop.addView(panel, FrameLayout.LayoutParams(-1, -1, Gravity.BOTTOM))
        backdrop.setOnClickListener { if (allowDismiss) cancel() }
        backdrop.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        ViewCompat.setOnApplyWindowInsetsListener(backdrop) { view, insets ->
            if (sheetInsets != insets) {
                sheetInsets = insets
                if (editorDetents) updateEditorIme(insets)
                view.requestLayout()
            }
            insets
        }
        if (editorDetents) observeEditorImeAnimation()
        setContentView(backdrop)
        panel.requestFocus()
        withDialogBackdrop()
    }

    override fun onStart() {
        super.onStart()
        window?.setLayout(-1, -1)
        ViewCompat.requestApplyInsets(backdrop)
    }

    protected fun allowClosing(enabled: Boolean) {
        allowDismiss = enabled
        setCancelable(enabled)
    }

    protected fun onEditorHeaderFling(velocity: Float) {
        if (!allowDismiss) return
        val threshold = context.editorDp(LargeEditorDetents.HEADER_FLING_DP_PER_SECOND)
        if (alwaysExpanded) {
            if (velocity > threshold && !editingWithIme) cancel()
            return
        }
        if (velocity < -threshold) {
            if (!editingWithIme) {
                manualExpansion = true
                animateEditorDetent()
            }
        } else if (velocity > threshold && !editingWithIme) {
            if (manualExpansion) {
                manualExpansion = false
                animateEditorDetent()
            } else {
                cancel()
            }
        }
    }

    private fun updateEditorIme(insets: WindowInsetsCompat) {
        val visible = insets.isVisible(WindowInsetsCompat.Type.ime())
        if (editingWithIme == visible) return
        editingWithIme = visible
        // A keyboard session always returns the sheet to its initial frame when it ends.
        manualExpansion = false
        animateEditorDetent()
    }

    private fun animateEditorDetent() {
        val target = if (alwaysExpanded || editingWithIme || manualExpansion) 1f else 0f
        if (target == detentTarget) return
        detentTarget = target
        detentAnimator?.cancel()
        detentAnimator = ValueAnimator.ofFloat(expansion, target).apply {
            duration = LargeEditorDetents.MOVE_MS
            interpolator = AnimationUtils.loadInterpolator(context, R.interpolator.large_editor_ease_out_cubic)
            addUpdateListener {
                expansion = it.animatedValue as Float
                backdrop.requestLayout()
            }
            start()
        }
    }

    private fun observeEditorImeAnimation() {
        ViewCompat.setWindowInsetsAnimationCallback(backdrop, object : WindowInsetsAnimationCompat.Callback(
            DISPATCH_MODE_CONTINUE_ON_SUBTREE,
        ) {
            override fun onPrepare(animation: WindowInsetsAnimationCompat) {
                if (animation.typeMask and WindowInsetsCompat.Type.ime() == 0) return
                imeAnimation = animation
                // onApplyWindowInsets will send the target before the first animated frame.
                if (animatedIme == null) animatedIme = sheetInsets
            }

            override fun onProgress(
                insets: WindowInsetsCompat, runningAnimations: MutableList<WindowInsetsAnimationCompat>,
            ): WindowInsetsCompat {
                if (runningAnimations.any { it === imeAnimation } && animatedIme != insets) {
                    animatedIme = insets
                    backdrop.requestLayout()
                }
                return insets
            }

            override fun onEnd(animation: WindowInsetsAnimationCompat) {
                if (animation !== imeAnimation) return
                imeAnimation = null
                animatedIme = null
                backdrop.requestLayout()
            }
        })
    }

    fun showNotice(@StringRes message: Int) = showNotice(context.getText(message))

    fun showNotice(message: CharSequence) {
        if (isShowing) Snackbar.make(backdrop, message, Snackbar.LENGTH_SHORT).useCardSurface().show()
    }

    private fun showParentScrim(show: Boolean) {
        val parentPanel = parentSheet?.panel ?: return
        val scrim = parentScrim ?: return
        if (parentScrimShown == show) return
        parentScrimShown = show
        parentScrimAnimator?.cancel()
        if (show && !parentScrimAttached) {
            parentScrimAttached = true
            scrim.alpha = 0
            scrim.setBounds(0, 0, parentPanel.width, parentPanel.height)
            parentPanel.overlay.add(scrim)
            parentPanel.addOnLayoutChangeListener(resizeScrim)
        }
        fun remove() {
            parentScrimAttached = false
            parentPanel.removeOnLayoutChangeListener(resizeScrim)
            parentPanel.overlay.remove(scrim)
        }
        if (!show) liftParent(0)
        if (!parentPanel.isAttachedToWindow) { remove(); return }
        val target = if (show) parentScrimAlpha else 0
        if (!parentPanel.context.motionEnabled()) {
            scrim.alpha = target
            if (!show) remove()
            return
        }
        if (scrim.alpha == target) {
            if (!show) remove()
            return
        }
        parentScrimAnimator = ValueAnimator.ofInt(scrim.alpha, target).apply {
            duration = 180L
            addUpdateListener { scrim.alpha = it.animatedValue as Int }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    if (parentScrimAnimator === animation) parentScrimAnimator = null
                    if (!parentScrimShown && scrim.alpha == 0) remove()
                }
            })
            start()
        }
    }

    private fun liftParent(pixels: Int) {
        if (parentLift == pixels) return
        parentSheet?.panel?.translationY = -pixels.toFloat()
        parentLift = pixels
    }

    private fun updatePanelMargins(container: View, height: Int) {
        val bars = sheetInsets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
        val ime = (animatedIme ?: sheetInsets).getInsets(WindowInsetsCompat.Type.ime())
        if (editorDetents) {
            val frame = LargeEditorDetents.frame(
                height = height,
                safeTop = bars.top,
                bottomOcclusion = maxOf(ime.bottom, bars.bottom),
                floatInset = context.editorDp(LargeEditorDetents.FLOAT_DP),
                headerHeight = maxOf(panel.getChildAt(1)?.measuredHeight ?: 0, context.editorDp(48)) + context.editorDp(30),
                expansion = expansion,
            )
            (panel.layoutParams as FrameLayout.LayoutParams).setMargins(
                bars.left + frame.floatInset, frame.top, bars.right + frame.floatInset, frame.floatInset,
            )
            if (panel.paddingBottom != frame.bottomPadding) panel.setPadding(0, 0, 0, frame.bottomPadding)
            return
        }
        val bottom = maxOf(ime.bottom, bars.bottom) + bottomMargin
        val safeTop = bars.top + bottomMargin
        val anchorBottom = anchor?.takeIf { it.isVisible && it.isShown && it.height > 0 }?.let {
            // A manager row can be partly clipped by its details scroller on short screens.
            val bottom = when {
                parentSheet == null -> it.height
                it.getLocalVisibleRect(anchorRect) -> anchorRect.bottom
                else -> return@let null
            }
            container.getLocationOnScreen(screenPosition)
            val windowTop = screenPosition[1]
            it.getLocationOnScreen(screenPosition)
            val measured = screenPosition[1] + bottom - windowTop
            if (parentSheet == null || height <= 0 || !parentScrimShown) measured else {
                // Lift the dimmed parent just enough to leave room for both a readable
                // candidate list and its fixed controls, without covering its action row.
                val availableBottom = height - maxOf(ime.bottom, bars.bottom) - bottomMargin
                val minimum = context.editorDp(224)
                val unshifted = measured + parentLift
                parentSheet.panel.getLocationOnScreen(screenPosition)
                val parentTop = screenPosition[1] - windowTop + parentLift
                val lift = (unshifted + bottomMargin + minimum - availableBottom)
                    .coerceIn(0, (parentTop - safeTop).coerceAtLeast(0))
                liftParent(lift)
                unshifted - lift
            }
        } ?: (bars.top + context.editorDp(56))
        var top = maxOf(anchorBottom + bottomMargin, safeTop)
        if (height > 0) {
            val available = (height - bottom - safeTop).coerceAtLeast(0)
            // Nested sheets may have less room below the new first detent.
            val minimum = minOf(context.editorDp(if (parentSheet != null) 96 else 168), available)
            val preferred = (available * heightFraction).roundToInt()
            top = maxOf(top, safeTop + available - preferred)
                .coerceAtMost(safeTop + available - minimum)
        }
        (panel.layoutParams as FrameLayout.LayoutParams).setMargins(
            bars.left + sideMargin, top, bars.right + sideMargin, bottom,
        )
    }
}

/** Buttons keep the native dialog IDs used by accessibility and the upgrade smoke test. */
internal class BottomChoiceSheet(
    activity: AppCompatActivity,
    @StringRes title: Int,
    rows: View,
    subtitle: CharSequence? = null,
    anchor: View? = null,
    heightFraction: Float = 0.62f,
    @StringRes confirmLabel: Int = 0,
    parentSheet: RoundedBottomSheet? = null,
    onClear: (() -> Unit)? = null,
    onSmart: (() -> Unit)? = null,
    useLargeEditorMotion: Boolean = false,
    onConfirm: () -> Unit = {},
) : RoundedBottomSheet(
    activity, title, anchor, heightFraction, parentSheet,
    theme = if (useLargeEditorMotion) R.style.ThemeOverlay_NekoPro_LargeEditorSheet
        else R.style.ThemeOverlay_NekoPro_BottomChoiceSheet,
) {
    private val inset = activity.resources.getDimensionPixelSize(R.dimen.settings_card_heading_inset)
    val confirmButton = confirmLabel.takeIf { it != 0 }?.let {
        action(android.R.id.button1, it, R.attr.buttonBarPositiveButtonStyle) {
            onConfirm()
            dismiss()
        }
    }

    init {
        panel.addView(activity.editorTitle(title).apply {
            gravity = Gravity.START
            setPaddingRelative(inset, activity.editorDp(16), inset, activity.editorDp(6))
        }, LinearLayout.LayoutParams(-1, -2))
        if (subtitle != null) panel.addView(AppCompatTextView(activity).apply {
            text = subtitle
            setTextColor(activity.editorColor(R.color.surge_text_secondary))
            setPaddingRelative(inset, 0, inset, activity.editorDp(8))
        }, LinearLayout.LayoutParams(-1, -2))
        panel.addView(NestedScrollView(activity).apply {
            id = R.id.large_editor_candidate_list
            isVerticalScrollBarEnabled = true
            addView(rows, FrameLayout.LayoutParams(-1, -2))
        }, LinearLayout.LayoutParams(-1, 0, 1f))
        val actions = buildList {
            add(action(android.R.id.button2, android.R.string.cancel, R.attr.buttonBarNegativeButtonStyle) { dismiss() })
            onClear?.let { add(action(R.id.dns_candidate_clear, R.string.clear, R.attr.buttonBarNegativeButtonStyle, it)) }
            onSmart?.let { add(action(R.id.dns_candidate_smart, R.string.group_dns_candidates_smart, R.attr.buttonBarNegativeButtonStyle, it)) }
            confirmButton?.let(::add)
        }
        val actionBar = if (actions.size > 2) CandidateActionBar(activity, actions) else {
            ButtonBarLayout(activity, null).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.END or Gravity.CENTER_VERTICAL
                actions.forEach { addView(it) }
            }
        }
        val vertical = activity.editorDp(4)
        actionBar.setPaddingRelative(inset, vertical, inset, vertical)
        panel.addView(actionBar, LinearLayout.LayoutParams(-1, -2))
    }

    private fun action(id: Int, @StringRes label: Int, style: Int, click: () -> Unit) =
        MaterialButton(context, null, style).apply {
            this.id = id
            setText(label)
            isAllCaps = false
            minimumHeight = context.editorDp(48)
            layoutParams = LinearLayout.LayoutParams(-2, -2)
            setOnClickListener { if (isEnabled) click() }
        }
}

/** Keep all candidate actions reachable at 320dp and with larger system text. */
private class CandidateActionBar(context: Context, private val actions: List<MaterialButton>) : LinearLayout(context) {
    private fun actionRow() = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    private val first = actionRow()
    private val second = actionRow()
    private var stacked = false

    init {
        orientation = VERTICAL
        addView(first, LayoutParams(-1, -2))
        addView(second, LayoutParams(-1, -2))
        second.visibility = GONE
        actions.forEach { button ->
            button.minWidth = context.editorDp(48)
            button.minimumWidth = context.editorDp(48)
            button.setSingleLine(false)
            button.setHorizontallyScrolling(false)
            button.minLines = 1
            button.maxLines = Int.MAX_VALUE
            button.ellipsize = null
            val padding = context.editorDp(6)
            button.setPaddingRelative(padding, button.paddingTop, padding, button.paddingBottom)
            first.addView(button, LayoutParams(0, -2, 1f))
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        val widest = actions.maxOf { button -> button.measure(free, free); button.measuredWidth }
        // Each action gets an equal share. A long label can require stacking even if the sum fits.
        val wrap = MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED &&
            widest * actions.size > MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
        if (wrap != stacked) {
            stacked = wrap
            val from = if (wrap) first else second
            val to = if (wrap) second else first
            actions.drop((actions.size + 1) / 2).forEach { button ->
                from.removeView(button)
                to.addView(button, LayoutParams(0, -2, 1f))
            }
            second.visibility = if (wrap) VISIBLE else GONE
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}

internal class LargeEditorSheet(
    activity: AppCompatActivity,
    @StringRes title: Int,
    anchor: View?,
    @DrawableRes secondaryIcon: Int? = null,
    @StringRes secondaryLabel: Int = 0,
    centerTitle: Boolean = false,
    alwaysExpanded: Boolean = false,
    headerActions: View? = null,
) : RoundedBottomSheet(activity, title, anchor, theme = R.style.ThemeOverlay_NekoPro_LargeEditorSheet,
    editorDetents = true, alwaysExpanded = alwaysExpanded,
) {
    private val ink = activity.editorColor(R.color.surge_text_primary)
    private val inset = activity.editorDp(16)
    private val buttonSize = activity.editorDp(48)
    val close = activity.editorIcon(R.drawable.ic_topbar_close, R.string.large_editor_close)
    val trash = activity.editorIcon(R.drawable.ic_action_delete, R.string.large_editor_clear_draft,
        tint = activity.editorColor(R.color.large_editor_trash))
    val secondary = secondaryIcon?.let { activity.editorIcon(it, secondaryLabel) }
    val save = activity.editorIcon(R.drawable.ic_action_done, R.string.save)
    val input = SheetEditText(activity).apply {
        id = R.id.large_editor_input
        isSaveEnabled = false // The caller owns draft content and rehydration.
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        setSingleLine(false)
        setHorizontallyScrolling(false)
        isVerticalScrollBarEnabled = false // A draggable theme-colored thumb is drawn by SheetEditText.
        gravity = Gravity.TOP or Gravity.START
        textSize = 18f
        setTextColor(ink)
        background = activity.largeEditorInputOutline()
        supportBackgroundTintList = null
        backgroundTintList = null
        // Keep only enough space for the thumb; the rest of the field is available for text.
        setPadding(activity.editorDp(10), activity.editorDp(12), thumbInset, activity.editorDp(12))
    }

    init {
        panel.addView(EditorDragHeader(activity, ::onEditorHeaderFling).apply {
            isClickable = true
            addView(View(activity).apply {
                background = editorShape(activity.editorColor(R.color.surge_text_secondary), activity.editorDp(2).toFloat())
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, FrameLayout.LayoutParams(activity.editorDp(28), activity.editorDp(4), Gravity.CENTER))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(-1, activity.editorDp(12)))
        val titleView = activity.editorTitle(title)
        val gap = activity.editorDp(2)
        val startReserve = 2 * buttonSize + gap
        val endReserve = (if (secondary == null) buttonSize else 2 * buttonSize) + gap
        val titleParams = FrameLayout.LayoutParams(-1, -2, Gravity.START or Gravity.CENTER_VERTICAL).apply {
            if (!centerTitle) {
                marginStart = startReserve
                marginEnd = endReserve
            }
        }
        val startParams = FrameLayout.LayoutParams(-2, -2, Gravity.START or Gravity.CENTER_VERTICAL)
        val endParams = FrameLayout.LayoutParams(-2, -2, Gravity.END or Gravity.CENTER_VERTICAL)
        panel.addView(object : EditorDragHeader(activity, ::onEditorHeaderFling) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                if (centerTitle) {
                    val reserve = maxOf(startReserve, endReserve)
                    val width = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
                    val stacked = width - 2 * reserve < activity.editorDp(96)
                    // Reserve the wider side on both ends. On narrow cards the title gets its own row.
                    val titleInset = if (stacked) activity.editorDp(8) else reserve
                    val vertical = if (stacked) Gravity.TOP else Gravity.CENTER_VERTICAL
                    titleParams.setMargins(titleInset, if (stacked) buttonSize else 0, titleInset, 0)
                    titleParams.gravity = Gravity.START or vertical
                    startParams.gravity = Gravity.START or vertical
                    endParams.gravity = Gravity.END or vertical
                }
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            }
        }.apply {
            val sidePadding = activity.editorDp(4)
            minimumHeight = buttonSize
            isClickable = true
            setPaddingRelative(sidePadding, 0, sidePadding, 0)
            if (headerActions != null) {
                // Use remaining width for the title; custom actions need not be icon-sized.
                addView(LinearLayout(activity).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    addView(close, buttonSize, buttonSize)
                    addView(titleView, LinearLayout.LayoutParams(0, -2, 1f))
                    addView(headerActions)
                }, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER_VERTICAL))
            } else {
                addView(titleView, titleParams)
                addView(LinearLayout(activity).apply {
                    addView(close, LinearLayout.LayoutParams(buttonSize, buttonSize))
                    addView(trash, LinearLayout.LayoutParams(buttonSize, buttonSize))
                }, startParams)
                addView(LinearLayout(activity).apply {
                    secondary?.let { addView(it, LinearLayout.LayoutParams(buttonSize, buttonSize)) }
                    addView(save, LinearLayout.LayoutParams(buttonSize, buttonSize))
                }, endParams)
            }
        }, LinearLayout.LayoutParams(-1, -2))
        panel.addView(input, LinearLayout.LayoutParams(-1, 0, 1f).apply {
            val textInset = activity.editorDp(8)
            setMargins(textInset, activity.editorDp(10), textInset, activity.editorDp(8))
        })
        close.setOnClickListener { cancel() }
    }

    fun setDismissEnabled(enabled: Boolean) {
        allowClosing(enabled)
        close.isEnabled = enabled
    }

    fun endEditing() {
        if (!input.hasFocus()) return
        ViewCompat.getWindowInsetsController(input)?.hide(WindowInsetsCompat.Type.ime())
        panel.requestFocus()
    }

    fun replaceDraft(text: String, cursor: Int = 0) {
        input.setText(text)
        input.setSelection(cursor.coerceIn(0, text.length))
        input.resetScroll()
    }

    /** Non-editor sheets own the entire available body, not the half-height editor details slot. */
    fun setBody(body: View) {
        input.visibility = View.GONE
        panel.addView(body, LinearLayout.LayoutParams(-1, 0, 1f).apply {
            setMargins(inset, context.editorDp(8), inset, context.editorDp(8))
        })
    }

    /** Allow manager controls to scroll on compact screens while leaving room for the editor. */
    fun setDetails(details: View) {
        val scroll = NestedScrollView(context).apply {
            isFillViewport = false
            addView(details)
        }
        panel.addView(scroll, panel.indexOfChild(input), LinearLayout.LayoutParams(-1, -2).apply {
            marginStart = inset
            marginEnd = inset
            topMargin = context.editorDp(8)
        })
        // Global layout also covers detail rows changing height when tabs switch.
        scroll.viewTreeObserver.addOnGlobalLayoutListener {
            val available = panel.height - panel.paddingBottom - buttonSize
            val preferred = details.height.takeIf { it > 0 } ?: return@addOnGlobalLayoutListener
            val height = minOf(preferred, (available / 2).coerceAtLeast(0))
            if (scroll.layoutParams.height != height) {
                scroll.layoutParams = scroll.layoutParams.apply { this.height = height }
            }
        }
    }
}

/** Only the handle and toolbar track vertical flings; buttons retain ordinary taps. */
private open class EditorDragHeader(context: Context, onFling: (Float) -> Unit) : FrameLayout(context) {
    private var dragging = false
    private var startX = 0f
    private var startY = 0f
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val detector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onFling(e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float): Boolean {
            if (dragging && kotlin.math.abs(velocityY) > kotlin.math.abs(velocityX)) onFling(velocityY)
            return dragging
        }
    })

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        detector.onTouchEvent(event)
        return super.dispatchTouchEvent(event)
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragging = false
                startX = event.x
                startY = event.y
            }
            MotionEvent.ACTION_MOVE -> updateDrag(event)
        }
        return dragging
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_MOVE) updateDrag(event)
        if (dragging && event.actionMasked == MotionEvent.ACTION_UP) {
            // Clear the pressed state without firing a click after the fling.
            val cancel = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }
            super.onTouchEvent(cancel)
            cancel.recycle()
            return true
        }
        return super.onTouchEvent(event)
    }

    private fun updateDrag(event: MotionEvent) {
        val dy = kotlin.math.abs(event.y - startY)
        if (dy > touchSlop && dy > kotlin.math.abs(event.x - startX)) dragging = true
    }
}

internal fun Context.largeEditorInputOutline() =
    editorShape(Color.TRANSPARENT, editorDp(16).toFloat()).apply {
        setStroke(editorDp(1), editorColor(R.color.large_editor_input_outline))
    }

/** Keep Android in charge of all text gestures. Only the thumb claims its own touch stream. */
internal class SheetEditText(context: Context) : AppCompatEditText(context) {
    private val viewport get() = (height - compoundPaddingTop - compoundPaddingBottom).coerceAtLeast(0)
    private val maxScroll get() = ((layout?.height ?: 0) - viewport).coerceAtLeast(0)
    private val thumb = EditorScrollThumb(
        host = this,
        trackTop = { compoundPaddingTop },
        viewport = { viewport },
        maxScroll = { maxScroll },
        scrollOffset = { scrollY },
        scrollTo = { scrollTo(0, it) },
        edgeInsetDp = 4, // Keep clear of the rounded outline, including the focused stroke.
    )
    val accent get() = thumb.accent
    val thumbInset get() = thumb.contentInset
    private val scroller = OverScroller(context)
    private val touchConfig = ViewConfiguration.get(context)
    private var velocity: VelocityTracker? = null
    private var nativeScroll = false
    private var flingActive = false

    override fun onSelectionChanged(selStart: Int, selEnd: Int) {
        super.onSelectionChanged(selStart, selEnd)
        if (flingActive) stopFling()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        thumb.draw(canvas, scrollX, scrollY)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val action = event.actionMasked
        if (action == MotionEvent.ACTION_DOWN) {
            stopFling()
            resetVelocity()
        }
        if (thumb.onTouchEvent(event)) return true
        if (action == MotionEvent.ACTION_DOWN && isEnabled && maxScroll > 0) {
            velocity = VelocityTracker.obtain()
        }

        // Observe native document movement to add inertia at release. Passing the entire stream to
        // TextView lets insertion, long press, and selection take priority over document scrolling.
        if (action == MotionEvent.ACTION_POINTER_DOWN) resetVelocity()
        velocity?.addMovement(event)
        val beforeY = scrollY
        val start = selectionStart
        val end = selectionEnd
        val softInputOnFocus = showSoftInputOnFocus
        val suppressIme = action == MotionEvent.ACTION_UP && nativeScroll && softInputOnFocus
        if (suppressIme) showSoftInputOnFocus = false
        val handled = try {
            super.onTouchEvent(event)
        } finally {
            if (suppressIme) showSoftInputOnFocus = true
        }
        when (action) {
            MotionEvent.ACTION_MOVE -> if (velocity != null) {
                if (start != selectionStart || end != selectionEnd || hasSelection()) resetVelocity()
                else if (beforeY != scrollY) nativeScroll = true
            }
            MotionEvent.ACTION_UP -> {
                velocity?.takeIf { nativeScroll }?.let {
                    it.computeCurrentVelocity(1000, touchConfig.scaledMaximumFlingVelocity.toFloat())
                    val speed = -it.yVelocity
                    if (kotlin.math.abs(speed) >= touchConfig.scaledMinimumFlingVelocity) {
                        scroller.fling(0, scrollY, 0, speed.roundToInt(), 0, 0, 0, maxScroll)
                        flingActive = true
                        postInvalidateOnAnimation()
                    }
                }
                resetVelocity()
            }
            MotionEvent.ACTION_CANCEL -> resetVelocity()
        }
        return handled
    }


    override fun computeScroll() {
        super.computeScroll()
        if (!flingActive) return
        if (!scroller.computeScrollOffset()) {
            flingActive = false
            return
        }
        scrollTo(0, scroller.currY.coerceIn(0, maxScroll))
        postInvalidateOnAnimation()
    }

    override fun onDetachedFromWindow() {
        resetVelocity()
        stopFling()
        thumb.detach()
        super.onDetachedFromWindow()
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (!hasWindowFocus) thumb.reset()
    }

    private fun resetVelocity() {
        velocity?.recycle()
        velocity = null
        nativeScroll = false
    }

    private fun stopFling() {
        scroller.forceFinished(true)
        flingActive = false
    }

    fun resetScroll() {
        stopFling()
        scrollTo(0, 0)
    }
}

internal fun Context.editorDp(dp: Int): Int = (dp * resources.displayMetrics.density).roundToInt()

internal fun Context.editorColor(id: Int): Int = ContextCompat.getColor(this, id)

internal fun editorShape(color: Int, radius: Float) = GradientDrawable().apply {
    setColor(color)
    cornerRadius = radius
}

internal fun Context.editorCapsule() = editorShape(editorColor(R.color.vpn_bar_panel), editorDp(30).toFloat())

internal fun Context.editorTitle(@StringRes title: Int) = AppCompatTextView(this).apply {
    setText(title)
    TextViewCompat.setTextAppearance(this, R.style.TextAppearance_NekoPro_ToolbarTitle)
    maxLines = 2
    ellipsize = TextUtils.TruncateAt.END
    gravity = Gravity.CENTER
    ViewCompat.setAccessibilityHeading(this, true)
}

internal fun Context.editorActionTint(ink: Int = editorColor(R.color.large_editor_action_text)) = ColorStateList(
    arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
    intArrayOf(ColorUtils.setAlphaComponent(ink, 97), ink),
)

internal fun Context.editorIcon(
    @DrawableRes icon: Int,
    @StringRes label: Int,
    capsule: Boolean = false,
    tint: Int = editorColor(R.color.large_editor_action_text),
) = AppCompatImageButton(this).apply {
    val ink = tint
    setImageResource(icon)
    supportImageTintList = context.editorActionTint(ink)
    contentDescription = getString(label)
    setPadding(editorDp(12), editorDp(12), editorDp(12), editorDp(12))
    background = RippleDrawable(
        ColorStateList.valueOf(ColorUtils.setAlphaComponent(ink, 30)),
        if (capsule) editorCapsule() else null,
        editorShape(Color.WHITE, editorDp(30).toFloat()),
    )
    isFocusable = true
}
