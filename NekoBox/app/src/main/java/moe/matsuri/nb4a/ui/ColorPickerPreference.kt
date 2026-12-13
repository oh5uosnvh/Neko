package moe.matsuri.nb4a.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.InputFilter
import android.text.InputType
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.AppCompatEditText
import androidx.appcompat.widget.AppCompatImageButton
import androidx.core.content.ContextCompat
import androidx.core.content.res.TypedArrayUtils
import androidx.core.view.setPadding
import androidx.core.widget.doAfterTextChanged
import androidx.preference.Preference
import androidx.preference.PreferenceViewHolder
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.utils.Theme
import io.nekohasekai.sagernet.utils.ThemeColor
import io.nekohasekai.sagernet.widget.VpnToggle
import io.nekohasekai.sagernet.widget.withPreferenceMotion
import java.util.Locale
import kotlin.math.roundToInt

class ColorPickerPreference @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyle: Int = TypedArrayUtils.getAttr(
        context, androidx.preference.R.attr.editTextPreferenceStyle, android.R.attr.editTextPreferenceStyle,
    ),
) : Preference(context, attrs, defStyle) {
    private var openDialog: AlertDialog? = null
    internal var onThemeSaved: (() -> Unit)? = null

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        val frame = holder.findViewById(android.R.id.widget_frame) as LinearLayout
        val color = Theme.selectedColor(context, getPersistedInt(0))
        frame.removeAllViews()
        frame.addView(FrameLayout(context).apply {
            addView(View(context).apply {
                background = circle(color)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER))
        }, LinearLayout.LayoutParams(dp(36), dp(40)))
        frame.visibility = View.VISIBLE
    }

    override fun onClick() {
        // Older versions stored only the active color. Keep it as a swatch before switching.
        ThemeColor.customColor(getPersistedInt(0))?.let(::addCustomColor)
        showPalette()
    }

    override fun onDetached() {
        openDialog?.dismiss()
        openDialog = null
        super.onDetached()
    }

    private fun showPalette(initialSelection: Int = getPersistedInt(0), resetDraft: List<Int>? = null) {
        var selected = initialSelection
        val panelColor = color(R.color.vpn_bar_panel)
        val panelInk = color(R.color.vpn_bar_text)
        val presets = context.resources.getIntArray(R.array.material_colors)
        val selections = (resetDraft ?: customColors()) + (1..presets.size)
        fun presetIndex() = selected.takeIf { it in 1..presets.size } ?: Theme.PINK_SSR
        fun selectedColor() = ThemeColor.customColor(selected) ?: presets[presetIndex() - 1]
        val preview = preview(selectedColor(), ThemeColor.contrastingInk(selectedColor()))
        val body = dialogBody(preview)
        val grid = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val swatches = mutableListOf<Pair<Int, View>>()
        fun updateDraft() {
            val active = ThemeColor.customColor(selected) ?: presetIndex()
            swatches.forEach { (selection, swatch) ->
                val fill = ThemeColor.customColor(selection) ?: presets[selection - 1]
                val ink = ThemeColor.contrastingInk(fill)
                swatch.isSelected = selection == active
                swatch.background = swatchBackground(fill, ink, swatch.isSelected)
            }
            val fill = selectedColor()
            preview.setPreviewColor(fill, ThemeColor.contrastingInk(fill))
        }
        val add = AppCompatImageButton(context).apply {
            id = R.id.theme_color_add
            contentDescription = context.getString(R.string.custom_theme_color)
            setImageResource(R.drawable.ic_baseline_add_24)
            imageTintList = ColorStateList.valueOf(panelInk)
            setPadding(dp(9))
            background = swatchBackground(panelColor, panelInk)
            setOnClickListener {
                openDialog?.dismiss()
                showSpectrum(selectedColor()) { custom ->
                    if (custom != null && resetDraft == null) addCustomColor(custom)
                    val nextDraft = resetDraft?.let { (it + listOfNotNull(custom)).distinct() }
                    showPalette(custom ?: selected, nextDraft)
                }
            }
        }
        for (row in (listOf(0) + selections).chunked(4)) {
            grid.addView(LinearLayout(context).apply {
                row.forEach { selection ->
                    addView(FrameLayout(context).apply {
                        val swatch = if (selection == 0) add else View(context).apply {
                            val color = ThemeColor.customColor(selection) ?: presets[selection - 1]
                            tag = selection
                            isFocusable = true
                            contentDescription = hex(color)
                            setOnClickListener {
                                selected = selection
                                updateDraft()
                            }
                            swatches += selection to this
                        }
                        addView(swatch, FrameLayout.LayoutParams(dp(42), dp(42), Gravity.CENTER))
                    }, LinearLayout.LayoutParams(0, dp(50), 1f))
                }
                repeat(4 - row.size) { addView(View(context), LinearLayout.LayoutParams(0, 0, 1f)) }
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        updateDraft()
        body.addView(PickerScrollView(context, dp(204)).apply {
            id = R.id.theme_palette_scroll
            background = ContextCompat.getDrawable(context, R.drawable.bg_pre26_inset_field)
            clipToOutline = true
            setPadding(dp(4))
            addView(grid, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        val dialog = showDialog(MaterialAlertDialogBuilder(context).setTitle(title).setView(body)
            .setNeutralButton(android.R.string.cancel, null)
            .setNegativeButton(R.string.theme_color_reset, null).setPositiveButton(R.string.save, null))
        val cancel = dialog.getButton(AlertDialog.BUTTON_NEUTRAL)
        val reset = dialog.getButton(AlertDialog.BUTTON_NEGATIVE)
        (cancel.parent as? ViewGroup)?.takeIf { reset.parent === it }?.let { bar ->
            // Keep the spacer before Save rather than between Cancel and Reset.
            bar.removeView(reset)
            bar.addView(reset, bar.indexOfChild(cancel) + 1)
        }
        cancel.setOnClickListener { dialog.dismiss() }
        reset.setOnClickListener {
            dialog.dismiss()
            showPalette(0, emptyList())
        }
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { saveSelection(selected, resetDraft) }
    }

    private fun showSpectrum(initialColor: Int, backToPalette: (Int?) -> Unit) {
        val preview = preview(initialColor, ThemeColor.contrastingInk(initialColor))
        val spectrum = ThemeSpectrumView(context, initialColor).apply { id = R.id.theme_color_spectrum }
        val hexInput = AppCompatEditText(context).apply {
            id = R.id.theme_color_hex
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            filters = arrayOf(InputFilter.LengthFilter(7))
            isSingleLine = true
            setText(hex(initialColor))
            contentDescription = context.getString(R.string.theme_color_hex)
            setPadding(dp(10))
            background = ContextCompat.getDrawable(context, R.drawable.bg_pre26_inset_field)
        }
        val controls = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(spectrum, LinearLayout.LayoutParams(MATCH_PARENT, dp(190)))
            addView(hexInput, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(6) })
        }
        val body = dialogBody(preview).apply {
            isFocusableInTouchMode = true
            addView(ScrollView(context).apply {
                addView(controls, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            requestFocus()
        }
        var updatingHex = false
        spectrum.onColorChanged = { color ->
            preview.setPreviewColor(color, ThemeColor.contrastingInk(color))
            updatingHex = true
            hexInput.setText(hex(color))
            hexInput.setSelection(hexInput.length())
            updatingHex = false
        }
        hexInput.doAfterTextChanged { text ->
            if (!updatingHex) parseHex(text)?.let { color ->
                hexInput.error = null
                spectrum.setColor(color)
                preview.setPreviewColor(color, ThemeColor.contrastingInk(color))
            }
        }
        val dialog = showDialog(MaterialAlertDialogBuilder(context).setTitle(R.string.custom_theme_color).setView(body)
            .setNeutralButton(android.R.string.cancel, null).setPositiveButton(R.string.theme_color_add_action, null))
        dialog.setOnCancelListener { backToPalette(null) }
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
            dialog.dismiss()
            backToPalette(null)
        }
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val color = parseHex(hexInput.text)
            if (color == null) hexInput.error = context.getString(R.string.theme_color_hex_error)
            else {
                dialog.dismiss()
                backToPalette(color)
            }
        }
    }

    private fun customColors(): List<Int> = ThemeColor.readPalette(
        preferenceDataStore?.getString(Key.APP_THEME_PALETTE, null)
            ?: sharedPreferences?.getString(Key.APP_THEME_PALETTE, null),
    )

    private fun addCustomColor(color: Int) {
        val colors = customColors()
        if (color in colors) return
        saveCustomColors(colors + color)
    }

    private fun saveCustomColors(colors: List<Int>) {
        val saved = if (colors.isEmpty()) null else ThemeColor.writePalette(colors)
        val store = preferenceDataStore
        if (store != null) store.putString(Key.APP_THEME_PALETTE, saved)
        else sharedPreferences?.edit()?.putString(Key.APP_THEME_PALETTE, saved)?.apply()
    }

    private fun showDialog(builder: AlertDialog.Builder): AlertDialog = builder.create().withPreferenceMotion().apply {
        openDialog = this
        setOnDismissListener { if (openDialog === this) openDialog = null }
        window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN or
            WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        show()
    }

    private fun saveSelection(selection: Int, resetDraft: List<Int>?) {
        if (selection == getPersistedInt(0)) {
            if (resetDraft != null) saveCustomColors(resetDraft)
            openDialog?.dismiss()
            return
        }
        if (!callChangeListener(selection) || !persistInt(selection)) return
        if (resetDraft != null) saveCustomColors(resetDraft)
        openDialog?.dismiss()
        notifyChanged()
        onThemeSaved?.invoke()
    }

    private fun dialogBody(preview: VpnToggle) = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(24), 0, dp(24), dp(8))
        addView(FrameLayout(context).apply {
            addView(preview, FrameLayout.LayoutParams(dp(64), dp(64), Gravity.CENTER))
        }, LinearLayout.LayoutParams(MATCH_PARENT, dp(100)))
    }

    private fun preview(fill: Int, ink: Int) = VpnToggle(context, preview = true).apply {
        id = R.id.theme_color_preview
        setPreviewColor(fill, ink)
    }

    private fun swatchBackground(fill: Int, ink: Int, checked: Boolean = false): RippleDrawable {
        val shape = circle(fill).apply { if (checked) setStroke(dp(2), ink) }
        return RippleDrawable(ColorStateList.valueOf((ink and 0xffffff) or 0x32000000), shape, null)
    }

    private fun circle(fill: Int) = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(fill)
    }

    private fun hex(color: Int) = String.format(Locale.ROOT, "#%06X", color and 0xffffff)

    private fun parseHex(value: CharSequence?): Int? = value?.toString()?.removePrefix("#")
        ?.takeIf { it.length == 6 && it.all { c -> c in '0'..'9' || c.uppercaseChar() in 'A'..'F' } }
        ?.toIntOrNull(16)?.let(ThemeColor::customSelection)

    private fun dp(value: Int) = (value * context.resources.displayMetrics.density).roundToInt()
    private fun color(id: Int) = ContextCompat.getColor(context, id)

    private class PickerScrollView(context: Context, private val maxHeight: Int) : ScrollView(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val limit = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) maxHeight
                else minOf(MeasureSpec.getSize(heightMeasureSpec), maxHeight)
            super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST))
        }
    }
}
