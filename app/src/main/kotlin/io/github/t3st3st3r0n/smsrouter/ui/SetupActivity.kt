package io.github.t3st3st3r0n.smsrouter.ui

import android.Manifest
import android.app.NotificationManager
import android.content.Intent
import android.os.Build
import android.provider.Settings as SystemSettings
import android.view.View
import android.widget.ScrollView
import io.github.t3st3st3r0n.smsrouter.R
import io.github.t3st3st3r0n.smsrouter.data.Settings
import io.github.t3st3st3r0n.smsrouter.health.Health
import io.github.t3st3st3r0n.smsrouter.health.Trouble

class SetupActivity : Screen() {
    private var place = 0

    override fun onResume() {
        super.onResume()
        if (ready) render()
    }

    private fun alertsAllowed() = getSystemService(NotificationManager::class.java)!!.areNotificationsEnabled()

    private fun alertSettings() = openSettings(Intent(SystemSettings.ACTION_APP_NOTIFICATION_SETTINGS)
        .putExtra(SystemSettings.EXTRA_APP_PACKAGE, packageName))

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        if (code == 2 && !alertsAllowed()) alertSettings()
        render()
    }

    private fun step(key: String, title: Int, done: Boolean, draw: () -> Unit) = card {
        label(getString(title), 17, R.color.ink, true)
        label(getString(if (done) R.string.step_done else R.string.step_pending), 14,
            if (done) R.color.accent else R.color.wait, true).tag = "step-$key"
        draw()
    }

    override fun render() {
        val scroll = page.parent as ScrollView
        if (ready) place = scroll.scrollY
        startPage(R.string.guide)
        async(work = { app.config.load() to Health.check(app, System.currentTimeMillis()) }) { (config, state) ->
            val sms = Trouble.SMS_PERMISSION !in state.troubles
            val alerts = alertsAllowed()
            val battery = Trouble.BATTERY_LIMITS !in state.troubles
            val complete = config.destinations.filterNot { it.id in config.incompleteIds }
            val ids = complete.map { it.id }.toSet()
            val active = config.rules.any { it.enabled && it.destinationIds.all(ids::contains) }
            val checked = Settings.vendorChecked
            val help = VendorHelp.steps(Build.MANUFACTURER)
            label(getString(R.string.guide_hint))
            step("sms", R.string.allow_sms, sms) {
                if (!sms) {
                    label(getString(R.string.sms_permission))
                    action(R.string.allow_sms, "sms") { requestSms() }
                }
            }
            step("alerts", R.string.allow_alerts, alerts) {
                if (!alerts) action(R.string.allow_alerts, "alerts") {
                    if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2)
                    else alertSettings()
                }
            }
            step("battery", R.string.battery, battery) {
                if (!battery) {
                    label(getString(R.string.battery_limits))
                    action(R.string.battery, "battery") {
                        openSettings(Intent(SystemSettings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                    }
                }
            }
            step("vendor", R.string.phone_settings, checked) {
                label(getString(help.textRes))
                action(R.string.phone_settings, "vendor") { openSettings(*help.intents.toTypedArray()) }
                check(getString(R.string.checked_phone), "confirmVendor", checked).setOnClickListener {
                    async(work = { Settings.vendorChecked = !checked }) { render() }
                }
            }
            step("destination", R.string.start_here, complete.isNotEmpty()) {
                if (complete.isEmpty()) {
                    if (Trouble.DESTINATION_LOST in state.troubles) action(R.string.destinations, "restore") {
                        go(DestinationsActivity::class.java)
                    }
                    action(R.string.add_destination, "destination") { go(DestinationEditActivity::class.java) }
                } else action(R.string.edit_test, "testDestination") {
                    go(DestinationEditActivity::class.java, complete.first().id)
                }
                action(R.string.import_setup, "importSetup") { go(ImportActivity::class.java) }
            }
            step("rule", R.string.start_rule, active) {
                if (config.rules.isNotEmpty()) action(R.string.rules, "rules") { go(RulesActivity::class.java) }
                if (!active && complete.isNotEmpty()) action(R.string.add_rule, "rule") {
                    if (Health.smsAllowed(this)) go(RuleEditActivity::class.java) else requestSms()
                }
            }
            // The user comes back from phone settings to the same step.
            page.addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
                override fun onLayoutChange(v: View, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, or: Int, ob: Int) {
                    page.removeOnLayoutChangeListener(this)
                    scroll.scrollTo(0, place)
                }
            })
            ready = true
        }
    }
}
