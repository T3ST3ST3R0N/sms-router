package io.github.t3st3st3r0n.smsrouter.data

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import io.github.t3st3st3r0n.smsrouter.core.InboxRow
import io.github.t3st3st3r0n.smsrouter.core.Message
import io.github.t3st3st3r0n.smsrouter.core.Outcome
import io.github.t3st3st3r0n.smsrouter.core.RetryPolicy
import io.github.t3st3st3r0n.smsrouter.core.Rule
import io.github.t3st3st3r0n.smsrouter.core.RuleResult
import io.github.t3st3st3r0n.smsrouter.core.Seen
import io.github.t3st3st3r0n.smsrouter.core.SeenMatcher
import io.github.t3st3st3r0n.smsrouter.core.Sim
import io.github.t3st3st3r0n.smsrouter.core.Source
import java.nio.ByteBuffer
import java.time.ZoneId
import java.util.concurrent.TimeUnit

enum class State { WAITING, SENT, FAILED }

/**
 * One message on its way to one destination. [zone] is the phone's time zone when the rules were evaluated, so that
 * every attempt sends the same bytes. [attempts] counts the failed ones.
 */
data class Delivery(
    val id: Long,
    val message: Message,
    val ruleId: String,
    val textTemplate: String,
    val destinationId: String,
    val zone: String,
    val state: State,
    val attempts: Int,
    val nextAt: Long,
    val createdAt: Long,
    val lastResult: String?,
) {
    // Log and exception text can include this. The template can hold private text.
    override fun toString() = "Delivery(id=$id, destinationId=$destinationId, state=$state)"
}

/** [oldestWaitingAt] is when it started to wait. [lastReceivedAt] is only about SMS, not notifications. */
data class Counts(
    val waiting: Int,
    val failed: Int,
    val oldestWaitingAt: Long?,
    val lastSentAt: Long?,
    val lastReceivedAt: Long?,
)

/** [detail] never holds message text. For the first two kinds it starts with the name of the rule. */
data class LogLine(val at: Long, val kind: String, val sender: String, val detail: String, val deliveryId: Long?) {
    companion object {
        /** A rule matched, but the message looks like a one-time code. */
        const val SKIPPED_CODE = "SKIPPED_CODE"

        /** A rule could not be checked. */
        const val ERROR = "ERROR"
        const val SENT = "SENT"
        const val FAILED = "FAILED"

        /** An attempt failed for another reason than the one before. */
        const val RETRY = "RETRY"
    }
}

/**
 * Received messages, their deliveries and the log.
 *
 * Every function is one transaction. If it throws, nothing was stored: see [Db] for the exceptions. The caller must
 * not treat the message as handled then.
 */
class MessageStore(private val db: Db) {
    /** A row of the table `seen`. The inbox times are null until an inbox row claims it. */
    private class SeenRow(val id: Long, val seen: Seen, val inboxTimes: InboxRow?)

    /** Notification updates use the system key, never SMS sender and timestamp matching. */
    internal fun acceptNotification(m: Message) {
        require(m.source == Source.NOTIFICATION)
        db.transaction { insert(it, m, m.id, byInbox = false) }
    }

    /** Stores [m], or returns false if it was seen before. */
    fun acceptBroadcast(m: Message): Boolean = db.transaction { t ->
        val key = SeenMatcher.key(m.sender, m.body)
        val known = seenRows(t, key, m.source)
        val match = SeenMatcher.matchBroadcast(known.map { it.seen }, m.sentAt, m.receivedAt)
        if (match == null) {
            insert(t, m, key, byInbox = false)
        } else {
            t.change("UPDATE seen SET by_broadcast = 1 WHERE id = ?", known.first { it.seen === match }.id)
        }
        match == null
    }

