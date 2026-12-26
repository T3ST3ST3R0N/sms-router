package io.github.t3st3st3r0n.smsrouter.health

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.github.t3st3st3r0n.smsrouter.R
import io.github.t3st3st3r0n.smsrouter.data.Settings
import io.github.t3st3st3r0n.smsrouter.send.KeepAlive

/**
 * One alert per problem. This runs after every message, so an alert that the user swiped away stays away until the
 * problem is solved and returns, its text changes, or another delivery fails.
 */
object Alerts {
    internal const val PROBLEM = "problem"
    internal const val ALERT = "alert"

    private fun dismissed(problem: Trouble, text: String, failure: Long): Boolean {
        val seen = Settings.dismissedAlert(problem.name) ?: return false
        return seen.substringAfter(' ') == text && failure <= (seen.substringBefore(' ').toLongOrNull() ?: 0)
    }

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
                Settings.dismissAlert(problem.name, null)
                continue
            }
            val failure = if (problem == Trouble.FINAL_FAILURE || problem == Trouble.RULE_ERROR) s.lastFailure else 0
            if (dismissed(problem, text, failure)) continue
            if (!manager.areNotificationsEnabled() ||
                previous?.notification?.extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString() == text) continue
            val dismiss = PendingIntent.getBroadcast(c, problem.ordinal,
                Intent(c, AlertDismissedReceiver::class.java).putExtra(PROBLEM, problem.name).putExtra(ALERT, "$failure $text"),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val note = Notification.Builder(c, KeepAlive.PROBLEMS)
                .setSmallIcon(android.R.drawable.stat_notify_error)
                .setContentTitle(c.getString(R.string.app_name))
                .setContentText(text).setStyle(Notification.BigTextStyle().bigText(text))
                .setContentIntent(open).setDeleteIntent(dismiss).setOnlyAlertOnce(true).build()
            try {
                manager.notify(problem.name, 2, note)
            } catch (_: SecurityException) {
                // Permission can change between the check and notify. Home shows the same state.
            }
        }
    }
}

/** Android calls this when the user swipes an alert away, not when the app removes it. */
class AlertDismissedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val problem = intent.getStringExtra(Alerts.PROBLEM) ?: return
        // If it cannot be saved, the alert only comes back.
        runCatching { Settings.dismissAlert(problem, intent.getStringExtra(Alerts.ALERT)) }
    }
}
