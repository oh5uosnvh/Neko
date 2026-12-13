package io.nekohasekai.sagernet.ui

import android.os.Build
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.GroupCredentialStore
import io.nekohasekai.sagernet.group.CredentialDraft
import io.nekohasekai.sagernet.widget.ReferenceSwitch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal fun showGroupCredentialSheet(activity: AppCompatActivity, owner: LifecycleOwner, groupId: Long,
                                      valid: () -> Boolean): LargeEditorSheet {
    val anchor: View? = if (activity is MainActivity) activity.activePageAppBar() else activity.findViewById(R.id.appbar)
    val sheet = LargeEditorSheet(activity, R.string.group_replace_credentials, anchor,
        centerTitle = true, alwaysExpanded = true)
    sheet.trash.visibility = View.GONE
    sheet.input.setHint(R.string.group_credentials_hint)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        sheet.input.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        sheet.input.imeOptions = sheet.input.imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
    }
    val row = activity.layoutInflater.inflate(R.layout.layout_latency_switch_row, null)
    val cycle = row.findViewById<ReferenceSwitch>(R.id.latency_preset_switch)
    val label = row.findViewById<TextView>(R.id.latency_preset_label).apply {
        setText(R.string.group_credentials_cycle)
        setOnClickListener { cycle.performClick() }
        isFocusable = false
    }
    cycle.contentDescription = label.text
    sheet.setDetails(row)
    var busy = false
    var draft: CredentialDraft? = null
    fun validate() {
        draft = CredentialDraft.parse(sheet.input.text.toString(), cycle.isChecked)
        sheet.save.isEnabled = !busy && draft != null
    }
    sheet.input.doAfterTextChanged { validate() }
    cycle.setOnCheckedChangeListener { _, _ -> validate() }
    validate()
    sheet.save.setOnClickListener {
        if (!valid()) { sheet.dismiss(); return@setOnClickListener }
        val pending = draft ?: return@setOnClickListener
        if (busy) return@setOnClickListener
        busy = true
        sheet.save.isEnabled = false
        sheet.setDismissEnabled(false)
        sheet.endEditing()
        sheet.input.isEnabled = false
        cycle.isEnabled = false
        label.isEnabled = false
        owner.lifecycleScope.launch {
            val saved = try {
                NodeCardOrderStore.awaitPending()
                valid() && GroupCredentialStore.replace(groupId, pending)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { false } // Never surface a decoder or database error containing credentials.
            if (saved || !valid()) sheet.dismiss() else {
                sheet.showNotice(R.string.group_credentials_save_failed)
                sheet.setDismissEnabled(true)
                // The group may no longer be eligible; reopen to obtain a fresh menu check.
            }
        }
    }
    val observer = object : DefaultLifecycleObserver {
        override fun onDestroy(owner: LifecycleOwner) { sheet.dismiss() }
    }
    sheet.setOnDismissListener { owner.lifecycle.removeObserver(observer) }
    owner.lifecycle.addObserver(observer)
    sheet.show()
    return sheet
}
