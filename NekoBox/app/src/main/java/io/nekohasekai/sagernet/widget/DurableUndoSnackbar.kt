package io.nekohasekai.sagernet.widget

import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.google.android.material.snackbar.Snackbar
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.DeleteUndoBatch
import io.nekohasekai.sagernet.database.DurableDeleteManager
import io.nekohasekai.sagernet.ktx.Logs
import io.nekohasekai.sagernet.ui.ThemedActivity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** The Snackbar is a view onto an undo batch. Hiding it never commits or discards anything. */
class DurableUndoSnackbar(private val host: ThemedActivity, private val owner: LifecycleOwner) {
    private var snackbar: Snackbar? = null

    fun show(batch: DeleteUndoBatch, message: String? = null) {
        snackbar?.dismiss()
        val label = message ?: host.resources.getQuantityString(R.plurals.removed, batch.count, batch.count)
        val next = host.snackbar(label).setDuration(Snackbar.LENGTH_LONG)
        snackbar = next
        next.setAction(R.string.undo) {
            if (snackbar !== next) return@setAction
            snackbar = null
            owner.lifecycleScope.launch {
                try {
                    if (!DurableDeleteManager.undo(batch.id)) {
                        host.snackbar(R.string.undo_delete_unavailable).show()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Logs.w(e)
                    host.snackbar(R.string.undo_delete_unavailable).show()
                }
            }
        }.addCallback(object : Snackbar.Callback() {
            override fun onDismissed(bar: Snackbar, event: Int) {
                if (snackbar === bar) snackbar = null
            }
        }).show()
    }


    fun dismiss() {
        snackbar?.dismiss()
        snackbar = null
    }
}
