package io.github.t3st3st3r0n.smsrouter.ui

import android.Manifest
import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.view.View
import android.widget.Button
import android.widget.TextView
import android.provider.Settings as AndroidSettings
import io.github.t3st3st3r0n.smsrouter.R
import io.github.t3st3st3r0n.smsrouter.core.ConfigCheck
import io.github.t3st3st3r0n.smsrouter.core.Presets
import io.github.t3st3st3r0n.smsrouter.core.SetupLinkException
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

    // Keep only in memory. A recreated activity cannot write an unreviewed replacement file.
    private var pendingExport: String? = null

    private fun export(includeSecrets: Boolean = false) {
        async(work = { runCatching { SetupFile.export(app.config, includeSecrets) } }) { result ->
            result.fold({ link ->
                pendingExport = link
                try {
                    startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                        .setType("text/plain").putExtra(Intent.EXTRA_TITLE, "sms-router.txt"), 10)
                } catch (_: RuntimeException) {
                    pendingExport = null
                    problem(R.string.cannot_complete)
                }
            }) { error ->
                problem((error as? SetupLinkException)?.reason?.description() ?: R.string.cannot_complete)
            }
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != 10) return
        val link = pendingExport
        pendingExport = null
        if (resultCode != RESULT_OK) return
        val uri = data?.data
        if (link == null || uri == null || uri.scheme != ContentResolver.SCHEME_CONTENT) {
            problem(R.string.cannot_complete)
            return
        }
        async(network = true, work = {
            requireNotNull(contentResolver.openOutputStream(uri, "wt")).use { it.write(link.toByteArray()) }
        }) { android.widget.Toast.makeText(this, R.string.export_done, android.widget.Toast.LENGTH_SHORT).show() }
    }

    private fun updates() {
        lateinit var check: Button
        lateinit var status: TextView
        lateinit var release: Button
        var page: String? = null
        check = action(R.string.check_updates, "updates") {
            if (!check.isEnabled) return@action
            check.isEnabled = false
            release.visibility = View.GONE
            page = null
            status.visibility = View.VISIBLE
            status.setText(R.string.checking_updates)
            async(network = true, work = {
                val installed = packageManager.getPackageInfo(packageName, 0).versionName.orEmpty()
                UpdateCheck.check(installed)
            }) { result ->
                check.isEnabled = true
                status.text = when (result.state) {
                    UpdateState.NEWER -> getString(R.string.update_newer, isolated(requireNotNull(result.version)))
                    UpdateState.CURRENT -> getString(R.string.update_current)
                    UpdateState.EMPTY -> getString(R.string.update_empty)
                    UpdateState.UNAVAILABLE -> getString(R.string.update_unavailable)
                }
                page = result.page
                if (page != null) release.visibility = View.VISIBLE
            }
        }
        status = label("").apply {
            tag = "updateStatus"
            setPadding(0, 0, 0, dp(10))
            visibility = View.GONE
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        release = action(R.string.open_release, "release") {
            page?.let { system(Intent(Intent.ACTION_VIEW, Uri.parse(it)).addCategory(Intent.CATEGORY_BROWSABLE)) }
        }.apply { visibility = View.GONE }
    }

    override fun render() {
        secure()
        startPage(R.string.settings)
        async(work = {
            KeepAlive.channels(this)
            Settings.heartbeatAddress
        }) { previous ->
            action(R.string.guide, "guide") { go(SetupActivity::class.java) }
            action(R.string.import_setup, "importSetup") { go(ImportActivity::class.java) }
            section(R.string.export_setup, "exportOptions", false) {
                label(getString(R.string.export_hint))
                action(R.string.export_safe, "export", true) { export() }
                action(R.string.export_secrets, "exportSecrets") {
                    confirm(getString(R.string.export_warning)) { export(true) }
                }
            }
            updates()
            divider()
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
