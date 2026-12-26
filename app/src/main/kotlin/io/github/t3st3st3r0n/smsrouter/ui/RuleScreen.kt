package io.github.t3st3st3r0n.smsrouter.ui

import android.Manifest
import io.github.t3st3st3r0n.smsrouter.R
import io.github.t3st3st3r0n.smsrouter.core.*
import io.github.t3st3st3r0n.smsrouter.health.Health
import io.github.t3st3st3r0n.smsrouter.receive.InboxJobs
import io.github.t3st3st3r0n.smsrouter.send.Pipeline
import java.time.format.TextStyle
import java.util.Locale

abstract class RuleScreen : Screen() {
    protected fun saveChecked(rule: Rule, done: () -> Unit) {
        // Starting forwarding reads the inbox even for notification rules.
        if (rule.enabled && !Health.smsAllowed(this)) {
            requestPermissions(arrayOf(Manifest.permission.READ_SMS, Manifest.permission.RECEIVE_SMS), 2)
            problem(R.string.sms_permission)
            return
        }
        if (rule.condition.hasBlank()) {
            problem(R.string.empty_value)
            return
        }
        async(work = {
            val current = app.config.load()
            val updated = current.copy(rules = current.rules.filterNot { it.id == rule.id } + rule)
            val known = current.destinations.map { it.id } + app.config.lostDestinationIds()
            val issue = ConfigCheck.rule(rule, known.toSet()).firstOrNull() ?: ConfigCheck.limits(updated).firstOrNull()
            if (issue == null) {
                app.config.saveRule(rule)
                InboxJobs.scheduleAll(app)
                Pipeline.kick(app)
            }
            issue
        }) { issue -> if (issue == null) done() else problem(issue.kind.description()) }
    }

    protected fun summary(c: Condition): String {
        fun text(op: TextOp, title: Int, value: String) = getString(when (op) {
            TextOp.EXACT -> R.string.equal_line
            TextOp.CONTAINS -> R.string.contains_line
            TextOp.NOT_CONTAINS -> R.string.excludes_line
            TextOp.REGEX -> R.string.regex_line
        }, getString(title), isolated(value))
        fun time(n: Int) = String.format(Locale.ROOT, "%02d:%02d", n / 60, n % 60)
        return when (c) {
            is Condition.Sender -> text(c.op, R.string.sender, c.value)
            is Condition.Body -> text(c.op, R.string.body, "«${c.value}»")
            is Condition.SimSlot -> getString(R.string.sim_line, c.slot + 1)
            is Condition.FromApp -> text(TextOp.EXACT, R.string.source_app, c.packageName)
            is Condition.TimeOfDay -> isolated(time(c.fromMinute) + " - " + time(c.toMinute))
            is Condition.Weekdays -> c.days.joinToString(comma) { it.getDisplayName(TextStyle.SHORT, resources.configuration.locales[0]) }
                .ifEmpty { getString(R.string.nothing) }
            is Condition.Group -> {
                if (c.items.isEmpty()) return getString(if (c.mode == Condition.Mode.ANY) R.string.nothing else R.string.every)
                val join = if (c.mode == Condition.Mode.ALL) R.string.join_and else R.string.join_or
                val sentence = c.items.map { if (it is Condition.Group) "(${summary(it)})" else summary(it) }
                    .reduce { left, right -> getString(join, left, right) }
                if (c.mode == Condition.Mode.NONE) getString(R.string.negate, sentence) else sentence
            }
        }
    }
}

internal fun Condition.hasBlank(): Boolean = when (this) {
    is Condition.Body -> value.isBlank()
    is Condition.Sender -> value.isBlank()
    is Condition.Group -> items.any { it.hasBlank() }
    else -> false
}
