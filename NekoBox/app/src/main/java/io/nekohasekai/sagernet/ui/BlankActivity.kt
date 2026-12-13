package io.nekohasekai.sagernet.ui

import android.content.ActivityNotFoundException
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import io.nekohasekai.sagernet.utils.CrashReports
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class BlankActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val name = intent.getStringExtra(EXTRA_CRASH_REPORT)
        if (savedInstanceState != null || name == null) {
            finish()
            return
        }
        val context = applicationContext
        lifecycleScope.launch {
            try {
                val chooser = withContext(Dispatchers.IO) { CrashReports.shareIntent(context, name) }
                if (chooser != null && !isFinishing) {
                    startActivity(chooser)
                    withContext(Dispatchers.IO) { CrashReports.acknowledge(context, name) }
                }
            } catch (_: ActivityNotFoundException) {
                Log.w("NekoCrash", "No system sharesheet available")
            } finally {
                finish()
            }
        }
    }

    companion object {
        internal const val EXTRA_CRASH_REPORT = "io.nekohasekai.sagernet.CRASH_REPORT_NAME"
    }
}
