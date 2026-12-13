package io.nekohasekai.sagernet.ui

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class AppManagerPerformanceWiringTest {
    private val source = File("src/main/java/io/nekohasekai/sagernet/ui/AppManagerActivity.kt").readText()

    @Test fun openingUsesTheInitializedPackageSnapshot() {
        assertFalse(source.contains("PackageCache.reload()"))
        assertTrue(source.contains("PackageCache.loaded.withLock { PackageCache.installedPackages }"))
        assertTrue(source.substringAfter("private fun loadApps()").substringBefore("override fun onCreate")
            .contains("withContext(Dispatchers.IO)"))
    }

    @Test fun rowIconsUseABoundedCacheAndOffMainDecodeAndCancelOnRecycle() {
        assertTrue(source.contains("LruCache<String, Bitmap>(64)"))
        assertTrue(source.contains("Dispatchers.IO.limitedParallelism(2)"))
        val bind = source.substringAfter("fun bind(app: ProxiedApp)").substringBefore("fun clearIcon()")
        assertTrue(bind.indexOf("icons.get(app.packageName)") in 0 until bind.indexOf("withContext(iconDispatcher)"))
        assertTrue(bind.contains("iconJob?.cancel()"))
        assertTrue(bind.contains("binding.itemicon.setImageDrawable(null)"))
        assertTrue(source.contains("onViewRecycled(holder: AppViewHolder) = holder.clearIcon()"))
    }

    @Test fun rowTapRefreshesMatchingUidsWithoutRebindingTheirIcons() {
        val click = source.substringAfter("override fun onClick").substringBefore("private inner class AppsAdapter")
        assertTrue(click.contains("appsAdapter.notifyUidChanged(uid)"))
        assertFalse(click.contains("notifyItemRangeChanged"))
        assertTrue(source.contains("if (app.uid == uid) notifyItemChanged(index, SWITCH)"))
        assertTrue(source.contains("if (SWITCH in payloads) holder.bindSelection()"))
    }
}
