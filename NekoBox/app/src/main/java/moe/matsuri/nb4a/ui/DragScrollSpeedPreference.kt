package moe.matsuri.nb4a.ui

import io.nekohasekai.sagernet.widget.withPreferenceMotion
import android.content.Context
import android.text.InputType
import android.util.AttributeSet
import android.widget.EditText
import androidx.preference.Preference
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.ui.DragScrollPolicy
import java.util.Locale

/** pre26 decimal drag preference, with validation kept visible instead of silently dismissing. */
class DragScrollSpeedPreference @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) :
    Preference(context, attrs) {
    private fun display(value: Float) = String.format(Locale.US, "%.1f", value)
    init {
        isIconSpaceReserved = false
        summaryProvider = SummaryProvider<DragScrollSpeedPreference> {
            context.getString(R.string.ui_unified_drag_speed_summary, display(DataStore.dragScrollSpeed))
        }
    }
    override fun onClick() {
        val input = EditText(context).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            setText(display(DataStore.dragScrollSpeed))
            setSelection(text.length)
        }
        val padding = (24 * context.resources.displayMetrics.density).toInt()
        val box = android.widget.FrameLayout(context).apply {
            setPadding(padding, 0, padding, 0)
            addView(input)
        }
        val dialog = MaterialAlertDialogBuilder(context).setTitle(title).setView(box)
            .setPositiveButton(R.string.save, null)
            .setNegativeButton(android.R.string.cancel, null).create().withPreferenceMotion()
        dialog.setOnShowListener {
            val save = dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE)
            val cancel = dialog.getButton(android.content.DialogInterface.BUTTON_NEGATIVE)
            val bar = save.parent as android.view.ViewGroup
            bar.removeAllViews()
            fun action(label: Int, click: () -> Unit) = com.google.android.material.button.MaterialButton(
                context, null, com.google.android.material.R.attr.buttonBarPositiveButtonStyle
            ).apply {
                setText(label)
                minWidth = 0
                minimumWidth = 0
                setPadding(0, paddingTop, 0, paddingBottom)
                setOnClickListener { click() }
            }
            val clear = action(R.string.clear) { input.text.clear() }
            val copy = action(R.string.action_copy) {
                io.nekohasekai.sagernet.SagerNet.trySetPrimaryClip(input.text.toString())
            }
            bar.setPadding(0, bar.paddingTop, 0, bar.paddingBottom)
            for (button in listOf(cancel, clear, copy, save)) {
                button.minWidth = 0
                button.minimumWidth = 0
                button.setPadding(0, button.paddingTop, 0, button.paddingBottom)
                button.setAllCaps(false)
                androidx.core.widget.TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(
                    button, 10, 14, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
                bar.addView(button, android.widget.LinearLayout.LayoutParams(0,
                    android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            }
            save.setOnClickListener {
                val value = DragScrollPolicy.parse(input.text.toString())
                if (value == null) {
                    input.error = context.getString(R.string.ui_unified_drag_speed_error)
                } else if (callChangeListener(display(value))) {
                    DataStore.dragScrollSpeed = value
                    notifyChanged()
                    dialog.dismiss()
                }
            }
        }
        dialog.show()
    }
    companion object {
        const val MIN_VALUE = DragScrollPolicy.MIN
        const val MAX_VALUE = DragScrollPolicy.MAX
        const val DEFAULT_VALUE = DragScrollPolicy.DEFAULT
    }
}
