package io.nekohasekai.sagernet.ui

import android.os.Bundle
import android.view.inputmethod.InputMethodManager
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.getSystemService
import androidx.core.os.bundleOf
import androidx.fragment.app.FragmentManager
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet

internal class BatchSubscriptionLinksDialog {
    companion object {
        const val KEY = "batch-subscription-links"
        const val LINKS = "links"

        fun show(manager: FragmentManager, activity: AppCompatActivity) {
            if (manager.isStateSaved || manager.findFragmentByTag(KEY) != null) return
            val sheet = LargeEditorSheet(
                activity, R.string.batch_links_title, null,
                secondaryIcon = R.drawable.ic_action_paste,
                secondaryLabel = R.string.batch_links_paste,
                centerTitle = true,
            )
            sheet.input.apply {
                hint = activity.getString(R.string.batch_links_hint)
                minLines = 5
            }
            sheet.trash.setOnClickListener {
                sheet.input.text?.clear()
                sheet.input.error = null
            }
            sheet.secondary?.setOnClickListener {
                val clipboard = try { SagerNet.getClipboardText() } catch (_: SecurityException) { "" }
                when {
                    clipboard.length > BatchSubscriptionLinks.MAX_INPUT_CHARS ->
                        sheet.input.error = activity.getString(R.string.batch_links_too_long, BatchSubscriptionLinks.MAX_INPUT_CHARS)
                    clipboard.isBlank() -> sheet.showNotice(R.string.clipboard_empty)
                    else -> {
                        sheet.input.setText(clipboard)
                        sheet.input.setSelection(sheet.input.length())
                    }
                }
            }
            sheet.save.setOnClickListener {
                when (val result = BatchSubscriptionLinks.parse(sheet.input.text ?: "")) {
                    is BatchSubscriptionLinks.Result.Valid -> {
                        if (manager.isStateSaved) return@setOnClickListener
                        manager.setFragmentResult(KEY, bundleOf(LINKS to ArrayList(result.links)))
                        activity.getSystemService<InputMethodManager>()?.hideSoftInputFromWindow(sheet.window?.decorView?.windowToken, 0)
                        sheet.dismiss()
                    }
                    BatchSubscriptionLinks.Result.Empty -> sheet.input.error = activity.getString(R.string.batch_links_empty)
                    BatchSubscriptionLinks.Result.TooLong ->
                        sheet.input.error = activity.getString(R.string.batch_links_too_long, BatchSubscriptionLinks.MAX_INPUT_CHARS)
                    BatchSubscriptionLinks.Result.TooMany ->
                        sheet.input.error = activity.getString(R.string.batch_links_too_many, BatchSubscriptionLinks.MAX_LINKS)
                    is BatchSubscriptionLinks.Result.InvalidLine ->
                        sheet.input.error = activity.getString(R.string.batch_links_invalid_line, result.line, BatchSubscriptionLinks.MAX_LINK_CHARS)
                }
            }
            sheet.show()
        }
    }
}
