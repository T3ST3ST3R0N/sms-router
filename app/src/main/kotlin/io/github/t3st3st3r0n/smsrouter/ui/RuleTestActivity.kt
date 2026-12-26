package io.github.t3st3st3r0n.smsrouter.ui

import android.os.SystemClock
import io.github.t3st3st3r0n.smsrouter.R
import io.github.t3st3st3r0n.smsrouter.core.*
import java.text.DateFormat
import java.time.ZoneId
import java.util.Date

class RuleTestActivity : Screen() {
    private val regex = SafeRegex(nanoTime = SystemClock::elapsedRealtimeNanos)

    override fun render() {
        secure()
        startPage(R.string.try_rule)
        val draft = intent.getStringExtra("draft")
        async(work = {
            val rule = if (draft != null) ConfigCodec.ruleFromJson(draft) else app.config.rules().first { it.id == itemId }
            rule to app.messages.recentSms()
        }) { (rule, past) ->
            label(rule.name, 19, R.color.ink, true)
            label(getString(R.string.local_test))
            val sender = field(R.string.sender, "sender")
            val body = field(R.string.body, "body", multi = true)
            val packageName = if (rule.source == Source.NOTIFICATION) field(R.string.package_name, "package") else null
            val slot = if (rule.source == Source.SMS) field(R.string.sim_slot, "sim", numeric = true) else null
            var selected: Message? = null
            val trace = label("", 16, R.color.ink).apply { tag = "trace" }
            action(R.string.evaluate, "evaluate", true) {
                val now = System.currentTimeMillis()
                val original = selected
                val sim = slot?.value()?.toIntOrNull()?.let { Sim(it - 1, null) }
                val sample = Message("sample", rule.source, sender.value(), original?.contact, body.value(), sim,
                    original?.sentAt ?: now, original?.receivedAt ?: now, packageName?.value())
                async(work = {
                    RuleEngine(ZoneId.systemDefault(), regex).evaluate(listOf(rule.copy(enabled = true)), sample).single()
                }) { result -> trace.text = explain(result) }
            }
            if (rule.source == Source.SMS) {
                heading(R.string.retained)
                if (past.isEmpty()) label(getString(R.string.no_retained))
                past.forEachIndexed { index, message ->
                    button(DateFormat.getDateTimeInstance().format(Date(message.receivedAt)), "past$index") {
                        selected = message
                        sender.setText(message.sender)
                        body.setText(message.body)
                        slot?.setText(message.sim?.let { (it.slot + 1).toString() }.orEmpty())
                        trace.text = ""
                        (page.parent as android.widget.ScrollView).smoothScrollTo(0, 0)
                    }
                }
            }
            ready = true
        }
    }

    private fun explain(result: RuleResult): String = buildString {
        appendLine(getString(when (result.outcome) {
            Outcome.MATCHED -> R.string.matched
            Outcome.SKIPPED_CODE -> R.string.skipped
            Outcome.ERROR -> R.string.rule_error
            else -> R.string.no_match
        }))
        fun visit(c: Condition, depth: Int) {
            val checked = result.trace.firstOrNull { it.condition === c }
            val description = when {
                checked == null -> getString(R.string.not_checked)
                checked.error != null -> traceError(requireNotNull(checked.error))
                checked.matched -> getString(R.string.matched)
                else -> getString(R.string.no_match)
            }
            val title = if (c is Condition.Group) modes()[c.mode.ordinal] else getString(c.title())
            appendLine("  ".repeat(depth) + title + " · " + description)
            if (c is Condition.Group) c.items.forEach { visit(it, depth + 1) }
        }
        visit(result.rule.condition, 0)
    }
}
