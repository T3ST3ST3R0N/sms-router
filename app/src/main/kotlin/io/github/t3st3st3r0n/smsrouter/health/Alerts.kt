package io.github.t3st3st3r0n.smsrouter.health

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import io.github.t3st3st3r0n.smsrouter.R
import io.github.t3st3st3r0n.smsrouter.send.KeepAlive

object Alerts {
    @Synchronized
    fun update(c: Context, s: HealthState) {
        KeepAlive.channels(c)
        val manager = c.getSystemService(NotificationManager::class.java)!!
        val active = manager.activeNotifications.associateBy { it.tag }
        val open = c.packageManager.getLaunchIntentForPackage(c.packageName)?.let {
            PendingIntent.getActivity(c, 1, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
        for (problem in Trouble.entries) {
            val text = s.troubles[problem]
            val previous = active[problem.name]
            if (text == null) {
                manager.cancel(problem.name, 2)
                continue
            }
            if (!manager.areNotificationsEnabled() ||
                previous?.notification?.extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString() == text) continue
            val note = Notification.Builder(c, KeepAlive.PROBLEMS)
                .setSmallIcon(android.R.drawable.stat_notify_error)
                .setContentTitle(c.getString(R.string.app_name))
                .setContentText(text).setStyle(Notification.BigTextStyle().bigText(text))
                .setContentIntent(open).setOnlyAlertOnce(true).build()
            try {
                manager.notify(problem.name, 2, note)
            } catch (_: SecurityException) {
                // Permission can change between the check and notify. Home shows the same state.
            }
        }
    }
}
