package io.github.t3st3st3r0n.smsrouter.ui

import android.Manifest
import android.content.Intent
import android.provider.Settings as AndroidSettings
import io.github.t3st3st3r0n.smsrouter.R
import io.github.t3st3st3r0n.smsrouter.core.ConfigCheck
import io.github.t3st3st3r0n.smsrouter.core.Presets
import io.github.t3st3st3r0n.smsrouter.data.Settings
import io.github.t3st3st3r0n.smsrouter.health.*
import io.github.t3st3st3r0n.smsrouter.send.*
import java.text.DateFormat
import java.util.Date

class SettingsActivity : Screen() {
    private fun system(intent: Intent) {
        try {
            startActivity(intent)
        } catch (_: RuntimeException) {
            problem(R.string.cannot_complete)
        }
    }

    override fun render() {
        secure()
        startPage(R.string.settings)
        async(work = {
            KeepAlive.channels(this)
            Settings.heartbeatAddress
        }) { previous ->
            val running = check(getString(R.string.running), "running", Settings.keepAlive)
            label(getString(R.string.running_help))
            action(R.string.hide_running, "hideRunning") { system(KeepAlive.hideNotificationIntent(this)) }
            action(R.string.battery, "battery") { system(Intent(AndroidSettings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
            action(R.string.allow_alerts, "alerts") {
                system(Intent(AndroidSettings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(AndroidSettings.EXTRA_APP_PACKAGE, packageName))
            }
            heading(R.string.retention)
            val days = field(R.string.days, "days", Settings.keepSentDays.toString(), numeric = true)
            val silence = field(R.string.silence, "silence", Settings.silenceHours.toString(), numeric = true)
            if (Settings.databaseDamagedAt > 0) card {
                label(getString(R.string.damage, DateFormat.getDateTimeInstance().format(Date(Settings.databaseDamagedAt)),
                    Settings.replacedCopies), color = R.color.danger)
                val damage = Settings.databaseDamagedAt
                if (damage != Settings.acknowledgedDamageAt) action(R.string.acknowledge, "acknowledge") {
                    async(work = {
                        Settings.acknowledgedDamageAt = damage
                        Health.refresh(app)
                    }) { page.findViewWithTag<android.view.View>("acknowledge").visibility = android.view.View.GONE }
                }
                action(R.string.delete_copies, "copies") {
                    confirm(getString(R.string.confirm_copies)) {
                        async(work = { app.db.deleteDamagedCopies() }) { ok ->
                            if (ok) label(getString(R.string.copies_removed)) else problem(R.string.cannot_complete)
                        }
                    }
                }
            }
            lateinit var interval: android.widget.EditText
            lateinit var address: android.widget.EditText
            section(R.string.advanced, "advanced", false) {
                heading(R.string.optional)
                label(getString(R.string.notification_info))
                action(R.string.notification_access, "access") { system(Intent(AndroidSettings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
                action(R.string.contacts, "contacts") { requestPermissions(arrayOf(Manifest.permission.READ_CONTACTS), 3) }
                action(R.string.phone_state, "phone") { requestPermissions(arrayOf(Manifest.permission.READ_PHONE_STATE), 4) }
                heading(R.string.heartbeat)
                label(getString(R.string.heartbeat_help))
                interval = field(R.string.minutes, "minutes", Settings.heartbeatMinutes.toString(), numeric = true)
                address = field(R.string.heartbeat_address, "url", previous.orEmpty(), secret = true)
                disclose(listOf(address))
            }
            fixed {
                action(R.string.save, "save", true) {
                    val keep = days.value().toIntOrNull()
                    val hours = silence.value().toIntOrNull()
                    val minutes = interval.value().toIntOrNull()
                    val active = running.isChecked
                    val url = address.value().trim()
                    if (keep == null || hours == null || minutes == null || keep < 0 || hours < 0 ||
                        (minutes != 0 && minutes < 15)) {
                        problem(R.string.invalid_settings)
                        return@action
                    }
                    val target = Presets.webhook(url).copy(id = "heartbeat")
                    if ((minutes > 0 || url.isNotEmpty()) && ConfigCheck.destination(target).isNotEmpty()) {
                        problem(R.string.bad_address)
                        return@action
                    }
                    val save = {
                        async(work = {
                            if (url != previous.orEmpty()) Settings.heartbeatAddress = url.ifEmpty { null }
                            Settings.heartbeatMinutes = minutes
                            Settings.keepSentDays = keep
                            Settings.silenceHours = hours
                            Settings.keepAlive = active
                            KeepAlive.apply(app)
                            HeartbeatJob.schedule(app)
                            Health.refresh(app)
                        }) { finish() }
                    }
                    val warning = target.transportWarning()
                    if (warning == null) save() else confirm(getString(warning), save)
                }.flex()
            }
            watchEdits()
            ready = true
        }
    }
}
