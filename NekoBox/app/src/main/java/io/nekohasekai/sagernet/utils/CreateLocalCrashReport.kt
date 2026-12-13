package io.nekohasekai.sagernet.utils

import android.content.Context
import android.content.Intent
import androidx.activity.result.contract.ActivityResultContracts

internal class CreateLocalCrashReport : ActivityResultContracts.CreateDocument("text/plain") {
    override fun createIntent(context: Context, input: String): Intent =
        super.createIntent(context, input).putExtra(Intent.EXTRA_LOCAL_ONLY, true)
}
