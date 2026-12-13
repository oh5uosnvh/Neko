package io.nekohasekai.sagernet.utils

import android.content.Context
import android.content.res.Resources
import android.content.res.loader.ResourcesLoader
import android.graphics.Color
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.core.graphics.ColorUtils
import com.google.android.material.color.NekoColorTable
import io.nekohasekai.sagernet.R
import java.util.WeakHashMap

/** Replace only our custom-style color slots. Built-in styles keep their resource values. */
@RequiresApi(Build.VERSION_CODES.R)
internal object ThemeColorResources {
    private var cached: Pair<Int, ResourcesLoader>? = null
    private val installed = WeakHashMap<Resources, ResourcesLoader>()

    fun apply(context: Context, color: Int): Boolean {
        val loader = cached?.takeIf { it.first == color }?.second ?: run {
            NekoColorTable.create(
                context,
                mapOf(
                    R.color.custom_theme_primary to color,
                    R.color.custom_theme_on_primary to ThemeColor.contrastingInk(color),
                    R.color.custom_theme_dark to ColorUtils.blendARGB(color, Color.BLACK, .22f),
                    R.color.custom_theme_light to ColorUtils.blendARGB(color, Color.WHITE, .65f),
                ),
            )?.also { cached = color to it } ?: return false
        }
        val resources = context.resources
        val previous = installed[resources]
        if (loader !== previous) {
            resources.addLoaders(loader)
            previous?.let { resources.removeLoaders(it) }
            installed[resources] = loader
        }
        return true
    }
}
