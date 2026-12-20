package moe.matsuri.nb4a

import android.content.Context
import android.net.ConnectivityManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Build.VERSION_CODES
import androidx.annotation.RequiresApi
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.bg.ServiceNotification
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.ktx.Logs
import io.nekohasekai.sagernet.ktx.app
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import io.nekohasekai.sagernet.utils.PackageCache
import libcore.BoxPlatformInterface
import libcore.NB4AInterface
import java.net.InetSocketAddress

class NativeInterface : BoxPlatformInterface, NB4AInterface {

    //  libbox interface

    override fun autoDetectInterfaceControl(fd: Int) {
        val vpn = DataStore.vpnService ?: return
        if (!vpn.protect(fd)) {
            error("VpnService.protect failed for fd $fd")
        }
    }

    override fun openTun(singTunOptionsJson: String, tunPlatformOptionsJson: String): Long {
        val vpn = DataStore.vpnService ?: error("no VpnService")
        return vpn.startVpn(singTunOptionsJson, tunPlatformOptionsJson).toLong()
    }

    override fun useProcFS(): Boolean {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.Q
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    override fun findConnectionOwner(
        ipProto: Int, srcIp: String, srcPort: Int, destIp: String, destPort: Int
    ): Int {
        return SagerNet.connectivity.getConnectionOwnerUid(
            ipProto, InetSocketAddress(srcIp, srcPort), InetSocketAddress(destIp, destPort)
        )
    }

    override fun packageNameByUid(uid: Int): String {
        if (uid <= 1000L) return "android"
        if (PackageCache.isLoaded()) {
            PackageCache.uidMap[uid]?.firstOrNull()?.let { return it }
        }
        // Do not block the first routed packet on the full installed-package scan.
        // ConnectivityManager already gave us the UID; resolve only that UID here.
        return app.packageManager.getPackagesForUid(uid)?.firstOrNull().orEmpty()
    }

    override fun uidByPackageName(packageName: String): Int {
        if (!PackageCache.isLoaded()) return 0
        return PackageCache[packageName] ?: 0
    }

    @Suppress("DEPRECATION")
    override fun wifiState(): String = optionalWifiState {
        val manager = app.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        manager?.connectionInfo?.let { it.ssid to it.bssid }
    }

    // nb4a interface

    override fun useOfficialAssets(): Boolean {
        return DataStore.rulesProvider == 0
    }

    override fun selector_OnProxySelected(selectorTag: String, tag: String) {
        if (selectorTag != "proxy") {
            Logs.d("other selector: $selectorTag")
            return
        }
        val service = DataStore.baseService ?: return
        val data = service.data
        val proxy = data.proxy ?: return
        if (!proxy.isInitialized()) return
        val id = proxy.config.profileTagMap.entries.firstOrNull { it.value == tag }?.key ?: return
        val ticket = data.controlRoute.begin(id)
        val selectionAtSwitch = DataStore.selectedProxy
        // SelectOutbound calls back synchronously. Do not reset from inside that native
        // call or block the service main thread on a concurrent reset/close.
        data.serviceScope.launch {
            val ent = withContext(Dispatchers.IO) {
                if (!data.controlRoute.isLatest(ticket)) return@withContext null
                proxy.box.resetConnections()
                SagerDatabase.proxyDao.getById(id)
            } ?: return@launch
            // A later selection (including A -> B -> A), stop or replacement core owns the route now.
            if (DataStore.baseService !== service || data.proxy !== proxy || !data.controlRoute.isLatest(ticket)) return@launch
            // An app-initiated switch already persisted its choice; never undo the next tap.
            if (selectionAtSwitch != id && DataStore.selectedProxy == selectionAtSwitch) DataStore.selectedProxy = id
            DataStore.currentProfile = id
            proxy.looper?.selectMain(id)
            proxy.displayProfileName = ServiceNotification.genTitle(ent)
            if (data.controlRoute.confirm(ticket)) data.binder.broadcast { it.cbSelectorUpdate(id) }
            data.notification?.postNotificationTitle(proxy.displayProfileName)
        }
    }

}
