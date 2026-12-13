package io.nekohasekai.sagernet.ui

import android.content.Intent
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import android.view.animation.Animation
import android.view.animation.AnimationUtils
import android.widget.TextView
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import com.google.android.material.appbar.AppBarLayout
import com.google.android.material.snackbar.Snackbar
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.ui.profile.ConfigEditActivity
import io.nekohasekai.sagernet.ui.profile.ProfileSettingsActivity
import io.nekohasekai.sagernet.utils.Theme
import io.nekohasekai.sagernet.widget.useCardSurface

abstract class ThemedActivity : AppCompatActivity,
    androidx.preference.PreferenceFragmentCompat.OnPreferenceDisplayDialogCallback {
    constructor() : super()
    constructor(contentLayoutId: Int) : super(contentLayoutId)

    var themeResId = 0
    var uiMode = 0
    open val isDialog = false

    private var revealPageOnResume = false
    private var launchedOpaquePage = false
    private var coveredByOpaquePage = false
    private var pageReveal: Animation? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        if (!isDialog) {
            Theme.apply(this)
        } else {
            Theme.applyDialog(this)
        }
        Theme.applyNightTheme()

        super.onCreate(savedInstanceState)
        if (!isDialog) {
            revealPageOnResume = savedInstanceState == null && intent.getBooleanExtra(EXTRA_REVEAL_PAGE, false)
        }
        io.nekohasekai.sagernet.ui.theme.NightThemeSnapshot.created(this, savedInstanceState)
        ConfigurationEditorMotion.created(this, savedInstanceState)

        uiMode = resources.configuration.uiMode
        if (!isDialog) {
            // The app canvas already supplies contrast. A second system scrim can look like a separate bar.
            if (Build.VERSION.SDK_INT >= 29) {
                window.isStatusBarContrastEnforced = false
                window.isNavigationBarContrastEnforced = false
            }
            // WHY: Surge surfaces use a crisp light bar in Day mode and dark slate in Night mode,
            // so system status/nav icons must follow the active Day/Night contrast automatically.
            val isLightMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK) != Configuration.UI_MODE_NIGHT_YES
            WindowCompat.getInsetsController(window, window.decorView).apply {
                isAppearanceLightStatusBars = isLightMode
                isAppearanceLightNavigationBars = isLightMode
            }
        }

        if (Build.VERSION.SDK_INT >= 35) {
            ViewCompat.setOnApplyWindowInsetsListener(findViewById(android.R.id.content)) { _, insets ->
                val top = insets.getInsets(WindowInsetsCompat.Type.systemBars()).top
                findViewById<AppBarLayout>(R.id.appbar)?.apply {
                    updatePadding(top = top)
                }
                val minHeaderTop = (44f * resources.displayMetrics.density).toInt()
                val extraHeaderTop = (16f * resources.displayMetrics.density).toInt()
                val headerTop = maxOf(minHeaderTop, top + extraHeaderTop)
                findViewById<com.google.android.material.navigation.NavigationView>(R.id.nav_view)
                    ?.getHeaderView(0)
                    ?.updatePadding(top = headerTop)
                findViewById<com.google.android.material.navigation.NavigationView>(R.id.nav_view_black)
                    ?.getHeaderView(0)
                    ?.updatePadding(top = headerTop)
                insets
            }
        }
    }

    override fun onResume() {
        super.onResume()
        ConfigurationEditorMotion.resumed(this)
        val reveal = revealPageOnResume || coveredByOpaquePage
        revealPageOnResume = false
        launchedOpaquePage = false
        coveredByOpaquePage = false
        if (!reveal || isFinishing) return
        val motion = PageWindowMotion(this, pageTransitionDurationMs())
        if (motion.reveal != 0) {
            // android.R.id.content includes the page toolbar and bottom bar, but not the
            // opaque themed window background or the system status/navigation icons.
            findViewById<View>(android.R.id.content)?.let { content ->
                val animation = AnimationUtils.loadAnimation(this, motion.reveal)
                pageReveal = animation
                content.startAnimation(animation)
            }
        }
    }

    override fun onPause() {
        ConfigurationEditorMotion.paused(this)
        if (pageReveal != null) {
            findViewById<View>(android.R.id.content)?.let { content ->
                if (content.animation === pageReveal) content.clearAnimation()
            }
            pageReveal = null
        }
        super.onPause()
    }

    override fun onStop() {
        super.onStop()
        // A mere pause (e.g. a floating window) must not replay the current page reveal.
        coveredByOpaquePage = launchedOpaquePage
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        revealPageOnResume = false
        launchedOpaquePage = false
        coveredByOpaquePage = false
    }

    private fun fullScreenPageTarget(intent: Intent, options: Bundle?): Class<*>? {
        val component = intent.component ?: return null
        if (isDialog || options != null || component.packageName != packageName ||
            intent.flags and (Intent.FLAG_ACTIVITY_NO_ANIMATION or Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT) != 0
        ) return null
        return try {
            val target = classLoader.loadClass(component.className)
            target.takeIf { ThemedActivity::class.java.isAssignableFrom(it) && it != SwitchActivity::class.java }
        } catch (_: ClassNotFoundException) {
            null
        }
    }

    override fun startActivityForResult(intent: Intent, requestCode: Int, options: Bundle?) {
        val target = fullScreenPageTarget(intent, options)
        val editor = when (target) {
            null -> false
            GroupSettingsActivity::class.java, RouteSettingsActivity::class.java, ConfigEditActivity::class.java,
            SubscriptionConfigActivity::class.java, WebDAVSettingsActivity::class.java,
            ProfileSelectActivity::class.java, AppListActivity::class.java, AppManagerActivity::class.java -> true
            else -> ProfileSettingsActivity::class.java.isAssignableFrom(target)
        }
        if (editor) {
            ConfigurationEditorMotion.launch(this, intent) { super.startActivityForResult(it, requestCode, options) }
            return
        }
        val reveal = target != null
        val launchIntent = if (reveal) Intent(intent)
            .putExtra(EXTRA_REVEAL_PAGE, true)
            .addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)
        else intent
        super.startActivityForResult(launchIntent, requestCode, options)
        if (reveal) launchedOpaquePage = true
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean =
        ConfigurationEditorMotion.blocksTouch(this) || super.dispatchTouchEvent(ev)

    override fun finish() {
        // Profile Apply can finish from Dispatchers.Default; never capture a View there.
        if (ConfigurationEditorMotion.isEntry(this) && android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) {
            runOnUiThread { finishWithEditorMotion() }
        } else {
            finishWithEditorMotion()
        }
    }

    private fun finishWithEditorMotion() {
        val editor = ConfigurationEditorMotion.isEntry(this)
        if (editor) ConfigurationEditorMotion.finishing(this)
        super.finish()
        if (editor) ConfigurationEditorMotion.suppressLegacyWindowMotion(this)
    }

    override fun setTheme(resId: Int) {
        super.setTheme(resId)

        themeResId = resId
    }

    override fun onPreferenceDisplayDialog(
        caller: androidx.preference.PreferenceFragmentCompat,
        pref: androidx.preference.Preference,
    ): Boolean {
        if (pref !is androidx.preference.EditTextPreference) {
            return io.nekohasekai.sagernet.widget.showChoicePreferenceDialog(caller, pref)
        }
        val manager = caller.parentFragmentManager
        val tag = io.nekohasekai.sagernet.widget.CopyableEditTextPreferenceDialog.DIALOG_TAG
        if (!manager.isStateSaved && manager.findFragmentByTag(tag) == null) {
            io.nekohasekai.sagernet.widget.CopyableEditTextPreferenceDialog
                .newInstance(pref.key, caller).show(manager, tag)
        }
        return true
    }

    /** Snapshot old pixels only for an explicit theme change, then draw the new theme normally. */
    fun changeNightMode(mode: Int) {
        val target = when (mode) {
            1 -> Configuration.UI_MODE_NIGHT_YES
            2 -> Configuration.UI_MODE_NIGHT_NO
            0 -> applicationContext.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
            else -> if ((getSystemService(POWER_SERVICE) as android.os.PowerManager).isPowerSaveMode)
                Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
        }
        val snapshot = io.nekohasekai.sagernet.ui.theme.NightThemeSnapshot.begin(this, target)
        try {
            io.nekohasekai.sagernet.database.DataStore.nightTheme = mode
            Theme.currentNightMode = mode
            Theme.applyNightTheme()
            io.nekohasekai.sagernet.ui.theme.NightThemeSnapshot.applied(this, snapshot)
        } catch (failure: Throwable) {
            snapshot?.finish()
            throw failure
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        io.nekohasekai.sagernet.ui.theme.NightThemeSnapshot.save(this, outState)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        ConfigurationEditorMotion.destroyed(this)
        io.nekohasekai.sagernet.ui.theme.NightThemeSnapshot.destroyed(this)
        super.onDestroy()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        io.nekohasekai.sagernet.ui.theme.NightThemeSnapshot.beforeRecreate(this, newConfig)
        super.onConfigurationChanged(newConfig)

        if (newConfig.uiMode != uiMode) {
            uiMode = newConfig.uiMode
            ActivityCompat.recreate(this)
        }
    }

    fun snackbar(@StringRes resId: Int): Snackbar = snackbar("").setText(resId)
    fun snackbar(text: CharSequence): Snackbar = snackbarInternal(text).useCardSurface().apply {
        view.findViewById<TextView>(com.google.android.material.R.id.snackbar_text).apply {
            maxLines = 10
        }
    }

    internal open fun snackbarInternal(text: CharSequence): Snackbar = throw NotImplementedError()

    private companion object {
        const val EXTRA_REVEAL_PAGE = "io.nekohasekai.sagernet.extra.REVEAL_PAGE"
    }

}
