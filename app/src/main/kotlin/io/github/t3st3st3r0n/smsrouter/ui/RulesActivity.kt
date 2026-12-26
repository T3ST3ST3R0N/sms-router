package io.github.t3st3st3r0n.smsrouter.ui

import android.view.Gravity
import io.github.t3st3st3r0n.smsrouter.R
import io.github.t3st3st3r0n.smsrouter.core.Source

class RulesActivity : RuleScreen() {
    override fun onResume() {
        super.onResume()
        if (ready) render()
    }

    override fun render() {
        startPage(R.string.rules)
        addButton(R.string.add_rule) { go(RuleEditActivity::class.java) }
        async(work = { app.config.load() to app.config.lostDestinationIds() }) { (config, lost) ->
            val names = config.destinations.associate { it.id to isolated(it.name) }
            if (config.rules.isEmpty()) label(getString(R.string.no_rules)).pad(20, 12)
            config.rules.forEachIndexed { index, rule ->
                card {
                    row {
                        column {
                            label(getString(R.string.rule_number, index + 1, isolated(rule.name)), 16, R.color.ink, true)
                            val source = getString(if (rule.source == Source.SMS) R.string.sms else R.string.notification)
                            label("$source: " + summary(rule.condition), 14)
                            val targets = rule.destinationIds.joinToString(comma) { id ->
                                names[id] ?: getString(if (id in lost) R.string.locked_destination else R.string.missing_destination)
                            }
                            label(getString(R.string.to_name, targets), 14, if (rule.enabled) R.color.accent else R.color.muted)
                        }.flex().apply {
                            tag = "edit$index"
                            minimumHeight = dp(48)
                            setOnClickListener { go(RuleEditActivity::class.java, rule.id) }
                        }
                        gap(8)
                        check("", "switch$index", rule.enabled).apply {
                            contentDescription = rule.name
                            setOnClickListener {
                                val change = rule.copy(enabled = isChecked)
                                isChecked = rule.enabled
                                saveChecked(change) { render() }
                            }
                        }
                    }.gravity = Gravity.TOP
                    row {
                        action(R.string.try_rule, "test$index") { go(RuleTestActivity::class.java, rule.id) }.flex()
                        if (index > 0) action(R.string.move_up, "up$index") {
                            val ids = config.rules.map { it.id }.toMutableList()
                            ids.add(index - 1, ids.removeAt(index))
                            async(work = { app.config.reorderRules(ids) }) { render() }
                        }.flex()
                    }
                }
            }
            ready = true
        }
    }
}
