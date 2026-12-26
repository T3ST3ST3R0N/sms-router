package io.github.t3st3st3r0n.smsrouter.health

import android.Manifest
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings.Secure
import io.github.t3st3st3r0n.smsrouter.App
import io.github.t3st3st3r0n.smsrouter.R
import io.github.t3st3st3r0n.smsrouter.core.Source
import io.github.t3st3st3r0n.smsrouter.data.*
import io.github.t3st3st3r0n.smsrouter.send.SendJob
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.TimeUnit

enum class Trouble {
    SMS_PERMISSION, BATTERY_LIMITS, STUCK, FINAL_FAILURE, NO_SMS, DESTINATION_LOST, RULE_ERROR,
    SERVICE_REFUSED, NOTIFICATION_ACCESS, REMINDER, DATABASE_DAMAGE, CLEANUP, HEARTBEAT_ADDRESS
}

/** [lastFailure] tells a new final failure from one that the user has already seen. */
data class HealthState(val troubles: Map<Trouble, String>, val lastFailure: Long = 0)

object Health {
    private val stuck = TimeUnit.MINUTES.toMillis(30)

    fun nextDelay(counts: Counts, now: Long) =
        counts.oldestWaitingAt?.let { it + stuck - now }?.takeIf { it > 0 }

    fun smsAllowed(c: Context) = listOf(Manifest.permission.READ_SMS, Manifest.permission.RECEIVE_SMS)
        .all { c.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    fun listenerAllowed(c: Context): Boolean {
        val listener = ComponentName(c.packageName, c.packageName + ".receive.NotificationCatcher")
        return if (Build.VERSION.SDK_INT >= 27) {
            c.getSystemService(NotificationManager::class.java)!!.isNotificationListenerAccessGranted(listener)
        } else Secure.getString(c.contentResolver, "enabled_notification_listeners").orEmpty()
            .split(':').any { ComponentName.unflattenFromString(it) == listener }
    }

    fun check(c: Context, now: Long): HealthState {
        val app = c.applicationContext as App
        val exempt = c.getSystemService(PowerManager::class.java)!!.isIgnoringBatteryOptimizations(c.packageName)
        return inspect(c, now, app.messages, app.config, smsAllowed(c), exempt)
    }

    internal fun inspect(c: Context, now: Long, store: MessageStore, config: ConfigStore,
                         permitted: Boolean, exempt: Boolean): HealthState {
        val problems = linkedMapOf<Trouble, String>()
        fun add(t: Trouble, id: Int) { problems[t] = c.getString(id) }
        val counts = store.counts()
        val failed = store.results(State.FAILED)
        if (!permitted) add(Trouble.SMS_PERMISSION, R.string.sms_permission)
        if (!exempt) {
            add(Trouble.BATTERY_LIMITS, R.string.battery_limits)
            if (Settings.lastOpenedAt > 0 && now - Settings.lastOpenedAt >= TimeUnit.DAYS.toMillis(6)) {
                add(Trouble.REMINDER, R.string.open_reminder)
            }
        }
        if (counts.oldestWaitingAt?.let { now - it >= stuck } == true) {
            val waiting = store.results(State.WAITING)
            add(Trouble.STUCK, when {
                "CERTIFICATE" in waiting -> R.string.check_clock
                "REQUEST" in waiting -> R.string.bad_request
                else -> R.string.stuck
            })
        }
        if (failed.any { it != MessageStore.RULE }) {
            add(Trouble.FINAL_FAILURE, if ("DELETED" in failed) R.string.delivery_deleted else R.string.final_failure)
        }
        if (store.ruleRetries().isNotEmpty() || MessageStore.RULE in failed) add(Trouble.RULE_ERROR, R.string.rule_error)
        val since = counts.lastReceivedAt ?: Settings.forwardingSince
        val hours = Settings.silenceHours
        if (hours > 0 && since > 0 && now - since >= TimeUnit.HOURS.toMillis(hours.toLong())) {
            add(Trouble.NO_SMS, R.string.no_sms)
        }
        if (config.lostDestinationIds().isNotEmpty() || config.hasIncomplete()) {
            add(Trouble.DESTINATION_LOST, R.string.lost_destination)
        }
        if (Settings.keepAlive && Settings.serviceRefused) add(Trouble.SERVICE_REFUSED, R.string.service_refused)
        if (config.rules().any { it.enabled && it.source == Source.NOTIFICATION } && !listenerAllowed(c)) {
            add(Trouble.NOTIFICATION_ACCESS, R.string.listener_access)
        }
        if (Settings.databaseDamagedAt > 0 && Settings.databaseDamagedAt != Settings.acknowledgedDamageAt) {
            problems[Trouble.DATABASE_DAMAGE] = c.getString(R.string.damage,
                DateFormat.getDateTimeInstance().format(Date(Settings.databaseDamagedAt)), Settings.replacedCopies)
        }
        if (Settings.cleanupFailed) add(Trouble.CLEANUP, R.string.cleanup_problem)
        if (Settings.heartbeatMinutes > 0 && Settings.heartbeatAddress == null) {
            add(Trouble.HEARTBEAT_ADDRESS, R.string.heartbeat_lost)
        }
        return HealthState(problems, store.lastFailure())
    }

    @Synchronized
    fun refresh(app: App) {
        val now = System.currentTimeMillis()
        SendJob.scheduleHealth(app, nextDelay(app.messages.counts(), now))
        Alerts.update(app, check(app, now))
    }
}
