package io.nekohasekai.sagernet.bg

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.RemoteCallbackList
import android.os.RemoteException
import io.nekohasekai.sagernet.aidl.ISubscriptionUpdates
import io.nekohasekai.sagernet.aidl.ISubscriptionUpdatesCallback
import io.nekohasekai.sagernet.group.GroupUpdater
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch

/** The periodic worker runs in :bg. Mirror only its active IDs, not its locks or cancellation. */
class SubscriptionUpdateMonitor : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val callbacks = RemoteCallbackList<ISubscriptionUpdatesCallback>()
    private var activeIds = longArrayOf()

    private val binder = object : ISubscriptionUpdates.Stub() {
        override fun subscribe(callback: ISubscriptionUpdatesCallback) {
            scope.launch {
                if (callbacks.register(callback)) deliver(callback, activeIds)
            }
        }

        override fun unsubscribe(callback: ISubscriptionUpdatesCallback) {
            scope.launch { callbacks.unregister(callback) }
        }
    }

    override fun onCreate() {
        super.onCreate()
        scope.launch {
            GroupUpdater.updateStates.collect { states ->
                val next = states.keys.sorted().toLongArray()
                if (activeIds.contentEquals(next)) return@collect
                activeIds = next
                val count = callbacks.beginBroadcast()
                try {
                    for (index in 0 until count) deliver(callbacks.getBroadcastItem(index), next)
                } finally {
                    callbacks.finishBroadcast()
                }
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onDestroy() {
        scope.cancel()
        callbacks.kill()
        super.onDestroy()
    }

    private fun deliver(callback: ISubscriptionUpdatesCallback, ids: LongArray) {
        try {
            callback.onActiveGroups(ids)
        } catch (_: RemoteException) {
            // RemoteCallbackList removes dead clients.
        }
    }

    companion object {
        internal fun activeGroups(context: Context) = callbackFlow<Set<Long>> {
            var remote: ISubscriptionUpdates? = null
            val callback = object : ISubscriptionUpdatesCallback.Stub() {
                override fun onActiveGroups(groupIds: LongArray) {
                    trySend(groupIds.toSet())
                }
            }
            val connection = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName, service: IBinder) {
                    val monitor = ISubscriptionUpdates.Stub.asInterface(service)
                    remote = monitor
                    try {
                        monitor.subscribe(callback)
                    } catch (_: RemoteException) {
                        trySend(emptySet())
                    }
                }

                override fun onServiceDisconnected(name: ComponentName) {
                    remote = null
                    trySend(emptySet())
                }
            }
            val app = context.applicationContext
            // Bind from the visible strip's main-thread collector; stop with its view lifecycle.
            val bound = app.bindService(Intent(app, SubscriptionUpdateMonitor::class.java), connection,
                Context.BIND_AUTO_CREATE)
            if (!bound) trySend(emptySet())
            awaitClose {
                try {
                    remote?.unsubscribe(callback)
                } catch (_: RemoteException) {
                    // The host process has exited.
                } finally {
                    if (bound) app.unbindService(connection)
                }
            }
        }
    }
}
