package io.github.t3st3st3r0n.smsrouter.ui

import android.Manifest
import android.content.Intent
import android.widget.Button
import io.github.t3st3st3r0n.smsrouter.R
import io.github.t3st3st3r0n.smsrouter.core.*
import io.github.t3st3st3r0n.smsrouter.health.Health
import io.github.t3st3st3r0n.smsrouter.receive.InboxJobs
import io.github.t3st3st3r0n.smsrouter.send.Pipeline
import java.util.UUID

internal fun Condition.asGroup() = this as? Condition.Group ?: Condition.Group(Condition.Mode.ALL, listOf(this))

class RuleEditActivity : Screen() {
    private lateinit var condition: Condition
    private lateinit var edit: Button

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        val draft = data?.getStringExtra("draft") ?: return
        async(work = { ConfigCodec.ruleFromJson(draft).condition }) {
            condition = it
            edit.text = groupTitle(it.asGroup())
        }
    }

    override fun render() {
        secure()
        startPage(R.string.edit_rule)
        async(work = { app.config.load() to app.config.lostDestinationIds() }) { (config, lost) ->
            val r = config.rules.find { it.id == itemId } ?: Rule(UUID.randomUUID().toString(), "", true,
                Source.SMS, Condition.Group(Condition.Mode.ALL, emptyList()), emptyList())
            condition = r.condition
            val name = field(R.string.name, "name", r.name)
            val enabled = check(getString(R.string.enabled), "enabled", r.enabled)
            val source = choose(R.string.source, "source", listOf(getString(R.string.sms),
                getString(R.string.notification)), r.source.ordinal)
            label(getString(R.string.notification_info))
            edit = button(groupTitle(condition.asGroup()), "conditions") {
                val draft = r.copy(condition = condition)
                startActivityForResult(Intent(this, GroupActivity::class.java)
                    .putExtra("draft", ConfigCodec.ruleToJson(draft)), 1)
            }
            label(getString(R.string.empty_group))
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
            val skip = check(getString(R.string.skip), "skip", r.skipCodes)
            val stop = check(getString(R.string.stop), "stop", r.stopAfterMatch)
            val template = field(R.string.rule_template, "text", r.textTemplate, multi = true)
            label(getString(R.string.variables))
            fun draft() = r.copy(name = name.value().trim(), enabled = enabled.isChecked,
                source = Source.entries[source.selectedItemPosition], condition = condition,
                destinationIds = selected.filter { it.second.isChecked }.map { it.first },
                skipCodes = skip.isChecked, stopAfterMatch = stop.isChecked, textTemplate = template.value())
            action(R.string.try_rule, "test") {
                startActivity(Intent(this, RuleTestActivity::class.java)
                    .putExtra("draft", ConfigCodec.ruleToJson(draft())))
            }
            action(R.string.save, "save", true) {
                val rule = draft()
                if (rule.enabled && !Health.smsAllowed(this)) {
                    requestPermissions(arrayOf(Manifest.permission.READ_SMS, Manifest.permission.RECEIVE_SMS), 2)
                    problem(R.string.sms_permission)
                    return@action
                }
                async(work = {
                    val current = app.config.load()
                    val all = current.copy(rules = current.rules.filterNot { it.id == rule.id } + rule)
                    val known = current.destinations.map { it.id } + app.config.lostDestinationIds()
                    val issue = ConfigCheck.rule(rule, known.toSet()).firstOrNull() ?: ConfigCheck.limits(all).firstOrNull()
                    if (issue == null) {
                        app.config.saveRule(rule)
                        InboxJobs.scheduleAll(app)
                        Pipeline.kick(app)
                    }
                    issue
                }) { issue -> if (issue == null) finish() else problem(issue.kind.description()) }
            }
            if (itemId != null) action(R.string.delete, "delete") {
                confirm(getString(R.string.delete_rule)) {
                    async(work = { app.config.deleteRule(r.id) }) { finish() }
                }
            }
            ready = true
        }
    }
}
