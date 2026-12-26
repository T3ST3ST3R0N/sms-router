package io.github.t3st3st3r0n.smsrouter.ui

import io.github.t3st3st3r0n.smsrouter.R
import io.github.t3st3st3r0n.smsrouter.core.Source

class RulesActivity : Screen() {
    override fun onResume() {
        super.onResume()
        if (ready) render()
    }

    override fun render() {
        startPage(R.string.rules)
        action(R.string.add_rule, "add", true) { go(RuleEditActivity::class.java) }
        async(work = { app.config.load() }) { config ->
            val names = config.destinations.associate { it.id to it.name }
            if (config.rules.isEmpty()) label(getString(R.string.no_rules))
            config.rules.forEachIndexed { index, rule ->
                card {
                    label(getString(R.string.rule_number, index + 1, rule.name), 20, R.color.ink, true)
                    label(getString(if (rule.enabled) R.string.enabled else R.string.disabled) +
                        " · " + getString(if (rule.source == Source.SMS) R.string.sms else R.string.notification))
                    label(rule.destinationIds.mapNotNull { names[it] }.joinToString())
                    action(R.string.edit_rule, "edit$index") { go(RuleEditActivity::class.java, rule.id) }
                    action(R.string.try_rule, "test$index") { go(RuleTestActivity::class.java, rule.id) }
                    if (index > 0) action(R.string.move_up, "up$index") {
                        val ids = config.rules.map { it.id }.toMutableList()
                        ids.add(index - 1, ids.removeAt(index))
                        async(work = { app.config.reorderRules(ids) }) { render() }
                    }
                }
            }
            ready = true
        }
    }
}
