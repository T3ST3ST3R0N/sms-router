package io.github.t3st3st3r0n.smsrouter.ui

import android.content.Intent
import android.widget.EditText
import android.widget.Spinner
import io.github.t3st3st3r0n.smsrouter.R
import io.github.t3st3st3r0n.smsrouter.core.*
import java.time.DayOfWeek
import java.time.format.TextStyle
import java.util.Locale

internal fun Screen.modes() = listOf(R.string.any, R.string.all, R.string.none_match).map { getString(it) }
internal fun Screen.groupTitle(group: Condition.Group) =
    getString(R.string.group_title, modes()[group.mode.ordinal], group.items.size)

internal fun Condition.title() = when (this) {
    is Condition.Body -> R.string.body
    is Condition.Sender -> R.string.sender
    is Condition.SimSlot -> R.string.sim_slot
    is Condition.FromApp -> R.string.source_app
    is Condition.TimeOfDay -> R.string.hours
    is Condition.Weekdays -> R.string.weekdays
    is Condition.Group -> R.string.group
}

class GroupActivity : Screen() {
    private lateinit var rule: Rule
    private lateinit var mode: Spinner
    private val rows = mutableListOf<() -> Condition>()
    private val depth get() = intent.getIntExtra("depth", 1)

    override fun render() {
        secure()
        startPage(R.string.group)
        val draft = intent.getStringExtra("draft")
        async(work = {
            if (draft != null) ConfigCodec.ruleFromJson(draft) else app.config.rules().first { it.id == itemId }
        }) {
            rule = it
            draw(it.condition.asGroup(), intent.getIntExtra("focus", -1))
        }
    }

    private fun current() = Condition.Group(Condition.Mode.entries[mode.selectedItemPosition], rows.map { it() })

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        val draft = data?.getStringExtra("draft") ?: return
        async(work = { ConfigCodec.ruleFromJson(draft).condition }) { changed ->
            val group = current()
            draw(group.copy(items = group.items.toMutableList().apply { set(requestCode, changed) }))
        }
    }

    private fun draw(group: Condition.Group, focus: Int = -1) {
        startPage(R.string.group)
        rows.clear()
        mode = choose(R.string.match, "mode", modes(), group.mode.ordinal)
        group.items.forEachIndexed { i, condition ->
            card {
                heading(condition.title()).tag = "item$i"
                rows.add(editor(condition, i))
                action(R.string.remove, "remove$i") {
                    val now = current()
                    draw(now.copy(items = now.items.filterIndexed { index, _ -> i != index }))
                }
            }
        }
        fun addItem(id: Int, key: String, condition: Condition) {
            action(id, key) {
                val now = current()
                draw(now.copy(items = now.items + condition), now.items.size)
            }
        }
        heading(R.string.add_condition).tag = "item${group.items.size}"
        addItem(R.string.body, "addBody", Condition.Body(TextOp.CONTAINS, ""))
        addItem(R.string.sender, "addSender", Condition.Sender(TextOp.EXACT, ""))
        addItem(R.string.source_app, "addApp", Condition.FromApp(""))
        addItem(R.string.sim_slot, "addSim", Condition.SimSlot(0))
        addItem(R.string.hours, "addHours", Condition.TimeOfDay(0, 0))
        addItem(R.string.weekdays, "addDays", Condition.Weekdays(DayOfWeek.values().toSet()))
        if (depth < 5) addItem(R.string.group, "addGroup", Condition.Group(Condition.Mode.ALL, emptyList()))
        fixed {
            action(R.string.save, "save", true) {
                val group = current()
                // Every text contains a blank one, so such a condition would forward everything.
                if (group.hasBlank()) {
                    problem(R.string.empty_value)
                    return@action
                }
                val result = rule.copy(condition = group)
                async(work = {
                    // App selection is validated at the root on rule save. A subgroup may be source independent.
                    val sample = result.copy(name = "Sample", source = Source.SMS, destinationIds = listOf("sample"))
                    ConfigCheck.rule(sample, setOf("sample")).firstOrNull()
                }) { issue ->
                    if (issue != null) problem(issue.kind.description())
                    else {
                        setResult(RESULT_OK, Intent().putExtra("draft", ConfigCodec.ruleToJson(result)))
                        finish()
                    }
                }
            }.flex()
        }
        if (focus >= 0) page.post {
            val item = page.findViewWithTag<android.view.View>("item$focus") ?: return@post
            val rect = android.graphics.Rect()
            item.getDrawingRect(rect)
            page.offsetDescendantRectToMyCoords(item, rect)
            (page.parent as android.widget.ScrollView).scrollTo(0, rect.top)
        }
        watchEdits { current() != rule.condition.asGroup() }
        ready = true
    }

    private fun editor(c: Condition, i: Int): () -> Condition {
        when (c) {
            is Condition.Group -> {
                button(groupTitle(c), "group$i") {
                    startActivityForResult(Intent(this, GroupActivity::class.java).putExtra("depth", depth + 1)
                        .putExtra("draft", ConfigCodec.ruleToJson(rule.copy(condition = c))), i)
                }
                return { c }
            }
            is Condition.FromApp -> {
                val name = field(R.string.package_name, "value$i", c.packageName)
                return { Condition.FromApp(name.value().trim()) }
            }
            is Condition.SimSlot -> {
                val slot = field(R.string.sim_slot, "slot$i", (c.slot + 1).toString(), numeric = true)
                return { Condition.SimSlot((slot.value().toIntOrNull() ?: 0) - 1) }
            }
            is Condition.TimeOfDay -> {
                fun format(n: Int) = if (n < 0) "" else String.format(Locale.ROOT, "%02d:%02d", n / 60, n % 60)
                fun parse(input: EditText): Int {
                    val parts = input.value().split(':')
                    if (parts.size != 2) return -1
                    val hour = parts[0].toIntOrNull() ?: return -1
                    val minute = parts[1].toIntOrNull() ?: return -1
                    return if (hour in 0..23 && minute in 0..59) hour * 60 + minute else -1
                }
                val from = field(R.string.from, "from$i", format(c.fromMinute))
                val to = field(R.string.to, "to$i", format(c.toMinute))
                return { Condition.TimeOfDay(parse(from), parse(to)) }
            }
            is Condition.Weekdays -> {
                val days = DayOfWeek.values().associateWith {
                    check(it.getDisplayName(TextStyle.FULL, resources.configuration.locales[0]), "day$i-$it", it in c.days)
                }
                return { Condition.Weekdays(days.filterValues { it.isChecked }.keys) }
            }
            is Condition.Body, is Condition.Sender -> {
                val (op, text) = if (c is Condition.Body) c.op to c.value else (c as Condition.Sender).op to c.value
                val choice = choose(R.string.match, "op$i",
                    listOf(R.string.exact, R.string.contains_text, R.string.excludes, R.string.regex).map { getString(it) }, op.ordinal)
                val value = field(R.string.field_value, "value$i", text, multi = true)
                return {
                    val selected = TextOp.entries[choice.selectedItemPosition]
                    if (c is Condition.Body) Condition.Body(selected, value.value()) else Condition.Sender(selected, value.value())
                }
            }
        }
    }
}
