package io.github.t3st3st3r0n.smsrouter.ui

import android.content.Intent
import android.view.Gravity
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Switch
import io.github.t3st3st3r0n.smsrouter.R
import io.github.t3st3st3r0n.smsrouter.core.*
import java.util.UUID

internal fun Condition.asGroup() = this as? Condition.Group ?: Condition.Group(Condition.Mode.ALL, listOf(this))

class RuleEditActivity : RuleScreen() {
    private companion object {
        const val EDIT_CONDITIONS = 1
        const val ADD_DESTINATION = 2
    }

    private lateinit var condition: Condition
    private lateinit var selectNewDestination: (String, String) -> Unit
    private lateinit var conditions: LinearLayout
    private lateinit var original: Rule

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        if (requestCode == ADD_DESTINATION) {
            val id = data?.getStringExtra("id") ?: return
            val name = data.getStringExtra("name") ?: return
            if (::selectNewDestination.isInitialized) selectNewDestination(id, name)
            return
        }
        if (requestCode != EDIT_CONDITIONS) return
        val draft = data?.getStringExtra("draft") ?: return
        condition = ConfigCodec.ruleFromJson(draft).condition
        showConditions()
    }

    private fun showConditions() {
        val group = condition.asGroup()
        fun edit(index: Int) {
            startActivityForResult(Intent(this, GroupActivity::class.java)
                .putExtra("focus", index)
                .putExtra("draft", ConfigCodec.ruleToJson(original.copy(condition = group))), EDIT_CONDITIONS)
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
            addAction(R.string.add_condition, "addCondition") { edit(group.items.size) }
        }
    }

    private fun addAction(title: Int, key: String, click: () -> Unit) {
        action(title, key, onClick = click).apply {
            setCompoundDrawablesRelativeWithIntrinsicBounds(graphic(R.drawable.ic_plus, R.color.accent), null, null, null)
            compoundDrawablePadding = dp(8)
        }
    }

    override fun render() {
        secure()
        startPage(if (itemId == null) R.string.add_rule else R.string.edit_rule)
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
            val selected = linkedMapOf<String, Switch>()
            val choices = column {}
            fun showSelected() {
                targets.text = getString(R.string.target_count, selected.values.count { it.isChecked })
            }
            fun choice(id: String, title: String, key: String, checked: Boolean) {
                inside(choices) {
                    selected[id] = check(title, key, checked).apply { setOnClickListener { showSelected() } }
                }
            }
            config.destinations.forEachIndexed { i, d ->
                choice(d.id, d.name, "target$i", d.id in r.destinationIds)
            }
            // Keep unreadable destinations selected so their messages can wait for recovery.
            lost.filter { it in r.destinationIds }.forEachIndexed { i, id ->
                choice(id, getString(R.string.locked_destination), "locked$i", true)
            }
            showSelected()
            selectNewDestination = { id, title ->
                if (id !in selected) choice(id, title, "target${selected.size}", true)
                showSelected()
            }
            addAction(R.string.add_destination, "addDestination") {
                startActivityForResult(Intent(this, DestinationEditActivity::class.java), ADD_DESTINATION)
            }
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
                destinationIds = selected.filterValues { it.isChecked }.keys.toList(),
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
