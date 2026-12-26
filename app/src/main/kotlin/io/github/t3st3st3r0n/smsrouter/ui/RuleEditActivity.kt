package io.github.t3st3st3r0n.smsrouter.ui

import android.content.Intent
import android.view.Gravity
import android.widget.EditText
import android.widget.LinearLayout
import io.github.t3st3st3r0n.smsrouter.R
import io.github.t3st3st3r0n.smsrouter.core.*
import java.util.UUID

internal fun Condition.asGroup() = this as? Condition.Group ?: Condition.Group(Condition.Mode.ALL, listOf(this))

class RuleEditActivity : RuleScreen() {
    private lateinit var condition: Condition
    private lateinit var conditions: LinearLayout
    private lateinit var original: Rule

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        val draft = data?.getStringExtra("draft") ?: return
        condition = ConfigCodec.ruleFromJson(draft).condition
        showConditions()
    }

    private fun showConditions() {
        val group = condition.asGroup()
        fun edit(index: Int) {
            startActivityForResult(Intent(this, GroupActivity::class.java)
                .putExtra("focus", index)
                .putExtra("draft", ConfigCodec.ruleToJson(original.copy(condition = group))), 1)
        }
        conditions.removeAllViews()
        inside(conditions) {
            val whenText = when (group.mode) {
                Condition.Mode.ANY -> R.string.any_match
                Condition.Mode.ALL -> R.string.all_match
                Condition.Mode.NONE -> R.string.none_true
            }
            action(whenText, "conditions") { edit(-1) }.apply {
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                setTextColor(getColor(R.color.muted))
            }
            if (group.items.isEmpty()) label(getString(if (group.mode == Condition.Mode.ALL)
                R.string.empty_group else if (group.mode == Condition.Mode.ANY) R.string.nothing else R.string.every), 14)
            group.items.forEachIndexed { index, item ->
                row {
                    button(summary(item), "condition$index") { edit(index) }.apply {
                        gravity = Gravity.START or Gravity.CENTER_VERTICAL
                        typeface = android.graphics.Typeface.DEFAULT
                        textSize = 15f
                        setTextColor(getColor(R.color.ink))
                    }.flex()
                    iconButton(R.drawable.ic_x, R.string.remove, "remove$index") {
                        condition = group.copy(items = group.items.filterIndexed { i, _ -> i != index })
                        showConditions()
                    }
                }
            }
            action(R.string.add_condition, "addCondition") { edit(group.items.size) }.apply {
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                setCompoundDrawablesRelativeWithIntrinsicBounds(graphic(R.drawable.ic_plus, R.color.accent), null, null, null)
                compoundDrawablePadding = dp(8)
            }
        }
    }

    override fun render() {
        secure()
        startPage(R.string.edit_rule)
        async(work = { app.config.load() to app.config.lostDestinationIds() }) { (config, lost) ->
            val r = config.rules.find { it.id == itemId } ?: Rule(UUID.randomUUID().toString(), "", true,
                Source.SMS, Condition.Group(Condition.Mode.ALL, emptyList()), emptyList())
            original = r
            condition = r.condition
            val name = field(R.string.name, "name", r.name)
            gap(10)
            conditions = column {}
            showConditions()
            divider()
            val targets = heading(R.string.destinations)
            if (config.destinations.isEmpty()) label(getString(R.string.no_destination))
            // The rule keeps a destination that cannot be read now, because its messages wait for it.
            val selected = config.destinations.mapIndexed { i, d ->
                d.id to check(d.name, "target$i", d.id in r.destinationIds)
            } + lost.filter { it in r.destinationIds }.mapIndexed { i, id ->
                id to check(getString(R.string.locked_destination), "locked$i", true)
            }
            fun showSelected() {
                targets.text = getString(R.string.target_count, selected.count { it.second.isChecked })
            }
            showSelected()
            selected.forEach { (_, box) -> box.setOnClickListener { showSelected() } }
            divider()
            val skip = check(getString(R.string.skip), "skip", r.skipCodes)
            val stop = check(getString(R.string.stop), "stop", r.stopAfterMatch)
            val enabled = check(getString(R.string.enabled), "enabled", r.enabled)
            val source = choose(R.string.source, "source", listOf(getString(R.string.sms),
                getString(R.string.notification)), r.source.ordinal)
            label(getString(R.string.notification_info), 14)
            lateinit var template: EditText
            section(R.string.advanced, "advanced", false) {
                template = field(R.string.rule_template, "text", r.textTemplate, multi = true)
                label(getString(R.string.variables))
            }
            fun draft() = r.copy(name = name.value().trim(), enabled = enabled.isChecked,
                source = Source.entries[source.selectedItemPosition], condition = condition,
                destinationIds = selected.filter { it.second.isChecked }.map { it.first },
                skipCodes = skip.isChecked, stopAfterMatch = stop.isChecked, textTemplate = template.value())
            editorActions(R.string.try_rule, {
                startActivity(Intent(this, RuleTestActivity::class.java)
                    .putExtra("draft", ConfigCodec.ruleToJson(draft())))
            }, { saveChecked(draft()) { finish() } })
            watchEdits { condition.asGroup() != original.condition.asGroup() }
            if (itemId != null) action(R.string.delete, "delete") {
                confirm(getString(R.string.delete_rule)) {
                    async(work = { app.config.deleteRule(r.id) }) { finish() }
                }
            }
            ready = true
        }
    }
}