    /**
     * Stores the new ones of the SMS in [rows], and returns how many there were. [rows] must be the whole scan, because equal
     * messages can only be told apart together. Scanning the same rows again finds nothing new.
     *
     * Every message needs a new random id. An id made from the inbox row could repeat, and then the whole scan fails.
     */
    fun acceptInbox(rows: List<Message>): Int = db.transaction { t ->
        rows.groupBy { SeenMatcher.key(it.sender, it.body) }.entries.sumOf { (key, equal) -> acceptEqual(t, key, equal) }
    }

    /** All of [rows] have the same [key]. */
    private fun acceptEqual(t: SQLiteDatabase, key: String, rows: List<Message>): Int {
        val known = seenRows(t, key, Source.SMS)
        // SeenMatcher never gives a row an entry that the inbox has claimed, so rows of an earlier scan must go first.
        val scanned = known.mapNotNullTo(ArrayList()) { it.inboxTimes }
        val unscanned = rows.filterNot { scanned.remove(times(it)) }
        val matches = SeenMatcher.matchInbox(known.map { it.seen }, unscanned.map(::times))
        unscanned.zip(matches).forEach { (m, match) ->
            if (match == null) {
                insert(t, m, key, byInbox = true)
            } else {
                t.change(
                    "UPDATE seen SET inbox_sent_at = ?, inbox_received_at = ? WHERE id = ?",
                    m.sentAt, m.receivedAt, known.first { it.seen === match }.id,
                )
            }
        }
        return matches.count { it == null }
    }

    private fun times(m: Message) = InboxRow(m.sentAt, m.receivedAt)

    /** Only of one [source]: an app can show the same text that arrives by SMS, and both are messages. */
    private fun seenRows(t: SQLiteDatabase, key: String, source: Source): List<SeenRow> = t.queryAll(
        """SELECT id, sent_at, received_at, by_broadcast, inbox_sent_at, inbox_received_at FROM seen
            WHERE message_key = ? AND source = ?""",
        key, source.name,
    ) {
        val inbox = if (it.isNull(5)) null else InboxRow(it.getLong(4), it.getLong(5))
        SeenRow(it.getLong(0), Seen(key, it.getLong(1), it.getLong(2), it.getInt(3) != 0, byInbox = inbox != null), inbox)
    }

