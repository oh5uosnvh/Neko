package io.nekohasekai.sagernet.ui

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Bundle
import android.text.TextUtils
import android.util.LruCache
import android.view.KeyEvent
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import androidx.activity.addCallback
import androidx.annotation.UiThread
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.DrawableCompat
import androidx.core.graphics.drawable.toBitmap
import androidx.core.view.ViewCompat
import androidx.core.widget.addTextChangedListener
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.DefaultItemAnimator
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.simplecityapps.recyclerview_fastscroll.views.FastScrollRecyclerView
import io.nekohasekai.sagernet.BuildConfig
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.databinding.LayoutAppsBinding
import io.nekohasekai.sagernet.databinding.LayoutAppsItemBinding
import io.nekohasekai.sagernet.ktx.Logs
import io.nekohasekai.sagernet.ktx.app
import io.nekohasekai.sagernet.ktx.crossFadeFrom
import io.nekohasekai.sagernet.utils.PackageCache
import io.nekohasekai.sagernet.widget.ListListener
import io.nekohasekai.sagernet.widget.useCardSurface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import moe.matsuri.nb4a.utils.NGUtil

class AppManagerActivity : ThemedActivity() {
    companion object {
        private const val SWITCH = "switch"
    }

    private class ProxiedApp(
        pm: PackageManager, private val appInfo: ApplicationInfo,
        val packageName: String,
    ) {
        val name = appInfo.loadLabel(pm).toString()
        val uid get() = appInfo.uid
        val uidText = uid.toString()
        val sys get() = (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
        val description = "$packageName ($uidText)"

        fun loadIcon(pm: PackageManager, size: Int): Bitmap {
            val icon = appInfo.loadIcon(pm)
            val width = icon.intrinsicWidth.takeIf { it > 0 } ?: size
            val height = icon.intrinsicHeight.takeIf { it > 0 } ?: size
            val scale = size.toFloat() / maxOf(width, height)
            return icon.toBitmap((width * scale).toInt().coerceAtLeast(1), (height * scale).toInt().coerceAtLeast(1))
        }
    }

    private inner class AppViewHolder(val binding: LayoutAppsItemBinding) : RecyclerView.ViewHolder(
        binding.root
    ),
        View.OnClickListener {
        private lateinit var item: ProxiedApp
        private var iconJob: Job? = null

        init {
            binding.root.setOnClickListener(this)
        }

        fun bind(app: ProxiedApp) {
            item = app
            binding.title.text = app.name
            binding.desc.text = app.description
            bindSelection()
            iconJob?.cancel()
            iconJob = null
            val cached = icons.get(app.packageName)
            if (cached != null) {
                binding.itemicon.setImageBitmap(cached)
                return
            }
            binding.itemicon.setImageDrawable(null)
            val size = iconSize
            iconJob = lifecycleScope.launch {
                val bitmap = withContext(iconDispatcher) {
                    try {
                        app.loadIcon(packageManager, size)
                    } catch (e: RuntimeException) {
                        Logs.w(e)
                        null
                    }
                } ?: return@launch
                icons.put(app.packageName, bitmap)
                binding.itemicon.setImageBitmap(bitmap)
            }
        }

        fun clearIcon() {
            iconJob?.cancel()
            iconJob = null
            binding.itemicon.setImageDrawable(null)
        }

        fun bindSelection() {
            binding.bindAppSelection(item.packageName, isProxiedApp(item))
        }

        override fun onClick(v: View?) {
            if (bindingAdapterPosition == RecyclerView.NO_POSITION) return
            val uid = item.uid
            if (!proxiedUids.add(uid)) proxiedUids.remove(uid)
            bindSelection()
            persistSelection()
            appsAdapter.notifyUidChanged(uid)
        }
    }

    private inner class AppsAdapter : RecyclerView.Adapter<AppViewHolder>(),
        FastScrollRecyclerView.SectionedAdapter {
        private var filteredApps = emptyList<ProxiedApp>()

        fun submitList(rows: List<ProxiedApp>) {
            if (filteredApps == rows) return
            filteredApps = rows
            notifyDataSetChanged()
        }

        fun notifyUidChanged(uid: Int) {
            filteredApps.forEachIndexed { index, app ->
                if (app.uid == uid) notifyItemChanged(index, SWITCH)
            }
        }

        override fun onBindViewHolder(holder: AppViewHolder, position: Int) =
            holder.bind(filteredApps[position])

        override fun onBindViewHolder(holder: AppViewHolder, position: Int, payloads: List<Any>) {
            if (SWITCH in payloads) holder.bindSelection() else onBindViewHolder(holder, position)
        }

        override fun onViewRecycled(holder: AppViewHolder) = holder.clearIcon()

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): AppViewHolder =
            AppViewHolder(LayoutAppsItemBinding.inflate(layoutInflater, parent, false))

        override fun getItemCount(): Int = filteredApps.size

        override fun getSectionName(position: Int): String {
            return filteredApps[position].name.firstOrNull()?.toString() ?: ""
        }

    }

