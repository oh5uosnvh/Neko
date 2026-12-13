package io.nekohasekai.sagernet.utils

import android.app.Activity
import android.app.Application
import android.app.Instrumentation
import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process

/** The host confirms MainActivity is focused before attaching with `am instrument --no-restart`. */
class ForegroundCrashProbe : Instrumentation() {
    override fun onCreate(arguments: Bundle?) {
        val app = targetContext
        val expectedPid = arguments?.getString("expectedPid")?.toIntOrNull()
        if (arguments?.getString("crashShareSmoke") != "throw" ||
            Build.VERSION.SDK_INT != 35 || (Build.HARDWARE != "ranchu" && Build.HARDWARE != "goldfish") ||
            app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0 ||
            Application.getProcessName() != app.packageName || expectedPid != Process.myPid()
        ) {
            finish(Activity.RESULT_CANCELED, null)
            return
        }

        // --no-restart preserves the App's existing uncaught handler. End instrumentation
        // before throwing so the intentional crash is outside the runner and its BAL privileges.
        finish(Activity.RESULT_OK, Bundle().apply { putInt("armedPid", Process.myPid()) })
        Handler(Looper.getMainLooper()).postDelayed({ throwFromForeground() }, 500)
    }

    private fun throwFromForeground(): Nothing =
        throw RuntimeException("synthetic-crash-share-secret.invalid")
}
