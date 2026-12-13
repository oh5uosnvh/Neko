package moe.matsuri.nb4a.ui

import android.content.Context
import android.content.DialogInterface
import android.text.InputType
import android.util.AttributeSet
import android.widget.EditText
import android.widget.FrameLayout
import androidx.preference.Preference
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.ui.PageTransitionTiming
import io.nekohasekai.sagernet.widget.withPreferenceMotion

class PageTransitionPreference @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) :
    Preference(context, attrs) {
    init {
        summaryProvider = SummaryProvider<PageTransitionPreference> {
            val duration = DataStore.pageTransitionDurationMs
            context.getString(R.string.ui_page_transition_summary, duration)
        }
    }

    override fun onClick() {
        val input = EditText(context).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setSingleLine(true)
            contentDescription = title
            setText(DataStore.pageTransitionDurationMs.toString())
            setSelection(text.length)
        }
        val inset = (24 * context.resources.displayMetrics.density).toInt()
        val content = FrameLayout(context).apply {
            setPaddingRelative(inset, 0, inset, 0)
            addView(input, FrameLayout.LayoutParams(-1, -2))
        }
        val help = context.getString(R.string.ui_page_transition_help,
            PageTransitionTiming.MIN_MS, PageTransitionTiming.MAX_MS, PageTransitionTiming.STEP_MS)
        val dialog = MaterialAlertDialogBuilder(context).setTitle(title)
            .setMessage(help).setView(content)
            .setPositiveButton(R.string.save, null)
            .setNegativeButton(android.R.string.cancel, null).create().withPreferenceMotion()
        dialog.setOnShowListener {
            dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
                val value = PageTransitionTiming.parse(input.text.toString())
                if (value == null) {
                    input.error = help
                } else if (callChangeListener(value)) {
                    DataStore.pageTransitionDurationMs = value
                    notifyChanged()
                    dialog.dismiss()
                }
            }
        }
        dialog.show()
    }
}
