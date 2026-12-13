package io.nekohasekai.sagernet.ui

import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.widget.configSavedToastView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ConfigSavedToastInstrumentedTest {
    @Test
    fun dayAndNightUseTheirOwnCardAndTextColors() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val base = instrumentation.targetContext
            for (night in listOf(false, true)) {
                val config = Configuration(base.resources.configuration).apply {
                    uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                        if (night) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
                }
                val context = base.createConfigurationContext(config)
                val message = "Saved configuration"
                val view = configSavedToastView(context, message)
                val label = view.findViewById<TextView>(R.id.config_saved_toast_message)
                val background = (view.background as GradientDrawable).color!!.defaultColor
                val foreground = label.currentTextColor
                assertEquals(message, label.text.toString())
                assertEquals(if (night) Color.rgb(50, 50, 52) else Color.WHITE, background)
                assertTrue(ColorUtils.calculateContrast(foreground, background) >= 4.5)
                assertEquals(night, ColorUtils.calculateLuminance(foreground) > ColorUtils.calculateLuminance(background))
            }
        }
    }
}
