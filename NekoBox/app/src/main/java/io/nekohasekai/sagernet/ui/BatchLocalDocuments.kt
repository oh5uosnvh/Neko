package io.nekohasekai.sagernet.ui

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.result.contract.ActivityResultContracts

internal class BatchLocalDocuments : ActivityResultContracts.OpenMultipleDocuments() {
    override fun createIntent(context: Context, input: Array<String>): Intent =
        super.createIntent(context, input).addCategory(Intent.CATEGORY_OPENABLE)
            .putExtra(Intent.EXTRA_LOCAL_ONLY, true)

    companion object {
        const val MAX_FILES = 64
        private const val MAX_URI_CHARS = 4096
        private const val MAX_URIS_CHARS = 65_536

        fun sizeIsAllowed(uris: List<Uri>): Boolean =
            uris.all { it.toString().length <= MAX_URI_CHARS } &&
                uris.sumOf { it.toString().length } <= MAX_URIS_CHARS

        fun isDocumentUri(uri: Uri): Boolean =
            uri.scheme == ContentResolver.SCHEME_CONTENT && !uri.authority.isNullOrBlank()
    }
}
