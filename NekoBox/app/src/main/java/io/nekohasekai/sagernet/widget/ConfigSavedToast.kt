package io.nekohasekai.sagernet.widget

import android.app.Activity
import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.widget.TextView
import android.widget.Toast
import io.nekohasekai.sagernet.R

internal fun configSavedToastView(context: Context, message: CharSequence): View =
    LayoutInflater.from(context).inflate(R.layout.layout_config_saved_toast, null).apply {
        background = TransientBarSurface.background(context)
        findViewById<TextView>(R.id.config_saved_toast_message).apply {
            text = message
            setTextColor(TransientBarSurface.foreground(context))
        }
    }

// Text toasts on recent Android use System UI colors, not the editor's selected theme.
@Suppress("DEPRECATION")
internal fun Activity.showConfigSavedToast(message: CharSequence) {
    Toast(this).apply {
        view = configSavedToastView(this@showConfigSavedToast, message)
        duration = Toast.LENGTH_SHORT
    }.show()
}
