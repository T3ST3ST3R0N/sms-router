package io.github.t3st3st3r0n.smsrouter.ui

import android.Manifest
import android.app.NotificationManager
import android.content.Intent
import android.os.Build
import io.github.t3st3st3r0n.smsrouter.R
import io.github.t3st3st3r0n.smsrouter.data.Settings
import io.github.t3st3st3r0n.smsrouter.health.*
import io.github.t3st3st3r0n.smsrouter.receive.InboxJobs
import io.github.t3st3st3r0n.smsrouter.receive.NotificationCatcher
import io.github.t3st3st3r0n.smsrouter.send.KeepAlive
import java.text.DateFormat
import java.util.Date

class HomeActivity : Screen() {
    override fun onResume() {
        super.onResume()
        if (ready) render()
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        render()
    }

    override fun render() {
        startPage(R.string.overview)
        async(work = {
            Settings.lastOpenedAt = System.currentTimeMillis()
            val rules = app.config.rules()
            runCatching { NotificationCatcher.sync(app, rules) }
            KeepAlive.apply(app)
            InboxJobs.scheduleAll(app)
            val state = Health.check(this, System.currentTimeMillis())
            Alerts.update(this, state)
            Triple(state, app.messages.counts(), rules.any { it.enabled })
        }) { (state, counts, enabled) ->
            card(true) {
                val status = when {
                    !enabled -> R.string.no_rules
                    state.troubles.keys.any { it != Trouble.BATTERY_LIMITS } -> R.string.needs_attention
                    else -> R.string.working
                }
                label(getString(status), 25, R.color.accent, true).tag = "status"
                label(getString(R.string.waiting_count, counts.waiting, counts.failed), 17, R.color.ink, true)
                val sent = counts.lastSentAt?.let { DateFormat.getDateTimeInstance().format(Date(it)) }
                label(getString(R.string.last_sent, sent ?: getString(R.string.never)))
            }
            action(R.string.test, "test", true) { go(DestinationsActivity::class.java, "test") }
            action(R.string.rules, "rules") { go(RulesActivity::class.java) }
            action(R.string.destinations, "destinations") { go(DestinationsActivity::class.java) }
            action(R.string.log, "log") { go(LogActivity::class.java) }
            action(R.string.settings, "settings") { go(SettingsActivity::class.java) }
            if (state.troubles.isNotEmpty()) card {
                heading(R.string.problems)
                state.troubles.values.forEach { label(it) }
                if (!Health.smsAllowed(this)) action(R.string.allow_sms, "sms") {
                    requestPermissions(arrayOf(Manifest.permission.READ_SMS, Manifest.permission.RECEIVE_SMS), 1)
                }
            }
            if (!getSystemService(NotificationManager::class.java)!!.areNotificationsEnabled()) {
                action(R.string.allow_alerts, "alerts") {
                    if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2)
                    else startActivity(Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, packageName))
                }
            }
            ready = true
        }
    }
}