    private val loading by lazy { findViewById<View>(R.id.loading) }

    private lateinit var binding: LayoutAppsBinding
    private val proxiedUids = HashSet<Int>()
    @OptIn(ExperimentalCoroutinesApi::class)
    private val iconDispatcher = Dispatchers.IO.limitedParallelism(2)
    private val icons = LruCache<String, Bitmap>(64)
    private val iconSize by lazy { resources.getDimensionPixelSize(R.dimen.app_picker_icon_size) }
    private var filterJob: Job? = null
    private var apps = emptyList<ProxiedApp>()
    private var appsLoaded = false
    private var uidByPackage = emptyMap<String, Int>()
    private val appsAdapter = AppsAdapter()

    private fun initProxiedUids(str: String) {
        proxiedUids.clear()
        for (line in str.lineSequence()) {
            uidByPackage[line]?.let { proxiedUids.add(it) }
        }
    }

    private fun isProxiedApp(app: ProxiedApp) = app.uid in proxiedUids

    private fun persistSelection() {
        DataStore.individual = apps.asSequence().filter(::isProxiedApp).joinToString("\n") { it.packageName }
    }

    private fun sortAndFilter() {
        apps = apps.sortedWith(compareBy({ !isProxiedApp(it) }, { it.name }))
        filterApps()
    }

    private fun refreshSelection() {
        appsAdapter.notifyItemRangeChanged(0, appsAdapter.itemCount, SWITCH)
    }

    private fun filterApps() {
        if (!appsLoaded) return
        val rows = apps
        val query = binding.search.text.toString()
        val showSystemApps = sysApps
        filterJob?.cancel()
        filterJob = lifecycleScope.launch {
            val filtered = if (query.isEmpty() && showSystemApps) rows else withContext(Dispatchers.Default) {
                rows.filter {
                    ensureActive()
                    (showSystemApps || !it.sys) && (query.isEmpty() || it.name.contains(query, true) ||
                        it.packageName.contains(query, true) || it.uidText.contains(query))
                }
            }
            appsAdapter.submitList(filtered)
        }
    }

