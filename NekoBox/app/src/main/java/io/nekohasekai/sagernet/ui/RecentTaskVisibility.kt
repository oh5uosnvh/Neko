package io.nekohasekai.sagernet.ui

import android.app.Activity
import android.app.ActivityManager
import android.content.Context
import android.os.Build
import io.nekohasekai.sagernet.ktx.Logs

/** Change only this activity's task; other app tasks can be permanently excluded by design. */
internal fun Activity.applyRecentTaskExclusion(exclude: Boolean) {
    val manager = getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return
    try {
        val currentId = taskId
        if (currentId < 0) return
        for (task in manager.appTasks) {
            try {
                val info = task.taskInfo ?: continue
                @Suppress("DEPRECATION") // TaskInfo.taskId is available only from API 29.
                val id = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) info.taskId else info.persistentId
                if (id == currentId) {
                    task.setExcludeFromRecents(exclude)
                    return
                }
            } catch (_: IllegalArgumentException) {
                // Android may remove an AppTask between enumeration and the binder call.
            }
        }
    } catch (e: RuntimeException) {
        Logs.w("Could not update the main task's Recents visibility", e)
    }
}
