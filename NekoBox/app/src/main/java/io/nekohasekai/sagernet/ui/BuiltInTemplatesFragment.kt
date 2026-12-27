package io.nekohasekai.sagernet.ui

import android.app.Dialog
import android.content.ActivityNotFoundException
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.LinearLayout
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.AppCompatImageView
import androidx.appcompat.widget.AppCompatTextView
import androidx.appcompat.widget.PopupMenu
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.core.widget.NestedScrollView
import androidx.core.widget.TextViewCompat
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.DialogFragment
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.DataStore
import androidx.preference.Preference
import moe.matsuri.nb4a.ui.DragScrollSpeedPreference
import moe.matsuri.nb4a.ui.PageTransitionPreference
import io.nekohasekai.sagernet.widget.ReferenceSwitch
import io.nekohasekai.sagernet.template.BuiltInTemplates
import io.nekohasekai.sagernet.template.BuiltInTemplates.Kind
import io.nekohasekai.sagernet.template.TemplateText
import io.nekohasekai.sagernet.widget.FlMenu
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InputStream

class BuiltInTemplatesFragment : ToolbarFragment() {
    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val context = inflater.context
        val inset = resources.getDimensionPixelSize(R.dimen.settings_card_inset)
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(context.editorColor(R.color.pre26_card_canvas))
            addView(inflater.inflate(R.layout.layout_appbar, this, false))
            addView(NestedScrollView(context).apply {
                clipToPadding = false
                setPaddingRelative(inset, context.editorDp(16), inset, inset)
                ViewCompat.setOnApplyWindowInsetsListener(this) { view, insets ->
                    view.updatePadding(bottom = inset + insets.getInsets(WindowInsetsCompat.Type.systemBars()).bottom)
                    insets
                }
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(behaviorCard(context), LinearLayout.LayoutParams(-1, -2))
                    addView(templateCard(context), LinearLayout.LayoutParams(-1, -2).apply {
                        topMargin = resources.getDimensionPixelSize(R.dimen.settings_card_gap)
                    })
                }, FrameLayout.LayoutParams(-1, -2))
            }, LinearLayout.LayoutParams(-1, 0, 1f))
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        toolbar.setTitle(R.string.menu_builtin_templates)
        toolbar.setNavigationOnClickListener { anchor ->
            (activity as? MainActivity)?.showNavigationPopup(anchor)
        }
    }

    private fun behaviorCard(context: Context) = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        background = editorShape(context.editorColor(R.color.pre26_card_surface),
            resources.getDimension(R.dimen.ui_unified_card_radius))
        clipToOutline = true
        val inset = resources.getDimensionPixelSize(R.dimen.settings_card_heading_inset)
        val rowAppearance = TypedValue().apply {
            context.theme.resolveAttribute(android.R.attr.textAppearanceListItem, this, true)
        }.resourceId

        fun row(label: Int, setting: Preference? = null): LinearLayout = LinearLayout(context).apply {
            minimumHeight = context.editorDp(60)
            gravity = Gravity.CENTER_VERTICAL
            setPaddingRelative(inset, context.editorDp(8), inset, context.editorDp(8))
            val attrs = context.obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackground))
            background = attrs.getDrawable(0)
            attrs.recycle()
            isFocusable = true
            if (setting != null) {
                addView(AppCompatImageView(context).apply {
                    setImageResource(R.drawable.ic_baseline_speed_24)
                    setColorFilter(context.editorColor(R.color.surge_text_secondary))
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, LinearLayout.LayoutParams(context.editorDp(24), context.editorDp(24)).apply {
                    marginEnd = inset
                })
            }
            val summary = AppCompatTextView(context).apply {
                setTextColor(context.editorColor(R.color.surge_text_secondary))
                textSize = 14f
            }
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(AppCompatTextView(context).apply {
                    setText(label)
                    if (rowAppearance != 0) TextViewCompat.setTextAppearance(this, rowAppearance)
                    if (setting == null) importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                })
                if (setting != null) addView(summary)
            }, LinearLayout.LayoutParams(0, -2, 1f))
            if (setting != null) {
                setting.title = context.getText(label)
                summary.text = setting.summary
                setting.setOnPreferenceChangeListener { _, _ ->
                    summary.post { summary.text = setting.summary }
                    true
                }
                setOnClickListener { setting.performClick() }
            }
        }

        addView(row(R.string.ui_unified_drag_speed, DragScrollSpeedPreference(context)))
        addView(row(R.string.ui_page_transition_duration, PageTransitionPreference(context)))
        addView(row(R.string.swipe_to_switch_group).apply {
            isFocusable = false
            val toggle = ReferenceSwitch(context).apply {
                contentDescription = context.getText(R.string.swipe_to_switch_group)
                isSaveEnabled = false
                isChecked = DataStore.swipeToSwitchGroup
                setOnCheckedChangeListener { _, enabled -> DataStore.swipeToSwitchGroup = enabled }
            }
            addView(toggle, LinearLayout.LayoutParams(-2, -2))
            setOnClickListener { toggle.performClick() }
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        })
    }

    private fun templateCard(context: Context) = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        background = editorShape(context.editorColor(R.color.pre26_card_surface),
            resources.getDimension(R.dimen.ui_unified_card_radius))
        clipToOutline = true
        val inset = resources.getDimensionPixelSize(R.dimen.settings_card_heading_inset)
        val rowAppearance = TypedValue().apply {
            context.theme.resolveAttribute(android.R.attr.textAppearanceListItem, this, true)
        }.resourceId
        val rowMinimum = context.editorDp(60)
        templateOrder.forEachIndexed { index, kind ->
            if (index > 0) addView(View(context).apply {
                setBackgroundColor(context.editorColor(R.color.pre26_card_outline))
            }, LinearLayout.LayoutParams(-1, 1).apply {
                marginStart = inset
                marginEnd = inset
            })
            addView(LinearLayout(context).apply {
                minimumHeight = rowMinimum
                gravity = Gravity.CENTER_VERTICAL
                setPaddingRelative(inset, context.editorDp(8), inset, context.editorDp(8))
                val attrs = context.obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackground))
                background = attrs.getDrawable(0)
                attrs.recycle()
                isFocusable = true
                addView(AppCompatTextView(context).apply {
                    setText(kind.titleRes)
                    if (rowAppearance != 0) TextViewCompat.setTextAppearance(this, rowAppearance)
                }, LinearLayout.LayoutParams(0, -2, 1f))
                addView(AppCompatImageView(context).apply {
                    setImageResource(R.drawable.ic_built_in_template_chevron)
                    setColorFilter(context.editorColor(R.color.large_editor_action_text))
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, LinearLayout.LayoutParams(context.editorDp(24), context.editorDp(24)).apply { marginStart = inset })
                setOnClickListener {
                    val manager = childFragmentManager
                    if (!manager.isStateSaved && manager.findFragmentByTag(EDITOR_TAG) == null) {
                        EditorDialog().apply {
                            arguments = Bundle().apply { putString(EDITOR_KIND, kind.name) }
                        }.showNow(manager, EDITOR_TAG)
                    }
                }
            })
        }
    }

    class EditorDialog : DialogFragment() {
        private val draft by lazy { ViewModelProvider(this)[TemplateDraft::class.java] }
        private val kind by lazy { Kind.valueOf(requireNotNull(requireArguments().getString(EDITOR_KIND))) }
        private val sheet get() = dialog as? LargeEditorSheet

        private val scope get() = when (kind) {
            Kind.ORDER -> TemplateScope.ORDER
            Kind.FILTER -> TemplateScope.FILTER
            else -> null
        }

        override fun onSaveInstanceState(outState: Bundle) {
            super.onSaveInstanceState(outState)
            draft.global?.let { outState.putBoolean(SCOPE_DRAFT, it) }
        }

        private val openDocument = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            draft.pendingDocument = uri
            importPendingDocument()
        }

        private fun importPendingDocument() {
            if (operationInProgress || draft.text == null) return
            val uri = draft.pendingDocument ?: return
            val app = requireContext().applicationContext
            edit(R.string.built_in_templates_upload_failed, {
                requireNotNull(app.contentResolver.openInputStream(uri)).use(::readTemplateText)
            }, onFailure = {
                draft.pendingDocument = null
            }) { text ->
                draft.pendingDocument = null
                replaceDraft(text)
            }
        }

        override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
            return LargeEditorSheet(
                requireActivity() as AppCompatActivity,
                kind.titleRes,
                requireParentFragment().view?.findViewById(R.id.appbar),
                R.drawable.ic_action_settings,
                R.string.built_in_templates_actions,
                alwaysExpanded = true,
            ).apply {
                scope?.let { option ->
                    val row = LayoutInflater.from(context).inflate(R.layout.layout_latency_switch_row, null)
                    val toggle = row.findViewById<ReferenceSwitch>(R.id.latency_preset_switch)
                    val label = row.findViewById<TextView>(R.id.latency_preset_label)
                    label.setText(R.string.template_global_groups)
                    label.setOnClickListener { toggle.performClick() }
                    label.isFocusable = false
                    toggle.contentDescription = label.text
                    val restored = savedInstanceState?.takeIf { it.containsKey(SCOPE_DRAFT) }?.getBoolean(SCOPE_DRAFT)
                    val checked = draft.global ?: restored ?: templateGroups.global(option)
                    toggle.isChecked = checked
                    draft.global = checked
                    toggle.setOnCheckedChangeListener { _, value -> draft.global = value }
                    setDetails(row)
                }
                draft.text?.let { replaceDraft(it, draft.cursor) }
                if (kind == Kind.FILTER) input.setHint(R.string.node_custom_filter_hint)
                input.doAfterTextChanged { draft.text = it.toString() }
                trash.setOnClickListener { if (!operationInProgress) this@EditorDialog.replaceDraft("") }
                secondary?.setOnClickListener { gear ->
                    if (operationInProgress) return@setOnClickListener
                    val actions = PopupMenu(gear.context, gear).menu.apply {
                        add(0, R.string.built_in_templates_reset, 0, R.string.built_in_templates_reset)
                        add(0, R.string.built_in_templates_upload, 1, R.string.built_in_templates_upload)
                    }
                    FlMenu.showCompact(gear, actions) { item ->
                        when (item.itemId) {
                            R.string.built_in_templates_reset -> resetDraft()
                            R.string.built_in_templates_upload -> chooseDocument()
                            else -> return@showCompact false
                        }
                        true
                    }
                }
                save.setOnClickListener {
                    val text = input.text.toString()
                    val app = context.applicationContext
                    val option = scope
                    val global = draft.global
                    edit(R.string.built_in_templates_save_failed, {
                        BuiltInTemplates.save(app, kind, text)
                        if (option != null && global != null) templateGroups.setScope(option, global)
                        if (kind == Kind.FILTER && NodeNameSearch.keywords(text).isEmpty()) {
                            templateGroups.clearFilters()
                        }
                    }) {
                        (activity as? MainActivity)?.refreshTemplateOrdering()
                        dismissAllowingStateLoss()
                    }
                }
                renderBusy(draft.text == null)
            }
        }

        private fun resetDraft() {
            val app = requireContext().applicationContext
            sheet?.endEditing()
            edit(R.string.built_in_templates_read_failed, {
                app.assets.open("built-in-templates/${kind.fileName}").use(::readTemplateText)
            }, disableActions = false, onSuccess = ::replaceDraft)
        }

        private fun chooseDocument() {
            sheet?.endEditing()
            try {
                // Config and script MIME types vary across document providers.
                openDocument.launch(arrayOf("*/*"))
            } catch (_: ActivityNotFoundException) {
                sheet?.showNotice(R.string.built_in_templates_upload_failed)
            }
        }

        override fun onStart() {
            super.onStart()
            if (draft.text == null) {
                val app = requireContext().applicationContext
                edit(R.string.built_in_templates_read_failed, { BuiltInTemplates.read(app, kind) }, onFailure = {
                    dismissAllowingStateLoss()
                }) { text ->
                    replaceDraft(text)
                }
            } else {
                importPendingDocument()
            }
        }

        override fun onStop() {
            draft.cursor = sheet?.input?.selectionStart?.coerceAtLeast(0) ?: 0
            super.onStop()
        }

        private var operationInProgress = false

        private fun <T> edit(
            error: Int,
            operation: () -> T,
            onFailure: (() -> Unit)? = null,
            disableActions: Boolean = true,
            onSuccess: (T) -> Unit,
        ) {
            if (operationInProgress) return
            operationInProgress = true
            if (disableActions) sheet?.renderBusy(true) else sheet?.input?.isEnabled = false
            lifecycleScope.launch {
                try {
                    val result = try {
                        withContext(Dispatchers.IO) { operation() }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        context?.let {
                            val message = (e as? BuiltInTemplates.TemplateException)?.localizedMessage(it) ?: it.getText(error)
                            sheet?.showNotice(message)
                        }
                        onFailure?.invoke()
                        return@launch
                    }
                    onSuccess(result)
                } finally {
                    operationInProgress = false
                    sheet?.renderBusy(draft.text == null)
                }
                importPendingDocument()
            }
        }

        private fun replaceDraft(text: String) {
            draft.text = text
            draft.cursor = 0
            sheet?.apply {
                endEditing()
                replaceDraft(text)
            }
        }

        private fun LargeEditorSheet.renderBusy(busy: Boolean) {
            setDismissEnabled(!busy)
            findViewById<ReferenceSwitch>(R.id.latency_preset_switch)?.isEnabled = !busy
            input.isEnabled = !busy
            trash.isEnabled = !busy
            secondary?.isEnabled = !busy
            save.isEnabled = !busy
        }
    }

    class TemplateDraft : ViewModel() {
        var text: String? = null
        var global: Boolean? = null
        var cursor = 0
        var pendingDocument: Uri? = null
    }

    internal companion object {
        private const val SCOPE_DRAFT = "templateScopeDraft"
        const val EDITOR_TAG = "built_in_template_editor"
        const val EDITOR_KIND = "kind"
        val templateOrder = listOf(Kind.REGION, Kind.FLAG, Kind.ORDER, Kind.FILTER)
    }
}

private fun readTemplateText(stream: InputStream): String {
    val bytes = ByteArray(TemplateText.MAX_BYTES + 1)
    var length = 0
    while (length < bytes.size) {
        val count = stream.read(bytes, length, bytes.size - length)
        if (count < 0) break
        length += count
    }
    if (length > TemplateText.MAX_BYTES) throw IOException("Template exceeds the editor size limit")
    return bytes.decodeToString(endIndex = length, throwOnInvalidSequence = true)
}

private val Kind.titleRes: Int
    get() = when (this) {
        Kind.REGION -> R.string.built_in_templates_region
        Kind.FLAG -> R.string.built_in_templates_flag
        Kind.ORDER -> R.string.built_in_templates_order
        Kind.FILTER -> R.string.node_custom_filter
        else -> error("Non-editable built-in template kind: $this")
    }
