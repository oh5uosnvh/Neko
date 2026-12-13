package io.nekohasekai.sagernet.widget

import com.google.android.material.snackbar.Snackbar
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.ui.ThemedActivity

/**
 * @param activity ThemedActivity.
 * //@param view The view to find a parent from.
 * @param undo Callback for undoing removals.
 * @param commit Callback for committing removals.
 * @tparam T Item type.
 */
class UndoSnackbarManager<in T>(
    private val activity: ThemedActivity,
    private val callback: Interface<T>,
) {

    interface Interface<in T> {
        fun undo(actions: List<Pair<Int, T>>)
        fun commit(actions: List<Pair<Int, T>>)
    }

    private var last: Snackbar? = null
    private var staged = emptyList<Pair<Int, T>>()

    fun remove(items: Collection<Pair<Int, T>>) {
        flush()
        staged = items.toList()
        val count = staged.size
        val next = activity.snackbar(activity.resources.getQuantityString(R.plurals.removed, count, count))
        last = next
        next.setAction(R.string.undo) {
            if (last !== next) return@setAction
            last = null
            val actions = staged
            staged = emptyList()
            callback.undo(actions.asReversed())
        }.addCallback(object : Snackbar.Callback() {
            override fun onDismissed(bar: Snackbar, event: Int) {
                if (last === bar) settle()
            }
        }).show()
    }

    fun remove(vararg items: Pair<Int, T>) = remove(items.toList())

    private fun settle() {
        last = null
        val actions = staged
        staged = emptyList()
        if (actions.isNotEmpty()) callback.commit(actions)
    }

    fun flush() {
        val previous = last
        settle()
        previous?.dismiss()
    }
}
