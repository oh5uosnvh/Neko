package io.nekohasekai.sagernet.utils

import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.Handler
import android.os.Looper
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.ktx.Logs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

object DefaultNetworkListener {
    // The service and its callbacks share one main-thread ordering, including on old Android.
    private val mainHandler = Handler(Looper.getMainLooper())
    private class Listener(val beforeChange: () -> Unit, val published: (Network?, String?) -> Unit)
    private val listeners = mutableMapOf<Any, Listener>()
    private var registered: Callback? = null
    private val current = UnderlaySnapshot<Network>()
    // LinkProperties can name a device before NetworkInterface can resolve its index.
    // Android need not send another properties change when that index becomes visible.
    private val retryIndex: Runnable = Runnable {
        if (registered != null && current.needsIndex) {
            val publishedName = publishUnderlay()
            if (publishedName != null) listeners.values.forEach { it.published(current.network, publishedName) }
        }
    }
    private val request = NetworkRequest.Builder()
        .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED)
        .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
        .build()

    suspend fun start(key: Any, beforeChange: () -> Unit = {}, listener: (Network?, String?) -> Unit) = withContext(Dispatchers.Main.immediate) {
        if (registered == null) {
            val callback = Callback()
            val cm = SagerNet.connectivity
            try {
                when {
                    Build.VERSION.SDK_INT >= 31 -> cm.registerBestMatchingNetworkCallback(request, callback, mainHandler)
                    Build.VERSION.SDK_INT >= 26 -> cm.requestNetwork(request, callback, mainHandler)
                    else -> cm.requestNetwork(request, callback)
                }
                registered = callback
            } catch (e: Exception) {
                Logs.w(e) // Never substitute activeNetwork: it can be our own VPN.
            }
        }
        listeners[key] = Listener(beforeChange, listener)
        listener(current.network, publishUnderlay())
    }

    // Publish only the NOT_VPN network selected by ConnectivityManager. Without a valid
    // interface index, report loss instead of guessing the first up interface (possibly tun0).
    private fun publishUnderlay(): String? {
        val name = current.name.takeIf { current.network != null }.orEmpty()
        val index = if (name.isEmpty()) 0 else try {
            java.net.NetworkInterface.getByName(name)?.index ?: 0
        } catch (_: java.net.SocketException) { 0 }
        val published = current.resolveIndex(index)
        mainHandler.removeCallbacks(retryIndex)
        if (registered != null && current.needsIndex) mainHandler.postDelayed(retryIndex, current.retryDelayMs)
        libcore.Libcore.updateDefaultInterface(published.orEmpty(), index.coerceAtLeast(0))
        return published
    }

    /** Called on the main thread before core teardown, never from the IO close worker. */
    fun stop(key: Any) {
        listeners.remove(key)
        if (listeners.isEmpty()) {
            val old = registered
            registered = null
            current.clear()
            publishUnderlay()
            if (old != null) try {
                SagerNet.connectivity.unregisterNetworkCallback(old)
            } catch (e: Exception) {
                Logs.w(e)
            }
        }
    }

    private class Callback : ConnectivityManager.NetworkCallback() {
        private var lastLinkSignature: String? = null
        private var lastCapabilitiesSignature: String? = null

        private fun dispatch(update: () -> Boolean) {
            val deliver = Runnable {
                if (registered === this && update()) {
                    // Native interface publication can synchronously reset active connections.
                    listeners.values.forEach { it.beforeChange() }
                    val publishedName = publishUnderlay()
                    listeners.values.forEach { it.published(current.network, publishedName) }
                }
            }
            if (Looper.myLooper() == Looper.getMainLooper()) deliver.run() else mainHandler.post(deliver)
        }

        override fun onAvailable(network: Network) = dispatch {
            lastLinkSignature = null
            lastCapabilitiesSignature = null
            // From O onward the ordered LinkProperties callback supplies the snapshot. Older
            // versions do not guarantee it immediately follows onAvailable.
            val initial = if (Build.VERSION.SDK_INT < 26) SagerNet.connectivity.getLinkProperties(network)?.interfaceName else null
            current.available(network, initial)
        }
        override fun onLinkPropertiesChanged(network: Network, link: LinkProperties) = dispatch {
            if (current.network != network) return@dispatch false
            val signature = link.toString()
            val changed = lastLinkSignature != signature
            lastLinkSignature = signature
            current.properties(network, link.interfaceName) || changed
        }
        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) = dispatch {
            if (current.network != network) return@dispatch false
            val signature = capabilities.toString()
            val changed = lastCapabilitiesSignature != signature
            lastCapabilitiesSignature = signature
            changed
        }
        override fun onLost(network: Network) = dispatch {
            lastLinkSignature = null
            lastCapabilitiesSignature = null
            current.lost(network)
        }
    }
}

/** A late loss or LinkProperties callback from the previous default cannot undo a handover. */
internal class UnderlaySnapshot<N : Any> {
    var network: N? = null
        private set
    var name: String? = null
        private set
    fun available(next: N, initialName: String?): Boolean {
        if (network == next) return false
        retryDelayMs = 0L
        network = next
        name = initialName
        return true
    }
    fun properties(source: N, newName: String?): Boolean {
        if (network != source || name == newName) return false
        name = newName
        retryDelayMs = 0L
        return true
    }
    fun lost(source: N): Boolean {
        if (network != source) return false
        clear()
        return true
    }
    var retryDelayMs = 0L
        private set
    val needsIndex: Boolean get() = retryDelayMs > 0

    fun resolveIndex(index: Int): String? {
        val published = name?.takeIf { network != null && it.isNotEmpty() && index > 0 }
        retryDelayMs = if (!name.isNullOrEmpty() && published == null) {
            (retryDelayMs * 2).coerceIn(250L, 5_000L)
        } else 0L
        return published
    }

    fun clear() { network = null; name = null; retryDelayMs = 0L }
}
