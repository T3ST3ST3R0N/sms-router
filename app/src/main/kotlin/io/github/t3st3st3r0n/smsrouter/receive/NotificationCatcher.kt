package io.github.t3st3st3r0n.smsrouter.receive

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import io.github.t3st3st3r0n.smsrouter.App
import io.github.t3st3st3r0n.smsrouter.core.*
import io.github.t3st3st3r0n.smsrouter.data.MessageStore
import io.github.t3st3st3r0n.smsrouter.send.Pipeline
import java.util.UUID
import java.util.concurrent.Executors

class NotificationCatcher : NotificationListenerService() {
    private val worker = Executors.newSingleThreadExecutor()
    private val app by lazy { application as App }
    private val intake by lazy { NotificationIntake(app, app.messages, app.config::rules) }

    fun toMessage(sbn: StatusBarNotification): Message? = intake.toMessage(sbn)

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val received = System.currentTimeMillis()
        worker.execute {
            // A malformed notification from another app must never take down the SMS receiver.
            runCatching {
                if (intake.accept(sbn, received)) Pipeline.kick(app)
            }
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        worker.execute { intake.removed(sbn.key) }
    }

    override fun onDestroy() {
        worker.shutdown()
        super.onDestroy()
    }

    companion object {
        fun sync(c: Context, rules: List<Rule>) {
            val name = ComponentName(c, NotificationCatcher::class.java)
            val state = if (rules.any { it.enabled && it.source == Source.NOTIFICATION && !apps(it.condition).isNullOrEmpty() })
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
            val pm = c.packageManager
            if (pm.getComponentEnabledSetting(name) != state) {
                pm.setComponentEnabledSetting(name, state, PackageManager.DONT_KILL_APP)
            }
        }

        // null means unrestricted. An ANY with an unrestricted branch is unsafe on its own.
        internal fun apps(condition: Condition): Set<String>? = when (condition) {
            is Condition.FromApp -> setOf(condition.packageName).filterTo(mutableSetOf()) { it.isNotBlank() }
            is Condition.Group -> when (condition.mode) {
                Condition.Mode.NONE -> null
                Condition.Mode.ALL -> condition.items.mapNotNull(::apps).reduceOrNull { a, b -> a intersect b }
                Condition.Mode.ANY -> {
                    val branches = condition.items.map(::apps)
                    if (null in branches) null else branches.filterNotNull().flatten().toSet()
                }
            }
            else -> null
        }
    }
}

/** Called serially, off the main thread. Retain only fingerprints for active notification keys. */
internal class NotificationIntake(private val c: Context, private val store: MessageStore,
                                  private val rules: () -> List<Rule>) {
    private val last = mutableMapOf<String, String>()

    fun removed(key: String) { last.remove(key) }

    fun accept(sbn: StatusBarNotification, received: Long = System.currentTimeMillis()): Boolean {
        val message = toMessage(sbn, received) ?: return false
        val fingerprint = SeenMatcher.key("", message.body)
        if (last[sbn.key] == fingerprint) return false
        store.acceptNotification(message)
        last[sbn.key] = fingerprint
        return true
    }

    fun toMessage(sbn: StatusBarNotification, received: Long = System.currentTimeMillis()): Message? {
        val pkg = sbn.packageName
        val n = sbn.notification
        if (pkg == c.packageName || sbn.isOngoing || n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return null
        if (rules().none { it.enabled && it.source == Source.NOTIFICATION &&
                NotificationCatcher.apps(it.condition)?.contains(pkg) == true }) return null
        val body = n.extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.takeUnless { it.isBlank() }
            ?: n.extras.getCharSequence(Notification.EXTRA_TEXT)?.takeUnless { it.isBlank() } ?: return null
        val label = runCatching {
            val pm = c.packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
        }.getOrDefault(pkg)
        return Message(UUID.randomUUID().toString(), Source.NOTIFICATION, label, null, body.toString(), null,
            sbn.postTime, received, pkg, n.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString())
    }
}