    private fun insert(t: SQLiteDatabase, m: Message, key: String, byInbox: Boolean) {
        t.change(
            """INSERT INTO messages (id, source, sender, contact, body, sim_slot, sim_label, sent_at, received_at, app, title)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
            m.id, m.source.name, m.sender, m.contact, pack(m.body), m.sim?.slot, m.sim?.label, m.sentAt, m.receivedAt, m.app,
            m.title?.let(::pack),
        )
        t.change(
            """INSERT INTO seen (message_key, source, sent_at, received_at, by_broadcast, inbox_sent_at, inbox_received_at)
                VALUES (?, ?, ?, ?, ?, ?, ?)""",
            key, m.source.name, m.sentAt, m.receivedAt, if (byInbox) 0 else 1, m.sentAt.takeIf { byInbox }, m.receivedAt.takeIf { byInbox },
        )
        if (m.source == Source.SMS) setLatest(t, RECEIVED, m.receivedAt)
    }

    /**
     * Call this before each inbox check, or a check would find nothing if the clock was ahead when the first rule was
     * turned on. See [Settings.correctTimes].
     */
    fun correctTimes(now: Long, inboxTime: Long? = null) =
        Settings.correctTimes(now, listOfNotNull(inboxTime, db.read { newestSms(it) }).maxOrNull())

    /** New messages and messages with unresolved rules, oldest first. */
    fun unevaluated(): List<Message> = db.read { d ->
        d.queryAll("SELECT $MESSAGE FROM messages m WHERE evaluated = 0 ORDER BY received_at, rowid") { message(it, 0) }
    }

    /**
     * How long to wait before checking the rules of [unevaluated] again, or null if there are none. Messages that only
     * wait for failed rules wait for the 10 minutes in which SafeRegex refuses a slow pattern: sooner is useless.
     */
    internal fun evaluationDelay(): Long? = db.read { d ->
        d.queryAll(
            """SELECT COUNT(*), COALESCE(SUM(id NOT IN (SELECT message_id FROM rule_retry)), 0)
                FROM messages WHERE evaluated = 0""",
        ) {
            when {
                it.getInt(0) == 0 -> null
                it.getInt(1) > 0 -> 60000L
                else -> 600000L
            }
        }.single()
    }

    internal class RuleRetry(val ruleId: String, val zone: String, val attempts: Int)

    internal fun ruleRetries(): Map<String, List<RuleRetry>> = db.read { t ->
        t.queryAll("SELECT message_id, rule_id, zone, attempts FROM rule_retry") {
            it.getString(0) to RuleRetry(it.getString(1), it.getString(2), it.getInt(3))
        }.groupBy({ it.first }, { it.second })
    }

    /**
     * Adds a delivery for each destination of the rules that matched, and a log line for each rule that skipped a code
     * or failed. Erase only when no delivery or rule retry needs the message. [zone] is the one the rules were evaluated with.
     *
     * A rule that failed [MAX_RULE_ATTEMPTS] times is not checked again, because each try can leave a stuck thread.
     * Its deliveries are stored as failed with the result [RULE], so the text stays and the user can send it.
     *
     * Does nothing if this message was already finished, so it can be repeated after a crash.
     */
    fun finishEvaluation(messageId: String, results: List<RuleResult>, zone: ZoneId = ZoneId.systemDefault()) {
        val erased = db.transaction { t ->
            val sender = t.queryAll("SELECT sender FROM messages WHERE id = ? AND evaluated = 0", messageId) { it.getString(0) }
                .firstOrNull() ?: return@transaction false
            val now = System.currentTimeMillis()
            val pending = t.queryAll("SELECT rule_id, attempts FROM rule_retry WHERE message_id = ?", messageId) {
                it.getString(0) to it.getInt(1)
            }.toMap()
            if (pending.isNotEmpty()) t.change("DELETE FROM rule_retry WHERE message_id = ?", messageId)
            var needsRetry = false
            for (r in results) {
                if (pending.isNotEmpty() && r.rule.id !in pending) continue
                when (r.outcome) {
                    Outcome.MATCHED -> for (destinationId in r.rule.destinationIds) {
                        t.change(
                            """INSERT OR IGNORE INTO deliveries (message_id, rule_id, text_template, destination_id, zone, state,
                                created_at, waiting_since) VALUES (?, ?, ?, ?, ?, 'WAITING', ?, ?)""",
                            messageId, r.rule.id, r.rule.textTemplate, destinationId, zone.id, now, now,
                        )
                    }
                    Outcome.SKIPPED_CODE -> addLog(t, now, LogLine.SKIPPED_CODE, sender, r.rule.name, null)
                    Outcome.ERROR -> {
                        val prior = pending[r.rule.id]
                        if (prior == null) {
                            addLog(t, now, LogLine.ERROR, sender, "${r.rule.name}: ${r.trace.lastOrNull()?.error.orEmpty()}", null)
                        }
                        val attempts = (prior ?: 0) + if (r.trace.any { it.refused }) 0 else 1
                        if (attempts >= MAX_RULE_ATTEMPTS) {
                            failRule(t, now, messageId, r.rule, zone)
                        } else {
                            needsRetry = true
                            t.change(
                                "INSERT INTO rule_retry (message_id, rule_id, zone, attempts) VALUES (?, ?, ?, ?)",
                                messageId, r.rule.id, zone.id, attempts,
                            )
                        }
                    }
                    Outcome.NOT_MATCHED, Outcome.NOT_REACHED -> Unit
                }
            }
            if (needsRetry) return@transaction false
            t.change("UPDATE messages SET evaluated = 1 WHERE id = ?", messageId)
            deleteUnneeded(t)
        }
        if (erased) db.eraseOldPages()
    }

    private fun failRule(t: SQLiteDatabase, now: Long, messageId: String, rule: Rule, zone: ZoneId) {
        for (destinationId in rule.destinationIds.distinct()) {
            t.change(
                """INSERT INTO deliveries (message_id, rule_id, text_template, destination_id, zone, state,
                    created_at, waiting_since, last_result) VALUES (?, ?, ?, ?, ?, 'FAILED', ?, ?, ?)""",
                messageId, rule.id, rule.textTemplate, destinationId, zone.id, now, now, RULE,
            )
            val id = t.queryAll("SELECT last_insert_rowid()") { it.getLong(0) }.single()
            addDeliveryLog(t, now, LogLine.FAILED, RULE, id)
        }
    }

    /**
     * Deliveries to send now, oldest message first. A time further away than [RetryPolicy.LONGEST_MS] means that the
     * phone's clock was set back, and that delivery is due too. So [markRetry] and [postpone] cannot wait longer.
     */
    internal fun dueDestinations(now: Long) = db.read { d ->
        d.queryAll(
            """SELECT destination_id FROM deliveries WHERE state = 'WAITING' AND (next_at <= ? OR next_at > ?)
                GROUP BY destination_id ORDER BY MIN(id)""",
            now, now + RetryPolicy.LONGEST_MS,
        ) { it.getString(0) }
    }

    fun due(now: Long, destination: String? = null): List<Delivery> = db.read { d ->
        d.queryAll(
            """SELECT $MESSAGE, d.id, d.rule_id, d.text_template, d.destination_id, d.zone, d.state, d.attempts, d.next_at,
                d.created_at, d.last_result FROM deliveries d JOIN messages m ON m.id = d.message_id
                WHERE d.state = 'WAITING' AND (d.next_at <= ? OR d.next_at > ?)
                AND (? = '1' OR d.destination_id = ?) ORDER BY m.received_at, d.id""",
            now, now + RetryPolicy.LONGEST_MS, if (destination == null) 1 else 0, destination.orEmpty(),
        ) {
            val i = MESSAGE_COLUMNS
            Delivery(
                it.getLong(i), message(it, 0), it.getString(i + 1), it.getString(i + 2), it.getString(i + 3), it.getString(i + 4),
                State.valueOf(it.getString(i + 5)), it.getInt(i + 6), it.getLong(i + 7), it.getLong(i + 8), it.getString(i + 9),
            )
        }
    }

    /** When [due] has the next delivery: 0 means at once, and null means that none is waiting. */
    fun nextAt(now: Long = System.currentTimeMillis()): Long? = db.read { d ->
        d.queryAll(
            "SELECT MIN(CASE WHEN next_at > ? THEN 0 ELSE next_at END) FROM deliveries WHERE state = 'WAITING'",
            now + RetryPolicy.LONGEST_MS,
        ) { it.longOrNull(0) }.single()
    }

    internal fun results(state: State): Set<String> = db.read { d ->
        d.queryAll("SELECT DISTINCT last_result FROM deliveries WHERE state = ? AND last_result IS NOT NULL",
            state.name) { it.getString(0) }.toSet()
    }

    /** Grows with every final failure, also when a delivery that was sent again fails again. */
    internal fun lastFailure(): Long = db.read { d ->
        d.queryAll("SELECT COALESCE(MAX(id), 0) FROM log WHERE kind = '${LogLine.FAILED}'") { it.getLong(0) }.single()
    }

    fun waitingFor(id: String) = db.read { d ->
        d.queryAll("SELECT COUNT(*) FROM deliveries WHERE destination_id = ? AND state = 'WAITING'", id) {
            it.getInt(0)
        }.single()
    }

    class Failure(val id: Long, val result: String, val destinationId: String, val sender: String, val receivedAt: Long)

    /** Failures can outlive the rolling log. Keep the retry action available for every failure. */
    fun failures() = db.read { d ->
        d.queryAll(
            """SELECT d.id, d.last_result, d.destination_id, m.sender, m.received_at
                FROM deliveries d JOIN messages m ON m.id = d.message_id WHERE d.state = 'FAILED' ORDER BY d.id DESC""",
        ) { Failure(it.getLong(0), it.getString(1).orEmpty(), it.getString(2), it.getString(3), it.getLong(4)) }
    }

    fun recentSms() = db.read { d ->
        d.queryAll("SELECT $MESSAGE FROM messages m WHERE source = 'SMS' ORDER BY received_at DESC LIMIT 20") {
            message(it, 0)
        }
    }

    fun counts(): Counts = db.read { d ->
        d.queryAll(
            """SELECT (SELECT COUNT(*) FROM deliveries WHERE state = 'WAITING'),
                (SELECT COUNT(*) FROM deliveries WHERE state = 'FAILED'),
                (SELECT MIN(waiting_since) FROM deliveries WHERE state = 'WAITING'),
                (SELECT at FROM latest WHERE what = '$SENT'), (SELECT at FROM latest WHERE what = '$RECEIVED')""",
        ) { Counts(it.getInt(0), it.getInt(1), it.longOrNull(2), it.longOrNull(3), it.longOrNull(4)) }.single()
    }

    // These change only waiting deliveries, so a late result cannot send something twice.

    fun markSent(id: Long, note: String?) = db.transaction { t ->
        val now = System.currentTimeMillis()
        val changed = t.change(
            "UPDATE deliveries SET state = 'SENT', sent_at = ?, last_result = ? WHERE id = ? AND state = 'WAITING'", now, note, id,
        )
        if (changed > 0) {
            addDeliveryLog(t, now, LogLine.SENT, note.orEmpty(), id)
            setLatest(t, SENT, now)
        }
    }

    /** Final: it is not sent again unless the user asks. */
    fun markFailed(id: Long, note: String) = db.transaction { t ->
        val changed = t.change(
            "UPDATE deliveries SET state = 'FAILED', attempts = attempts + 1, last_result = ? WHERE id = ? AND state = 'WAITING'",
            note, id,
        )
        if (changed > 0) addDeliveryLog(t, System.currentTimeMillis(), LogLine.FAILED, note, id)
    }

    /** Counts a failed attempt. It is logged only if [note] is new, or a dead server would fill the log. */
    fun markRetry(id: Long, at: Long, note: String) = db.transaction { t ->
        val isNew = t.queryAll("SELECT 1 FROM deliveries WHERE id = ? AND last_result = ?", id, note) {}.isEmpty()
        val changed = t.change(
            "UPDATE deliveries SET attempts = attempts + 1, next_at = ?, last_result = ? WHERE id = ? AND state = 'WAITING'",
            at, note, id,
        )
        if (changed > 0 && isNew) addDeliveryLog(t, System.currentTimeMillis(), LogLine.RETRY, note, id)
    }

    /** Nothing that waits for this destination is sent before [at]. This does not count as an attempt. */
    fun postpone(destinationId: String, at: Long) {
        db.transaction {
            it.change(
                """UPDATE deliveries SET next_at = ?
                    WHERE destination_id = ? AND state = 'WAITING' AND (next_at < ? OR next_at > ?)""",
                at, destinationId, at, System.currentTimeMillis() + RetryPolicy.LONGEST_MS,
            )
        }
    }

    /** Explicit discard after confirmation. Never touch another delivery or an unfinished evaluation. */
    fun discardFailure(id: Long) {
        val erased = db.transaction { t ->
            val messageId = t.queryAll("SELECT message_id FROM deliveries WHERE id = ? AND state = 'FAILED'", id) {
                it.getString(0)
            }.singleOrNull() ?: return@transaction false
            t.change("DELETE FROM deliveries WHERE id = ? AND state = 'FAILED'", id)
            t.change("""DELETE FROM messages WHERE id = ? AND evaluated = 1 AND NOT EXISTS
                (SELECT 1 FROM deliveries WHERE message_id = ?)""", messageId, messageId) > 0
        }
        if (erased) db.eraseOldPages()
    }

    /** A manual retry advances the deadline without resetting the delivery's age or attempt count. */
    internal fun retryNow(id: Long) = db.transaction {
        it.change("UPDATE deliveries SET next_at = 0 WHERE id = ? AND state = 'WAITING'", id) > 0
    }

    /** Makes a failed delivery wait again, as if it was new. */
    fun sendAgain(id: Long) {
        db.transaction {
            it.change(
                """UPDATE deliveries SET state = 'WAITING', attempts = 0, next_at = 0, waiting_since = ?, last_result = NULL
                    WHERE id = ? AND state = 'FAILED'""",
                System.currentTimeMillis(), id,
            )
        }
    }

    /** The newest lines first. */
    fun log(limit: Int): List<LogLine> = db.read { d ->
        d.queryAll("SELECT at, kind, sender, detail, delivery_id FROM log ORDER BY id DESC LIMIT ?", limit) {
            LogLine(it.getLong(0), it.getString(1), it.getString(2), it.getString(3), it.longOrNull(4))
        }
    }

    /**
     * Deletes sent texts after [keepSentDays], old log lines, and seen entries that no inbox check can need: a check
     * goes back to the last good one, or 3 days if that is longer. Never deletes what was not sent.
     *
     * [now] can be wrong. If it is far ahead, the newest seen entries stay anyway, so nothing is forwarded twice.
     * Times that were saved while the clock was ahead become [now], or they would count only from that date on.
     */
    fun prune(now: Long, keepSentDays: Int) {
        val monthAgo = now - TimeUnit.DAYS.toMillis(30)
        val seenBefore = minOf(monthAgo, Settings.lastInboxCheck - TimeUnit.DAYS.toMillis(7))
        db.transaction { t ->
            if (!Settings.isBehind(now, newestSms(t))) {
                t.change("UPDATE deliveries SET sent_at = ? WHERE state = 'SENT' AND sent_at > ?", now, now)
                t.change("UPDATE deliveries SET waiting_since = ? WHERE state = 'WAITING' AND waiting_since > ?", now, now)
            }
            t.change(
                "DELETE FROM deliveries WHERE state = 'SENT' AND sent_at < ?", now - TimeUnit.DAYS.toMillis(keepSentDays.toLong()),
            )
            deleteUnneeded(t)
            t.change(
                """DELETE FROM seen WHERE source = 'SMS' AND received_at < ?
                    AND id <= (SELECT id FROM seen WHERE source = 'SMS' ORDER BY id DESC LIMIT 1 OFFSET ?)""",
                seenBefore, MIN_SEEN,
            )
            // No inbox check reads these, and there can be many.
            t.change("DELETE FROM seen WHERE source <> 'SMS' AND received_at < ?", monthAgo)
            t.change("DELETE FROM log WHERE id <= (SELECT id FROM log ORDER BY id DESC LIMIT 1 OFFSET ?)", MAX_LOG_LINES)
        }
        db.eraseOldPages()
    }

    private fun addDeliveryLog(t: SQLiteDatabase, at: Long, kind: String, detail: String, id: Long) {
        val sender = t.queryAll(
            "SELECT m.sender FROM deliveries d JOIN messages m ON m.id = d.message_id WHERE d.id = ?", id,
        ) { it.getString(0) }.single()
        addLog(t, at, kind, sender, detail, id)
    }

    private fun addLog(t: SQLiteDatabase, at: Long, kind: String, sender: String, detail: String, deliveryId: Long?) {
        t.change("INSERT INTO log (at, kind, sender, detail, delivery_id) VALUES (?, ?, ?, ?, ?)", at, kind, sender, detail, deliveryId)
    }

    /** Keeps the newest time, but not one in the future: that came from a wrong clock. */
    private fun setLatest(t: SQLiteDatabase, what: String, at: Long) {
        t.change("DELETE FROM latest WHERE what = ? AND (at < ? OR at > ?)", what, at, System.currentTimeMillis())
        t.change("INSERT OR IGNORE INTO latest (what, at) VALUES (?, ?)", what, at)
    }

    private fun message(c: Cursor, i: Int) = Message(
        id = c.getString(i),
        source = Source.valueOf(c.getString(i + 1)),
        sender = c.getString(i + 2),
        contact = c.getString(i + 3),
        body = unpack(c.getBlob(i + 4)),
        sim = if (c.isNull(i + 5)) null else Sim(c.getInt(i + 5), c.getString(i + 6)),
        sentAt = c.getLong(i + 7),
        receivedAt = c.getLong(i + 8),
        app = c.getString(i + 9),
        title = c.getBlob(i + 10)?.let(::unpack),
    )

    private fun Cursor.longOrNull(i: Int): Long? = if (isNull(i)) null else getLong(i)

    internal companion object {
        /** The result of a delivery whose rule could not be checked. */
        const val RULE = "RULE"
        private const val MAX_RULE_ATTEMPTS = 3
        private const val MAX_LOG_LINES = 2000
        private const val MIN_SEEN = 1000
        private const val SENT = "sent"
        private const val RECEIVED = "received"
        private const val MESSAGE_COLUMNS = 11
        private const val MESSAGE =
            "m.id, m.source, m.sender, m.contact, m.body, m.sim_slot, m.sim_label, m.sent_at, m.received_at, m.app, m.title"

        /**
         * When the newest known SMS was sent, by the clock of the mobile network, or null. A sent time more than a day
         * after the SMS arrived does not count, so one absurd time cannot stop the repair of the saved times. That also
         * skips SMS that arrived while the phone's clock was behind, but earlier ones still count.
         */
        fun newestSms(t: SQLiteDatabase): Long? = t.queryAll(
            "SELECT MAX(sent_at) FROM seen WHERE source = 'SMS' AND sent_at > 0 AND sent_at <= received_at + ?",
            TimeUnit.DAYS.toMillis(1),
        ) { if (it.isNull(0)) null else it.getLong(0) }.single()

        /** For a destination that was deleted. Its failed deliveries stay visible. */
        fun failWaiting(t: SQLiteDatabase, destinationId: String) {
            t.change(
                """INSERT INTO log (at, kind, sender, detail, delivery_id)
                    SELECT ?, 'FAILED', m.sender, 'DELETED', d.id FROM deliveries d JOIN messages m ON m.id = d.message_id
                    WHERE d.destination_id = ? AND d.state = 'WAITING'""",
                System.currentTimeMillis(), destinationId,
            )
            t.change(
                """UPDATE deliveries SET state = 'FAILED', last_result = 'DELETED'
                    WHERE destination_id = ? AND state = 'WAITING'""",
                destinationId,
            )
        }

        /** Deletes messages that were evaluated and that no delivery needs. True if there were any. */
        private fun deleteUnneeded(t: SQLiteDatabase): Boolean = t.change(
            "DELETE FROM messages WHERE evaluated = 1 AND NOT EXISTS (SELECT 1 FROM deliveries d WHERE d.message_id = messages.id)",
        ) > 0

        /** Keeps every character. As text, SQLite would change an emoji that was cut in half, and what follows it. */
        private fun pack(s: String): ByteArray = ByteBuffer.allocate(s.length * 2).apply { asCharBuffer().put(s) }.array()

        private fun unpack(b: ByteArray): String = ByteBuffer.wrap(b).asCharBuffer().toString()
    }
}
