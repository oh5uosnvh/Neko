package io.nekohasekai.sagernet.ui

import android.app.Dialog
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.AppCompatEditText
import androidx.appcompat.widget.AppCompatTextView
import androidx.core.os.bundleOf
import androidx.core.view.isVisible
import androidx.fragment.app.DialogFragment
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.group.SubscriptionUserAgentPolicy
import io.nekohasekai.sagernet.widget.ReferenceSwitch
import io.nekohasekai.sagernet.widget.withPreferenceMotion
import kotlin.math.roundToInt

/** Keeps edits local until Save, including when the dialog is recreated. */
internal class SubscriptionUserAgentDialog : DialogFragment() {
    private var overrideMask = 0
    private lateinit var custom: AppCompatEditText
    private var inherit = false

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val args = requireArguments()
        val group = args.getBoolean(GROUP)
        val globalMask = args.getInt(GLOBAL_MASK) and SubscriptionUserAgentPolicy.ALL_PRESETS_MASK
        val initialMask = args.getInt(MASK)
        inherit = savedInstanceState?.getBoolean(INHERIT) ?: (group && initialMask == INHERIT_GLOBAL)
        overrideMask = (savedInstanceState?.getInt(MASK) ?: if (inherit) globalMask else initialMask) and
            SubscriptionUserAgentPolicy.ALL_PRESETS_MASK

        val builder = MaterialAlertDialogBuilder(requireContext())
        val context = builder.context
        fun dp(value: Int) = (value * context.resources.displayMetrics.density).roundToInt()
        val rows = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPaddingRelative(dp(24), dp(8), dp(24), dp(8))
            isFocusableInTouchMode = true // Don't open the keyboard when the dialog appears.
        }
        fun switchRow(id: Int, title: String): ReferenceSwitch {
            val toggle = ReferenceSwitch(context).apply {
                this.id = id
                contentDescription = title
                isSaveEnabled = false // Restore the entire draft together below.
            }
            rows.addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(AppCompatTextView(context).apply {
                    text = title
                    maxLines = 3
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    textSize = 16f
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    setOnClickListener { toggle.performClick() }
                    isFocusable = false
                    setPaddingRelative(0, dp(8), dp(12), dp(8))
                }, LinearLayout.LayoutParams(0, -2, 1f))
                addView(toggle, LinearLayout.LayoutParams(dp(48), -2))
            })
            return toggle
        }
        val inheritSwitch = if (group) switchRow(R.id.ua_inherit, context.getString(R.string.ua_inherit_global)) else null
        val ids = mapOf(SubscriptionUserAgentPolicy.CLASH_VERGE_BIT to R.id.ua_clash_verge,
            SubscriptionUserAgentPolicy.NEKO_BOX_BIT to R.id.ua_neko_box)
        val switches = SubscriptionUserAgentPolicy.presets.map { preset ->
            val id = ids.getValue(preset.bit)
            preset.bit to switchRow(id, if (id == R.id.ua_neko_box) preset.userAgent else preset.label)
        }
        val defaultUaHint = AppCompatTextView(context).apply {
            setText(R.string.ua_custom_default)
            textSize = 12f
        }
        custom = AppCompatEditText(context).apply {
            id = R.id.ua_custom
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setSingleLine(true)
            setHint(R.string.ua_custom_hint)
            setText(savedInstanceState?.getString(CUSTOM) ?: args.getString(CUSTOM).orEmpty())
            isSaveEnabled = false
        }
        rows.addView(custom, LinearLayout.LayoutParams(-1, -2))
        rows.addView(defaultUaHint, LinearLayout.LayoutParams(-1, -2))
        val content = ScrollView(context).apply { addView(rows) }
        rows.requestFocus()

        fun updateCustomVisibility() {
            custom.isVisible = !inherit && overrideMask == 0
            defaultUaHint.isVisible = custom.isVisible
            if (!custom.isVisible) custom.error = null
        }
        var rendering = false
        fun render() {
            rendering = true
            val visibleMask = if (inherit) globalMask else overrideMask
            switches.forEach { (bit, switch) ->
                switch.isEnabled = !inherit
                switch.isChecked = visibleMask and bit != 0
            }
            rendering = false
            updateCustomVisibility()
        }
        inheritSwitch?.isChecked = inherit
        inheritSwitch?.setOnCheckedChangeListener { _, checked ->
            inherit = checked
            render()
        }
        switches.forEach { (bit, switch) ->
            switch.setOnCheckedChangeListener { _, checked ->
                if (!rendering) {
                    overrideMask = if (checked) overrideMask or bit else overrideMask and bit.inv()
                    updateCustomVisibility()
                }
            }
        }
        render()

        return builder.setTitle(R.string.ua_title).setView(content)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.save, null)
            .create().withPreferenceMotion().apply {
                window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
            }
    }

    override fun onStart() {
        super.onStart()
        val dialog = requireDialog() as AlertDialog
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val rawCustom = custom.text.toString()
            if (!inherit && overrideMask == 0 && rawCustom != requireArguments().getString(CUSTOM).orEmpty() &&
                rawCustom.any { it < ' ' || it == '\u007f' }
            ) {
                custom.requestFocus()
                custom.error = getString(R.string.ua_custom_invalid)
                return@setOnClickListener
            }
            parentFragmentManager.setFragmentResult(TAG, bundleOf(
                MASK to if (inherit) INHERIT_GLOBAL else overrideMask,
                CUSTOM to if (inherit) "" else rawCustom,
            ))
            dismiss()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(INHERIT, inherit)
        outState.putInt(MASK, overrideMask)
        if (::custom.isInitialized) outState.putString(CUSTOM, custom.text.toString())
    }

    companion object {
        const val PREFERENCE_KEY = "subscriptionUserAgentDialog"
        const val TAG = "subscription-user-agent"
        const val INHERIT_GLOBAL = SubscriptionUserAgentPolicy.INHERIT_MASK
        private const val GROUP = "group"
        private const val GLOBAL_MASK = "global-mask"
        private const val MASK = "mask"
        private const val CUSTOM = "custom"
        private const val INHERIT = "inherit"

        fun bind(
            host: PreferenceFragmentCompat,
            group: Boolean,
            globalMask: () -> Int,
            mask: () -> Int,
            custom: () -> String,
            onSave: (Int, String) -> Unit,
        ): Preference {
            val manager = host.childFragmentManager
            manager.setFragmentResultListener(TAG, host) { _, result ->
                onSave(result.getInt(MASK), result.getString(CUSTOM).orEmpty())
            }
            return checkNotNull(host.findPreference<Preference>(PREFERENCE_KEY)).apply {
                setOnPreferenceClickListener {
                    if (!manager.isStateSaved && manager.findFragmentByTag(TAG) == null) {
                        SubscriptionUserAgentDialog().apply {
                            arguments = bundleOf(GROUP to group, GLOBAL_MASK to globalMask(), MASK to mask(), CUSTOM to custom())
                        }.showNow(manager, TAG)
                    }
                    true
                }
            }
        }
    }
}
