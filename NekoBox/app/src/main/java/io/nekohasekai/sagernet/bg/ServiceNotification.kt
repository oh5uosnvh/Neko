package io.nekohasekai.sagernet.bg

import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
import android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED
import android.net.Uri
import android.os.Build
import android.view.View
import android.text.format.Formatter
import android.widget.RemoteViews
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import io.nekohasekai.sagernet.Action
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.aidl.SpeedDisplayData
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.ktx.app
import io.nekohasekai.sagernet.ktx.getColorAttr
import io.nekohasekai.sagernet.ktx.runOnMainDispatcher
import io.nekohasekai.sagernet.ui.SwitchActivity
import io.nekohasekai.sagernet.ipinfo.AddressRedactor
import io.nekohasekai.sagernet.utils.Theme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

/**
 * User can customize visibility of notification since Android 8.
 * The default visibility:
 *
 * Android 8.x: always visible due to system limitations
 * VPN:         always invisible because of VPN notification/icon
 * Other:       always visible
 *
 * See also: https://github.com/aosp-mirror/platform_frameworks_base/commit/070d142993403cc2c42eca808ff3fafcee220ac4
 */
class ServiceNotification(
    private val service: BaseService.Interface, title: String,
    channel: String, visible: Boolean = false,
) : BroadcastReceiver() {
    companion object {
        private const val ROUTE_ACTION = "io.nekohasekai.sagernet.NOTIFICATION_ROUTE_MODE"
        private const val ROUTE_TARGET = "route_target"

        val flags =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0

        fun genTitle(ent: ProxyEntity): String {
            val safeName = AddressRedactor.beanTitle(
                ent.requireBean(),
                DataStore.hideNodeAddress,
            )
            val gn = if (DataStore.showGroupInNotification)
                SagerDatabase.groupDao.getById(ent.groupId)?.displayName() else null
            return if (gn == null) safeName else "[$gn] $safeName"
        }
    }

    private val notificationId = if (channel == "service-proxy") 2 else 1
    private val context = service as Context
    private val isVpn = service is VpnService
    private val routeTapUri = Uri.fromParts("neko-notification", UUID.randomUUID().toString(), null)
    private val routeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != ROUTE_ACTION || intent.data != routeTapUri ||
                service.data.notification !== this@ServiceNotification ||
                !service.data.state.connected || service.data.destroyed || DataStore.selectedProxy == 0L) return
            val target = intent.getIntExtra(ROUTE_TARGET, -1)
            // An already consumed button cannot flip the mode back on a double tap.
            if (target !in 0..1 || DataStore.routeMode == target) return
            DataStore.routeMode = target
            service.reload(ReloadReason.RouteModeChanged)
        }
    }
    private var expandedTitle = title
    private var expandedSpeed: CharSequence = ""
    private var destroyed = false

    var listenPostSpeed = true

    @Volatile
    private var lastHideNodeAddress = DataStore.hideNodeAddress

    suspend fun postNotificationSpeedUpdate(stats: SpeedDisplayData) {
        val currentHide = DataStore.hideNodeAddress
        val updatedTitle = if (currentHide != lastHideNodeAddress) {
            lastHideNodeAddress = currentHide
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                service.data.proxy?.profile?.let { genTitle(it) }
            }
        } else {
            null
        }
        useBuilder {
            if (updatedTitle != null) {
                expandedTitle = updatedTitle
                it.setContentTitle(updatedTitle)
            }
            if (showDirectSpeed) {
                val speedDetail = (service as Context).getString(
                    R.string.speed_detail, service.getString(
                        R.string.speed, Formatter.formatFileSize(service, stats.txRateProxy)
                    ), service.getString(
                        R.string.speed, Formatter.formatFileSize(service, stats.rxRateProxy)
                    ), service.getString(
                        R.string.speed,
                        Formatter.formatFileSize(service, stats.txRateDirect)
                    ), service.getString(
                        R.string.speed,
                        Formatter.formatFileSize(service, stats.rxRateDirect)
                    )
                )
                expandedSpeed = speedDetail
                if (!isVpn) it.setStyle(NotificationCompat.BigTextStyle().bigText(speedDetail))
                it.setContentText(speedDetail)
            } else {
                val speedSimple = (service as Context).getString(
                    R.string.traffic, service.getString(
                        R.string.speed, Formatter.formatFileSize(service, stats.txRateProxy)
                    ), service.getString(
                        R.string.speed, Formatter.formatFileSize(service, stats.rxRateProxy)
                    )
                )
                expandedSpeed = speedSimple
                it.setContentText(speedSimple)
            }
            it.setSubText(
                service.getString(
                    R.string.traffic,
                    Formatter.formatFileSize(service, stats.txTotal),
                    Formatter.formatFileSize(service, stats.rxTotal)
                )
            )
        }
        update()
    }

    suspend fun postNotificationTitle(newTitle: String) {
        useBuilder {
            expandedTitle = newTitle
            it.setContentTitle(newTitle)
        }
        update()
    }

    suspend fun postNotificationWakeLockStatus(acquired: Boolean) {
        useBuilder {
            it.priority =
                if (acquired) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_LOW
        }
        update()
    }

    private val showDirectSpeed = DataStore.showDirectSpeed

    private val builder = NotificationCompat.Builder(service as Context, channel)
        .setWhen(0)
        .setTicker(service.getString(R.string.forward_success))
        .setContentTitle(title)
        .setOnlyAlertOnce(true)
        .setContentIntent(SagerNet.configureIntent(service))
        .setSmallIcon(R.drawable.ic_service_active)
        .setLargeIcon(android.graphics.BitmapFactory.decodeResource((service as Context).resources, R.mipmap.ic_launcher))
        .setCategory(NotificationCompat.CATEGORY_SERVICE)
        .setPriority(if (visible) NotificationCompat.PRIORITY_LOW else NotificationCompat.PRIORITY_MIN)

    private val stopAction = broadcastAction(Action.CLOSE)
    private val switchAction = PendingIntent.getActivity(context, 0, Intent(context, SwitchActivity::class.java), flags)
    private val resetAction = broadcastAction(Action.RESET_UPSTREAM_CONNECTIONS)
    private val buildLock = Mutex()

    private suspend fun useBuilder(f: (NotificationCompat.Builder) -> Unit) {
        buildLock.withLock {
            f(builder)
        }
    }

    init {
        service as Context

        Theme.apply(app)
        Theme.apply(service)
        builder.color = service.getColorAttr(R.attr.colorPrimary)

        service.registerReceiver(this, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        })

        if (isVpn) {
            ContextCompat.registerReceiver(context, routeReceiver, IntentFilter(ROUTE_ACTION).apply {
                addDataScheme(routeTapUri.scheme!!)
            }, ContextCompat.RECEIVER_NOT_EXPORTED)
            builder.setStyle(NotificationCompat.DecoratedCustomViewStyle())
        } else {
            builder.addAction(0, context.getText(R.string.stop), stopAction)
            builder.addAction(0, context.getText(R.string.action_switch), switchAction)
            builder.addAction(0, context.getText(R.string.reset_connections), resetAction)
        }

        runOnMainDispatcher { show() }
    }

    private fun broadcastAction(action: String) = PendingIntent.getBroadcast(
        context, 0, Intent(action).setPackage(context.packageName), flags,
    )

    private fun routeAction(target: Int) = PendingIntent.getBroadcast(
        context, target,
        Intent(ROUTE_ACTION, routeTapUri).setPackage(context.packageName).putExtra(ROUTE_TARGET, target), flags,
    )

    // Native expanded templates only allocate up to three action slots. Use an explicit
    // four-button row for VPN, while preserving the system header and collapsed card.
    private fun buildNotification(): android.app.Notification {
        if (isVpn) {
            val currentMode = DataStore.routeMode
            val target = if (currentMode == 1) 0 else 1
            builder.setCustomBigContentView(RemoteViews(context.packageName, R.layout.notification_vpn_expanded).apply {
                setTextViewText(R.id.vpn_notification_title, expandedTitle)
                setTextViewText(R.id.vpn_notification_speed, expandedSpeed)
                setViewVisibility(R.id.vpn_notification_speed,
                    if (expandedSpeed.isEmpty()) View.GONE else View.VISIBLE)
                setOnClickPendingIntent(R.id.vpn_notification_stop, stopAction)
                setOnClickPendingIntent(R.id.vpn_notification_switch, switchAction)
                setOnClickPendingIntent(R.id.vpn_notification_reset, resetAction)
                setTextViewText(R.id.vpn_notification_route, context.getText(
                    if (currentMode == 1) R.string.notification_route_global else R.string.notification_route_smart))
                setOnClickPendingIntent(R.id.vpn_notification_route, routeAction(target))
            })
        }
        return builder.build()
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_SCREEN_ON) {
            service.data.screenOn()
            listenPostSpeed = service.data.state == BaseService.State.Connected
        } else if (service.data.state == BaseService.State.Connected) {
            listenPostSpeed = false
        }
    }


    private fun startForegroundCompat(built: android.app.Notification) {
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                val fgsType = if (service is VpnService) {
                    FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED
                } else {
                    FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                }
                (service as Service).startForeground(notificationId, built, fgsType)
            } else {
                (service as Service).startForeground(notificationId, built)
            }
        } catch (e: Exception) {
            Toast.makeText(
                SagerNet.application,
                "startForeground: $e",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    /** Synchronously satisfies Android 8+ `startForeground()` contract on the main thread. */
    fun showImmediate() {
        if (!destroyed) startForegroundCompat(buildNotification())
    }

    private suspend fun show() =
        useBuilder {
            if (!destroyed) startForegroundCompat(buildNotification())
        }

    private suspend fun update() = withContext(Dispatchers.Main.immediate) {
        useBuilder {
            if (!destroyed) NotificationManagerCompat.from(context).notify(notificationId, buildNotification())
        }
    }

    fun destroy() {
        if (destroyed) return
        destroyed = true
        if (isVpn) {
            context.unregisterReceiver(routeReceiver)
            routeAction(0).cancel()
            routeAction(1).cancel()
        }
        listenPostSpeed = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            (service as Service).stopForeground(Service.STOP_FOREGROUND_REMOVE)
        } else {
            (service as Service).stopForeground(true)
        }
        service.unregisterReceiver(this)
    }
}
