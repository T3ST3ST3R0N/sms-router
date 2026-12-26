package io.github.t3st3st3r0n.smsrouter.send

import android.app.*
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.provider.Settings as SystemSettings
import io.github.t3st3st3r0n.smsrouter.R
import io.github.t3st3st3r0n.smsrouter.data.Settings

object KeepAlive {
    const val RUNNING = "running"
    const val PROBLEMS = "problems"

    fun channels(c: Context) {
        c.getSystemService(NotificationManager::class.java)!!.createNotificationChannels(listOf(
            NotificationChannel(RUNNING, c.getString(R.string.running), NotificationManager.IMPORTANCE_MIN),
            NotificationChannel(PROBLEMS, c.getString(R.string.problems), NotificationManager.IMPORTANCE_HIGH),
        ))
    }

    fun hideNotificationIntent(c: Context) = Intent(SystemSettings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
        .putExtra(SystemSettings.EXTRA_APP_PACKAGE, c.packageName)
        .putExtra(SystemSettings.EXTRA_CHANNEL_ID, RUNNING)

    /** True from startForeground until the service is told to stop. Guarded by this object. */
    internal var foreground = false

    /**
     * Android crashes the app if a service is stopped between startForegroundService and startForeground. So a service
     * that is still starting is not stopped here: it reads the switch itself once it is in the foreground.
     */
    @Synchronized
    fun apply(c: Context) {
        val intent = Intent(c, KeepAliveService::class.java)
        try {
            if (Settings.keepAlive) {
                // A plain start makes no new promise to call startForeground, so it can be stopped at any time.
                (if (foreground) c.startService(intent) else c.startForegroundService(intent)) ?: refused(true)
            } else {
                if (foreground) {
                    foreground = false
                    c.stopService(intent)
                }
                refused(false)
            }
        } catch (_: RuntimeException) {
            refused(Settings.keepAlive)
        }
    }

    internal fun refused(value: Boolean) {
        if (Settings.serviceRefused != value) runCatching { Settings.serviceRefused = value }
    }
}

class KeepAliveService : Service() {
    private val network by lazy { getSystemService(ConnectivityManager::class.java)!! }
    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            if (Settings.keepAlive) runCatching { Pipeline.kick(applicationContext) }
        }
    }
    private var registered = false

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // First, even if the switch is off again by now: see KeepAlive.apply.
        try {
            KeepAlive.channels(this)
            val settings = PendingIntent.getActivity(this, 0, KeepAlive.hideNotificationIntent(this),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            startForeground(1, Notification.Builder(this, KeepAlive.RUNNING)
                .setSmallIcon(android.R.drawable.stat_notify_sync)
                .setContentTitle(getString(R.string.app_name))
                .setContentText(getString(R.string.running_info))
                .setOngoing(true).setContentIntent(settings).build())
            synchronized(KeepAlive) {
                KeepAlive.foreground = Settings.keepAlive
                if (!KeepAlive.foreground) {
                    // With the id, a start that arrived in the meantime keeps the service.
                    stopSelf(startId)
                    return START_NOT_STICKY
                }
            }
            if (!registered) {
                network.registerDefaultNetworkCallback(callback)
                registered = true
            }
            KeepAlive.refused(false)
        } catch (_: RuntimeException) {
            KeepAlive.refused(Settings.keepAlive)
            synchronized(KeepAlive) { KeepAlive.foreground = false }
            stopSelf(startId)
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onDestroy() {
        synchronized(KeepAlive) { KeepAlive.foreground = false }
        if (registered) runCatching { network.unregisterNetworkCallback(callback) }
        super.onDestroy()
    }
}
