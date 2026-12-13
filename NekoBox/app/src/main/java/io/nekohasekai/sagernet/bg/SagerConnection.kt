package io.nekohasekai.sagernet.bg

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.RemoteException
import io.nekohasekai.sagernet.Action
import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.aidl.ISagerNetService
import io.nekohasekai.sagernet.aidl.ISagerNetServiceCallback
import io.nekohasekai.sagernet.aidl.SpeedDisplayData
import io.nekohasekai.sagernet.aidl.TrafficData
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.ktx.Logs
import io.nekohasekai.sagernet.ktx.runOnMainDispatcher

class SagerConnection(
    private var connectionId: Int,
    private var listenForDeath: Boolean = false
) {

    companion object {
        val serviceClass
            get() = when (DataStore.serviceMode) {
                Key.MODE_PROXY -> ProxyService::class
                Key.MODE_VPN -> VpnService::class
                else -> throw UnknownError()
            }.java

        const val CONNECTION_ID_SHORTCUT = 0
        const val CONNECTION_ID_TILE = 1
        const val CONNECTION_ID_MAIN_ACTIVITY_FOREGROUND = 2
        const val CONNECTION_ID_MAIN_ACTIVITY_BACKGROUND = 3
        const val CONNECTION_ID_RESTART_BG = 4

        var restartingApp = false
    }

    interface Callback {
        // smaller ISagerNetServiceCallback

        fun cbSpeedUpdate(stats: SpeedDisplayData) {}
        fun cbTrafficUpdate(data: TrafficData) {}
        fun cbTrafficBatch(stats: List<TrafficData>) { stats.forEach(::cbTrafficUpdate) }
        fun cbSelectorUpdate(id: Long) {}

        fun stateChanged(state: BaseService.State, profileName: String?, msg: String?)

        fun missingPlugin(profileName: String, pluginName: String) {}

        fun onServiceConnected(service: ISagerNetService)

        /**
         * Different from Android framework, this method will be called even when you call `detachService`.
         */
        fun onServiceDisconnected() {}
        fun onBinderDied() {}
    }

    private var active: Binding? = null
    private inner class Binding(private val callback: Callback?) : ServiceConnection {
        private var registration: Registration? = null
        val service get() = registration?.service

        private inner class Registration(val binder: IBinder, val service: ISagerNetService) :
            ISagerNetServiceCallback.Stub(), IBinder.DeathRecipient {
            var registered = false

            private fun dispatch(action: () -> Unit) {
                runOnMainDispatcher {
                    if (active === this@Binding && registration === this@Registration) action()
                }
            }

            override fun stateChanged(state: Int, profileName: String?, msg: String?) {
                val value = BaseService.State.entries.getOrNull(state) ?: return
                dispatch {
                    DataStore.serviceState = value
                    callback?.stateChanged(value, profileName, msg)
                }
            }
            override fun cbSpeedUpdate(stats: SpeedDisplayData) = dispatch { callback?.cbSpeedUpdate(stats) }
            override fun cbTrafficUpdate(stats: TrafficData) = dispatch { callback?.cbTrafficUpdate(stats) }
            override fun cbTrafficBatch(stats: List<TrafficData>) = dispatch { callback?.cbTrafficBatch(stats) }
            override fun cbSelectorUpdate(id: Long) = dispatch { callback?.cbSelectorUpdate(id) }
            override fun missingPlugin(profileName: String, pluginName: String) =
                dispatch { callback?.missingPlugin(profileName, pluginName) }

            override fun binderDied() = dispatch {
                detach()
                callback?.onServiceDisconnected()
                if (!restartingApp) callback?.onBinderDied()
            }
        }

        fun register() {
            val current = registration ?: return
            try {
                current.service.registerCallback(current, connectionId)
                current.registered = true
            } catch (_: RemoteException) {
                // The restart-only binding intentionally exits during registration.
                if (listenForDeath) {
                    Logs.w("vpn-ui bind=registration-failed")
                    current.binderDied()
                }
            }
        }

        override fun onServiceConnected(name: ComponentName?, binder: IBinder) {
            if (active !== this) return
            detach()
            val service = ISagerNetService.Stub.asInterface(binder) ?: return
            val current = Registration(binder, service)
            registration = current
            try {
                if (listenForDeath) binder.linkToDeath(current, 0)
            } catch (_: RemoteException) {
                current.binderDied()
                return
            }
            register()
            if (registration === current) callback?.onServiceConnected(service)
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            if (active !== this || registration == null) return
            detach()
            callback?.onServiceDisconnected()
        }

        override fun onBindingDied(name: ComponentName?) = terminalBinding()
        override fun onNullBinding(name: ComponentName?) = terminalBinding()

        private fun terminalBinding() {
            if (active !== this) return
            detach()
            Logs.w("vpn-ui bind=terminal")
            callback?.onServiceDisconnected()
        }

        fun detach() {
            val current = registration ?: return
            registration = null
            if (current.registered) try {
                current.service.unregisterCallback(current)
            } catch (_: RemoteException) { }
            if (listenForDeath) try {
                current.binder.unlinkToDeath(current, 0)
            } catch (_: NoSuchElementException) { }
        }
    }

    val service: ISagerNetService? get() = active?.service

    fun updateConnectionId(id: Int) {
        connectionId = id
        active?.register()
    }

    fun connect(context: Context, callback: Callback?) {
        if (active != null) return
        val binding = Binding(callback)
        active = binding
        val intent = Intent(context, serviceClass).setAction(Action.SERVICE)
        if (!context.bindService(intent, binding, Context.BIND_AUTO_CREATE)) {
            disconnect(context)
            Logs.w("vpn-ui bind=rejected")
            callback?.onServiceDisconnected()
        }
    }

    fun disconnect(context: Context) {
        val binding = active ?: return
        active = null
        binding.detach()
        try {
            context.unbindService(binding)
        } catch (_: IllegalArgumentException) {
        }   // ignore
    }
}
