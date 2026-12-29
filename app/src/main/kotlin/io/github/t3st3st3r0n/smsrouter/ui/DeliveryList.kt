package io.github.t3st3st3r0n.smsrouter.ui

import android.icu.text.RelativeDateTimeFormatter
import android.view.Gravity
import android.widget.ImageView
import io.github.t3st3st3r0n.smsrouter.App
import io.github.t3st3st3r0n.smsrouter.R
import io.github.t3st3st3r0n.smsrouter.data.*
import java.text.SimpleDateFormat
import java.util.Date
import kotlin.math.abs

internal class Event(val at: Long, val kind: String, val sender: String, val detail: String,
                     val target: String?, val next: Long = 0, val failure: MessageStore.Failure? = null,
                     val history: List<Event> = emptyList(), val waitingId: Long? = null)
internal class BranchState(val id: String, val waiting: Int, val sent: Long?, val next: Long)
internal class ActivityLog(val events: List<Event>, val branches: Map<String, BranchState>)

// Read only the metadata needed to paint the list. Sent deliveries can expire before their log lines.
internal fun App.activityLog(home: Boolean): ActivityLog {
    val failed = if (home) emptyList() else messages.failures()
    return db.read { db ->
        val branches = if (!home) emptyList() else db.queryAll(
            """SELECT destination_id, SUM(state = 'WAITING'), MAX(sent_at),
                MIN(CASE WHEN state = 'WAITING' THEN next_at END)
                FROM deliveries GROUP BY destination_id"""
        ) { BranchState(it.getString(0), it.getInt(1), if (it.isNull(2)) null else it.getLong(2), it.getLong(3)) }
        val events = db.queryAll(
            """SELECT l.at, l.kind, l.sender, l.detail, d.destination_id, l.delivery_id
                FROM log l LEFT JOIN deliveries d ON d.id = l.delivery_id ORDER BY l.id DESC LIMIT 100"""
        ) { cursor ->
            val id = if (cursor.isNull(5)) null else cursor.getLong(5)
            id to Event(cursor.getLong(0), cursor.getString(1), cursor.getString(2), cursor.getString(3), cursor.getString(4))
        }
        val attempts = events.groupBy({ it.first }, { it.second })
        val waiting = db.queryAll(
            """SELECT d.id, m.received_at, m.sender, d.last_result, d.destination_id, d.next_at
                FROM deliveries d JOIN messages m ON m.id = d.message_id
                WHERE d.state = 'WAITING' ORDER BY m.received_at DESC LIMIT 100"""
        ) {
            val id = it.getLong(0)
            id to Event(it.getLong(1), LogLine.RETRY, it.getString(2), it.getString(3).orEmpty(),
                it.getString(4), it.getLong(5), history = attempts[id].orEmpty(), waitingId = id)
        }
        // A live delivery owns its attempts. Never infer identity from sender or time.
        val live = waiting.mapTo(hashSetOf()) { it.first }
        val list = waiting.mapTo(mutableListOf()) { it.second }
        // Keep every actionable failure even if its event is outside the rolling history.
        for (f in failed) {
            live.add(f.id)
            list.add(Event(f.receivedAt, LogLine.FAILED, f.sender, f.result, f.destinationId,
                failure = f, history = attempts[f.id].orEmpty()))
        }
        // A finished delivery is one row, its last event. Its earlier attempts would claim that it still waits.
        for ((id, event) in events) {
            if (id == null) list.add(event)
            else if (live.add(id)) list.add(Event(event.at, event.kind, event.sender, event.detail, event.target,
                history = attempts.getValue(id).drop(1)))
        }
        ActivityLog(list.sortedByDescending { it.at }, branches.associateBy { it.id })
    }
}

abstract class DeliveryList : Screen() {
    protected fun relative(at: Long): String {
        val delta = at - System.currentTimeMillis()
        val formatter = RelativeDateTimeFormatter.getInstance(resources.configuration.locales[0])
        if (abs(delta) < 1000) return formatter.format(RelativeDateTimeFormatter.Direction.PLAIN,
            RelativeDateTimeFormatter.AbsoluteUnit.NOW)
        val minutes = abs(delta) / 60000
        val (value, unit) = when {
            minutes >= 1440 -> minutes / 1440 to RelativeDateTimeFormatter.RelativeUnit.DAYS
            minutes >= 60 -> minutes / 60 to RelativeDateTimeFormatter.RelativeUnit.HOURS
            minutes > 0 -> minutes to RelativeDateTimeFormatter.RelativeUnit.MINUTES
            else -> abs(delta) / 1000 to RelativeDateTimeFormatter.RelativeUnit.SECONDS
        }
        return formatter.format(value.toDouble(),
            if (delta > 0) RelativeDateTimeFormatter.Direction.NEXT else RelativeDateTimeFormatter.Direction.LAST, unit)
    }