    @UiThread
    private fun loadApps() {
        lifecycleScope.launch {
            loading.crossFadeFrom(binding.list)
            apps = withContext(Dispatchers.IO) {
                // Startup builds this snapshot and refreshes it on package broadcasts.
                val packages = PackageCache.loaded.withLock { PackageCache.installedPackages }
                packages.mapNotNull { (name, info) ->
                    ensureActive()
                    if (name == BuildConfig.APPLICATION_ID) null
                    else info.applicationInfo?.let { ProxiedApp(packageManager, it, name) }
                }
            }
            uidByPackage = apps.associate { it.packageName to it.uid }
            initProxiedUids(DataStore.individual)
            appsLoaded = true
            sortAndFilter()
            if (apps.isEmpty()) {
                binding.list.visibility = View.GONE
                binding.appPlaceholder.root.crossFadeFrom(loading)
            } else {
                binding.list.crossFadeFrom(loading)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (ConfigurationEditorMotion.isEntry(this)) onBackPressedDispatcher.addCallback(this) { finish() }

        binding = LayoutAppsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.appPlaceholder.openSettings.setOnClickListener {
            val intent =
                Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = android.net.Uri.fromParts("package", packageName, null)
                }
            startActivity(intent)
        }

        val toolbar = binding.appbar.toolbar
        val iconColor = ContextCompat.getColor(this, R.color.surge_text_primary)
        toolbar.setNavigationIconTint(iconColor)
        val overflowIcon = toolbar.overflowIcon?.mutate()
        if (overflowIcon != null) {
            DrawableCompat.setTint(overflowIcon, iconColor)
            toolbar.overflowIcon = overflowIcon
        }
        setSupportActionBar(toolbar)
        supportActionBar?.apply {
            setTitle(R.string.proxied_apps)
            setDisplayHomeAsUpEnabled(true)
            setHomeAsUpIndicator(R.drawable.ic_navigation_close)
        }

        if (!DataStore.proxyApps) {
            DataStore.proxyApps = true
        }

        binding.bypassGroup.check(if (DataStore.bypass) R.id.appProxyModeBypass else R.id.appProxyModeOn)
        binding.bypassGroup.setOnCheckedChangeListener { _, checkedId ->
            when (checkedId) {
                R.id.appProxyModeDisable -> {
                    DataStore.proxyApps = false
                    finish()
                }

                R.id.appProxyModeOn -> DataStore.bypass = false
                R.id.appProxyModeBypass -> DataStore.bypass = true
            }
        }
        binding.autoSelectProxyApps.setOnClickListener { selectProxyApp() }

        binding.list.layoutManager = LinearLayoutManager(this, RecyclerView.VERTICAL, false)
        binding.list.itemAnimator = DefaultItemAnimator().apply { supportsChangeAnimations = false }
        binding.list.adapter = appsAdapter
        ConfigurationEditorMotion.contentReady(this)

        ViewCompat.setOnApplyWindowInsetsListener(binding.root, ListListener)

        binding.search.addTextChangedListener {
            filterApps()
        }

        binding.showSystemApps.isChecked = sysApps
        binding.showSystemApps.setOnCheckedChangeListener { _, isChecked ->
            sysApps = isChecked
            filterApps()
        }

        loadApps()
    }

    private var sysApps = true

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.per_app_proxy_menu, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.action_invert_selections -> {
                if (!appsLoaded) return true
                val unselected = uidByPackage.values.filterNot { it in proxiedUids }
                proxiedUids.clear()
                proxiedUids.addAll(unselected)
                persistSelection()
                refreshSelection()
                sortAndFilter()
                return true
            }

            R.id.action_clear_selections -> {
                proxiedUids.clear()
                DataStore.individual = ""
                refreshSelection()
                sortAndFilter()
                return true
            }

            R.id.action_export_clipboard -> {
                val success =
                    SagerNet.trySetPrimaryClip("${DataStore.bypass}\n${DataStore.individual}")
                Snackbar.make(
                    binding.list,
                    if (success) R.string.action_export_msg else R.string.action_export_err,
                    Snackbar.LENGTH_LONG
                ).useCardSurface().show()
                return true
            }

            R.id.action_import_clipboard -> {
                val proxiedAppString =
                    SagerNet.clipboard.primaryClip?.getItemAt(0)?.text?.toString()
                if (!proxiedAppString.isNullOrEmpty()) {
                    val i = proxiedAppString.indexOf('\n')
                    try {
                        val (enabled, apps) = if (i < 0) {
                            proxiedAppString to ""
                        } else proxiedAppString.substring(
                            0, i
                        ) to proxiedAppString.substring(i + 1)
                        binding.bypassGroup.check(if (enabled.toBoolean()) R.id.appProxyModeBypass else R.id.appProxyModeOn)
                        DataStore.individual = apps
                        Snackbar.make(
                            binding.list, R.string.action_import_msg, Snackbar.LENGTH_LONG
                        ).useCardSurface().show()
                        initProxiedUids(apps)
                        refreshSelection()
                        return true
                    } catch (_: IllegalArgumentException) {
                    }
                }
                Snackbar.make(binding.list, R.string.action_import_err, Snackbar.LENGTH_LONG).useCardSurface().show()
            }
        }
        return super.onOptionsItemSelected(item)
    }

    private fun selectProxyApp() {
        if (!appsLoaded) return
        MaterialAlertDialogBuilder(this).setTitle(R.string.confirm)
            .setMessage(R.string.auto_select_proxy_apps_message)
            .setPositiveButton(R.string.yes) { _, _ ->
                try {
                    val needProxyApps = getAutoProxyApps("").toHashSet()
                    val bypass = DataStore.bypass
                    proxiedUids.clear()
                    for (app in apps) {
                        val needProxy = app.packageName in needProxyApps || app.uid == 1000
                        if (needProxy != bypass) proxiedUids.add(app.uid)
                    }
                    persistSelection()
                    refreshSelection()
                    sortAndFilter()
                } catch (e: Exception) {
                    Logs.e(e)
                }
            }
            .setNegativeButton(R.string.no, null)
            .show()
    }

    private fun getAutoProxyApps(content: String): List<String> {
        var list = listOf<String>()
        try {
            val proxyApps = if (TextUtils.isEmpty(content)) {
                NGUtil.readTextFromAssets(app, "proxy_packagename.txt")
            } else {
                content
            }
            if (!TextUtils.isEmpty(proxyApps)) {
                list = proxyApps.split("\n")
            }
        } catch (_: Exception) {
        }
        return list
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent?) = if (keyCode == KeyEvent.KEYCODE_MENU) {
        val toolbar = binding.appbar.toolbar
        if (toolbar.isOverflowMenuShowing) toolbar.hideOverflowMenu() else toolbar.showOverflowMenu()
    } else super.onKeyUp(keyCode, event)
}
