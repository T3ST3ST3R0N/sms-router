package io.github.t3st3st3r0n.smsrouter.ui

import android.Manifest
import android.app.NotificationManager
import android.content.Intent
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.net.Uri
import android.os.Build
import android.provider.Settings as SystemSettings
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import io.github.t3st3st3r0n.smsrouter.R
import io.github.t3st3st3r0n.smsrouter.core.Config
import io.github.t3st3st3r0n.smsrouter.data.*
import io.github.t3st3st3r0n.smsrouter.health.*
import io.github.t3st3st3r0n.smsrouter.receive.InboxJobs
import io.github.t3st3st3r0n.smsrouter.receive.NotificationCatcher
import io.github.t3st3st3r0n.smsrouter.send.KeepAlive

class HomeActivity : DeliveryList() {
    private class Overview(val config: Config, val locked: List<String>, val health: HealthState,
                           val counts: Counts, val log: ActivityLog, val failures: Map<String, List<MessageStore.Failure>>)

    override fun onResume() {
        super.onResume()
        if (ready) render()
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        render()
        if (code == 1 && !Health.smsAllowed(this) && permissions.any { !shouldShowRequestPermissionRationale(it) &&
                checkSelfPermission(it) != android.content.pm.PackageManager.PERMISSION_GRANTED }) {
            confirm(getString(R.string.restricted)) {
                system(Intent(SystemSettings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            }
        }
        if (code == 2 && !notificationsEnabled()) notificationSettings()
    }

    private fun notificationsEnabled() = getSystemService(NotificationManager::class.java)!!.areNotificationsEnabled()

    override fun render() {
        startPage(R.string.home)
        async(work = {
            Settings.lastOpenedAt = System.currentTimeMillis()
            val config = app.config.load()
            runCatching { NotificationCatcher.sync(app, config.rules) }
            KeepAlive.apply(app)
            InboxJobs.scheduleAll(app)
            val state = Health.check(this, System.currentTimeMillis())
            Alerts.update(this, state)
            Overview(config, app.config.lostDestinationIds(), state, app.messages.counts(), app.activityLog(true),
                app.messages.failures().groupBy { it.destinationId })
        }) { model ->
            val names = model.config.destinations.associate { it.id to it.name }
            val ids = (names.keys + model.locked + model.config.rules.flatMap { it.destinationIds } + model.failures.keys)
            val active = model.config.rules.count { it.enabled }
            val counts = model.counts
            val status = when {
                counts.failed == 1 -> getString(R.string.one_failure)
                counts.failed > 1 -> getString(R.string.fail_count, counts.failed)
                ids.isEmpty() -> getString(R.string.start_here)
                ids.any { it !in names } -> getString(R.string.needs_attention)
                model.config.rules.isEmpty() -> getString(R.string.start_rule)
                active == 0 -> getString(R.string.no_rules)
                model.health.troubles.keys.any { it != Trouble.BATTERY_LIMITS } -> getString(R.string.needs_attention)
                counts.waiting > 0 -> getString(R.string.waiting_total, counts.waiting)
                else -> getString(R.string.working)
            }
            column {
                row {
                    label(getString(R.string.app_name), 19, R.color.white, true).flex()
                    iconButton(R.drawable.ic_set, R.string.settings, "settings", R.color.white) {
                        go(SettingsActivity::class.java)
                    }.setPaddingRelative(dp(24), dp(12), 0, dp(12))
                }.minimumHeight = dp(52)
                gap(8)
                label(status, 25, R.color.white, true).tag = "status"
                gap(18)
                node("sms", R.drawable.ic_sms, getString(R.string.sms),
                    counts.lastReceivedAt?.let { getString(R.string.last_sms, relative(it)) }
                        ?: getString(R.string.no_received), last = false)
                node("rules", R.drawable.ic_rule, getString(R.string.rules), when (active) {
                    0 -> getString(R.string.no_rules)
                    1 -> getString(R.string.one_rule)
                    else -> getString(R.string.rules_count, active)
                }, last = ids.isEmpty())
                fun rank(id: String) = when {
                    id in model.failures || id !in names || id in model.config.incompleteIds -> 0
                    (model.log.branches[id]?.waiting ?: 0) > 0 -> 1
                    else -> 2
                }
                val branches = ids.sortedBy(::rank).take(3)
                val missing = ids.filter { it !in names }
                branches.forEachIndexed { index, id ->
                    val failures = model.failures[id].orEmpty()
                    val state = model.log.branches[id]
                    // No rule needs it any more, but its failed messages stay until the user decides.
                    val deleted = id !in names && id !in model.locked &&
                        model.config.rules.none { id in it.destinationIds }
                    val locked = !deleted && (id !in names || id in model.config.incompleteIds)
                    val waiting = state?.waiting ?: 0
                    val sent = state?.sent
                    val icon = when {
                        locked -> R.drawable.ic_lock
                        failures.isNotEmpty() -> R.drawable.ic_x
                        waiting > 0 -> R.drawable.ic_wait
                        else -> R.drawable.ic_ok
                    }
                    val details = mutableListOf<String>()
                    if (locked) details += getString(if (id in model.locked || id in model.config.incompleteIds)
                        R.string.locked_destination else R.string.missing_destination)
                    if (failures.isNotEmpty()) details += getString(R.string.fail_count, failures.size) +
                        comma + reason(failures.first().result)
                    if (waiting > 0) {
                        details += getString(R.string.waiting_total, waiting)
                        if (state != null && state.next > System.currentTimeMillis()) details += getString(R.string.next_try, relative(state.next))
                    }
                    if (details.isEmpty()) details += if (sent == null) getString(R.string.no_delivery)
                        else getString(R.string.last_delivery, relative(sent))
                    node(id, icon, names[id] ?: if (deleted) getString(R.string.deleted_destination)
                        else getString(R.string.restore, missing.indexOf(id) + 1), details.joinToString(comma),
                        last = index == branches.lastIndex, branch = true, failed = rank(id) == 0) {
                        if (!locked && failures.isNotEmpty()) go(LogActivity::class.java, id)
                        else go(DestinationEditActivity::class.java, id)
                    }
                }
                if (branches.size < ids.size) {
                    action(R.string.all_destinations, "allDestinations") {
                        go(DestinationsActivity::class.java)
                    }.setTextColor(getColor(R.color.white))
                }
            }.apply {
                setBackgroundColor(getColor(R.color.head))
                setPadding(dp(20), 0, dp(20), dp(20))
            }
            if (ids.isEmpty() || (names.isNotEmpty() && model.config.rules.isEmpty())) {
                column {
                    if (ids.isEmpty()) action(R.string.add_destination, "setup", true) { go(DestinationEditActivity::class.java) }
                    else action(R.string.add_rule, "setup", true) { go(RuleEditActivity::class.java) }
                }.pad(20, 12)
            }
            problems(model.health)
            row {
                label(getString(R.string.recent), 14).flex()
                action(R.string.see_all, "recent") { go(LogActivity::class.java) }.apply {
                    gravity = Gravity.END or Gravity.CENTER_VERTICAL
                    pad(0, 6)
                }
            }.pad(20, 2)
            messageRows(model.log.events.take(3), names)
            ready = true
        }
    }

    private fun node(id: String, icon: Int, title: String, detail: String, last: Boolean,
                     branch: Boolean = false, failed: Boolean = false, click: (() -> Unit)? = null) {
        val compact = resources.configuration.let { it.screenWidthDp < 360 && it.fontScale > 1.1f }
        fun chip(click: () -> Unit) {
            action(if (failed) R.string.review else R.string.test_short,
                if (failed) "review-$id" else "test-$id", onClick = click).apply {
                val outline = shape(R.color.head, 24).apply {
                    setStroke((1.5f * resources.displayMetrics.density).toInt(), getColor(R.color.route))
                }
                background = android.graphics.drawable.InsetDrawable(outline, 0, dp(7), 0, dp(7))
                pad(15, 6)
                gravity = Gravity.CENTER
                typeface = android.graphics.Typeface.DEFAULT
                setTextColor(getColor(R.color.white))
            }
        }
        row {
            add(Connector(icon, branch, failed, last)).layoutParams =
                LinearLayout.LayoutParams(dp(if (branch) 62 else 28), -1)
            gap(14)
            column {
                label(title, 16, R.color.white, true)
                label(detail, 14, if (failed) R.color.route_bad else R.color.route_detail).tag = "detail-$id"
                if (compact && click != null) row { chip(click) }
            }.flex().apply { setPadding(0, 0, 0, if (last) 0 else dp(20)) }
            if (!compact && click != null) {
                gap(8)
                chip(click)
            }
        }.apply {
            gravity = Gravity.TOP
        }.tag = if (branch) "branch-$id" else "route-$id"
    }

    // The trunk ends at the last fork. Only a leaf's own connector can turn red.
    private inner class Connector(icon: Int, val branch: Boolean, val failed: Boolean, val last: Boolean) :
        View(this@HomeActivity) {
        val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dp(2).toFloat()
        }
        val dash = DashPathEffect(floatArrayOf(dp(4).toFloat(), dp(3).toFloat()), 0f)
        val symbol = graphic(icon, if (failed) R.color.route_bad else R.color.white)

        override fun onDraw(canvas: Canvas) {
            val r = dp(14).toFloat()
            val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
            val trunk = if (rtl) width - r else r
            val x = if (branch) width - trunk else trunk
            pen.color = getColor(R.color.route)
            pen.pathEffect = null
            if (branch) canvas.drawLine(trunk, 0f, trunk, if (last) r else height.toFloat(), pen)
            else if (!last) canvas.drawLine(x, r * 2, x, height.toFloat(), pen)
            if (failed) {
                pen.color = getColor(R.color.route_bad)
                pen.pathEffect = dash
            }
            if (branch) canvas.drawLine(trunk, r, x + if (rtl) r else -r, r, pen)
            pen.pathEffect = null
            canvas.drawCircle(x, r, r - pen.strokeWidth / 2, pen)
            symbol.setBounds(x.toInt() - dp(8), dp(6), x.toInt() + dp(8), dp(22))
            symbol.draw(canvas)
        }
    }

    private fun system(intent: Intent) {
        try {
            startActivity(intent)
        } catch (_: RuntimeException) {
            problem(R.string.cannot_complete)
        }
    }

    private fun notificationSettings() = system(Intent(SystemSettings.ACTION_APP_NOTIFICATION_SETTINGS)
        .putExtra(SystemSettings.EXTRA_APP_PACKAGE, packageName))

    private fun problems(state: HealthState) {
        val issues = state.troubles.filterKeys { it != Trouble.FINAL_FAILURE }
        if (issues.isNotEmpty() || !notificationsEnabled()) {
            // Forwarding works with battery limits, so this is advice below "Everything works".
            val advice = issues.keys.all { it == Trouble.BATTERY_LIMITS } && notificationsEnabled()
            heading(if (advice) R.string.advice else R.string.problems).pad(20, 10)
        }
        issues.forEach { (kind, message) ->
            card {
                label(message, 14, R.color.ink)
                when (kind) {
                    Trouble.SMS_PERMISSION -> action(R.string.allow_sms, "sms") {
                        requestPermissions(arrayOf(Manifest.permission.READ_SMS, Manifest.permission.RECEIVE_SMS), 1)
                    }
                    Trouble.BATTERY_LIMITS -> action(R.string.battery, "battery") {
                        system(Intent(SystemSettings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                    }
                    Trouble.NOTIFICATION_ACCESS -> action(R.string.notification_access, "access") {
                        system(Intent(SystemSettings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                    }
                    Trouble.DESTINATION_LOST -> action(R.string.destinations, "restore") { go(DestinationsActivity::class.java) }
                    Trouble.STUCK, Trouble.RULE_ERROR -> action(R.string.log, "inspect") { go(LogActivity::class.java) }
                    Trouble.CLEANUP -> action(R.string.app_info, "storage") {
                        system(Intent(SystemSettings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
                    }
                    else -> action(R.string.settings, kind.name) { go(SettingsActivity::class.java) }
                }
            }
        }
        if (!notificationsEnabled()) action(R.string.allow_alerts, "alerts") {
            if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2)
            else notificationSettings()
        }
    }
}