    private fun result(event: Event, name: String?): String {
        val target = name?.let { isolated(it) }
        val text = when (event.kind) {
            LogLine.ERROR -> return getString(R.string.rule_issue_detail, event.detail.substringBeforeLast(": Regex")
                .substringBeforeLast(": Bad regex"), traceError(event.detail))
            LogLine.SKIPPED_CODE -> return getString(R.string.skipped) + " (" + isolated(event.detail) + ")"
            LogLine.SENT -> if (target == null) getString(R.string.sent) else getString(R.string.delivered, target)
            LogLine.RETRY -> getString(R.string.waiting) + (target?.let { comma + it } ?: "")
            else -> if (target == null) getString(R.string.failed) else getString(R.string.not_delivered, target)
        }
        // The code of a success says nothing new.
        val plain = event.detail.isBlank() || (event.kind == LogLine.SENT && !event.detail.endsWith(" SHORTENED"))
        val reason = if (plain) "" else comma + reason(event.detail)
        val next = if (event.next > System.currentTimeMillis()) comma + getString(R.string.next_try, relative(event.next)) else ""
        return text + reason + next
    }

    internal fun messageRows(events: List<Event>, names: Map<String, String>,
                             retryWaiting: ((Long, Int) -> Unit)? = null,
                             actions: ((MessageStore.Failure, Int) -> Unit)? = null) {
        val locale = resources.configuration.locales[0]
        val clock = SimpleDateFormat("HH:mm", locale)
        val date = SimpleDateFormat("d MMM yyyy", locale)
        val dayOnly = SimpleDateFormat("d MMM", locale)
        val today = date.format(Date())
        var previous = ""
        var index = 0
        var waitingIndex = 0
        var attemptsIndex = 0
        var focused = false
        if (events.isEmpty()) label(getString(R.string.empty_log), 14).pad(20, 12)
        for (event in events) {
            val day = date.format(Date(event.at))
            if (actions != null && previous != day) {
                label(if (day == today) getString(R.string.today) else day, 14).pad(20, 8)
                previous = day
            }
            val (icon, color) = when (event.kind) {
                LogLine.SENT -> R.drawable.ic_ok to R.color.accent
                LogLine.SKIPPED_CODE -> R.drawable.ic_skip to R.color.accent
                LogLine.RETRY -> R.drawable.ic_wait to R.color.wait
                else -> R.drawable.ic_x to R.color.danger
            }
            val entry = row {
                add(ImageView(this).apply { setImageDrawable(graphic(icon, color)) })
                gap(14)
                column {
                    row {
                        label(isolated(event.sender), 16, R.color.ink, true).flex()
                        gap(8)
                        label((if (actions == null && day != today) dayOnly else clock).format(Date(event.at)), 13)
                    }.gravity = Gravity.TOP
                    label(result(event, names[event.target]), 14, if (color == R.color.accent) R.color.muted else color)
                    if (actions != null && event.history.isNotEmpty()) {
                        val key = when {
                            event.failure != null -> "history$index"
                            event.waitingId != null -> "waitingHistory$waitingIndex"
                            else -> "attempts${attemptsIndex++}"
                        }
                        section(R.string.history, key, false) {
                            for (attempt in event.history) {
                                val time = Date(attempt.at)
                                label(isolated(attempt.sender), 15, R.color.ink, true)
                                label(date.format(time) + comma + clock.format(time), 13)
                                label(result(attempt, names[attempt.target]), 14)
                            }
                        }
                    }
                    if (event.waitingId != null) retryWaiting?.invoke(event.waitingId, waitingIndex++)
                    if (event.failure != null && actions != null) actions(event.failure, index++)
                }.flex()
            }.apply {
                gravity = Gravity.TOP
                pad(20, 13)
                if (color == R.color.danger) setBackgroundColor(getColor(R.color.failure))
            }
            if (!focused && event.failure != null && event.target == itemId) {
                focused = true
                entry.addOnLayoutChangeListener { view, _, top, _, _, _, _, _, _ ->
                    if (view.tag == null) {
                        view.tag = "reviewed"
                        (page.parent as android.widget.ScrollView).scrollTo(0, top)
                    }
                }
            }
            divider()
        }
    }
}
