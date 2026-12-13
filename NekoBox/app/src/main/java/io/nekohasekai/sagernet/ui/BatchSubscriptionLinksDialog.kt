package io.nekohasekai.sagernet.ui

import android.app.Dialog
import android.os.Bundle
import android.text.InputFilter
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.LinearLayout
import androidx.appcompat.widget.AppCompatEditText
import androidx.core.os.bundleOf
import androidx.core.widget.TextViewCompat
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentManager
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.widget.withPreferenceMotion
import kotlin.math.roundToInt

internal class BatchSubscriptionLinksDialog : DialogFragment() {
    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val builder = MaterialAlertDialogBuilder(requireContext())
        val context = builder.context
        fun dp(value: Int) = (value * context.resources.displayMetrics.density).roundToInt()

        val input = AppCompatEditText(context).apply {
            setHint(R.string.batch_links_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI or
                InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            gravity = Gravity.TOP or Gravity.START
            minLines = 4
            maxLines = 7
            // A draft may contain access tokens; do not put it in view state or autofill.
            isSaveEnabled = false
            if (android.os.Build.VERSION.SDK_INT >= 26) importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            filters = arrayOf(InputFilter { source, start, end, dest, dstart, dend ->
                if (dest.length - (dend - dstart) + (end - start) > BatchSubscriptionLinks.MAX_INPUT_CHARS) {
                    // Reject the whole edit instead of silently saving a truncated URL.
                    post { error = context.getString(R.string.batch_links_too_long, BatchSubscriptionLinks.MAX_INPUT_CHARS) }
                    dest.subSequence(dstart, dend)
                } else null
            })
            doAfterTextChanged { error = null }
        }
        val actions = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPaddingRelative(dp(8), dp(4), dp(8), dp(8))
        }
        fun addAction(label: Int, onClick: (MaterialButton) -> Unit) {
            val button = MaterialButton(context, null, com.google.android.material.R.attr.buttonBarPositiveButtonStyle)
                .apply {
                    setText(label)
                    setAllCaps(false)
                    minWidth = 0
                    minimumWidth = 0
                    minHeight = dp(48)
                    setPaddingRelative(0, paddingTop, 0, paddingBottom)
                    setSingleLine(true)
                    TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(this, 10, 14, 1, TypedValue.COMPLEX_UNIT_SP)
                    setOnClickListener { onClick(this) }
                }
            actions.addView(button, LinearLayout.LayoutParams(0, -2, 1f))
        }
        addAction(android.R.string.cancel) { dismiss() }
        addAction(R.string.clear) { input.text?.clear(); input.error = null }
        addAction(R.string.batch_links_paste) {
            val clipboard = try { SagerNet.getClipboardText() } catch (_: SecurityException) { "" }
            when {
                clipboard.length > BatchSubscriptionLinks.MAX_INPUT_CHARS ->
                    input.error = context.getString(R.string.batch_links_too_long, BatchSubscriptionLinks.MAX_INPUT_CHARS)
                clipboard.isBlank() -> input.error = context.getString(R.string.clipboard_empty)
                else -> {
                    input.setText(clipboard)
                    input.setSelection(input.length())
                }
            }
        }
        addAction(R.string.save) { save ->
            val error = when (val result = BatchSubscriptionLinks.parse(input.text ?: "")) {
                is BatchSubscriptionLinks.Result.Valid -> {
                    val manager = parentFragmentManager
                    if (manager.isStateSaved) return@addAction
                    save.isEnabled = false
                    dismiss()
                    manager.setFragmentResult(KEY, bundleOf(LINKS to ArrayList(result.links)))
                    return@addAction
                }
                BatchSubscriptionLinks.Result.Empty -> getString(R.string.batch_links_empty)
                BatchSubscriptionLinks.Result.TooLong ->
                    getString(R.string.batch_links_too_long, BatchSubscriptionLinks.MAX_INPUT_CHARS)
                BatchSubscriptionLinks.Result.TooMany ->
                    getString(R.string.batch_links_too_many, BatchSubscriptionLinks.MAX_LINKS)
                is BatchSubscriptionLinks.Result.InvalidLine ->
                    getString(R.string.batch_links_invalid_line, result.line, BatchSubscriptionLinks.MAX_LINK_CHARS)
            }
            input.requestFocus()
            input.error = error
        }
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(12), 0, 0)
            isFocusableInTouchMode = true
            addView(input, LinearLayout.LayoutParams(-1, -2).apply {
                marginStart = dp(24)
                marginEnd = dp(24)
            })
            addView(actions, LinearLayout.LayoutParams(-1, -2))
            requestFocus()
        }
        return builder.setTitle(R.string.batch_links_title)
            .setView(content)
            .create().withPreferenceMotion().apply {
                window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
            }
    }

    companion object {
        const val KEY = "batch-subscription-links"
        const val LINKS = "links"

        fun show(manager: FragmentManager) {
            if (!manager.isStateSaved && manager.findFragmentByTag(KEY) == null) {
                BatchSubscriptionLinksDialog().showNow(manager, KEY)
            }
        }
    }
}
