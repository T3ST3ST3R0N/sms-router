package io.github.t3st3st3r0n.smsrouter.receive

import io.github.t3st3st3r0n.smsrouter.core.*
import io.github.t3st3st3r0n.smsrouter.data.*
import io.github.t3st3st3r0n.smsrouter.data.TestStorage.Companion.DAY
import org.junit.Assert.*
import org.junit.Test

class InboxJobTest {
    @get:org.junit.Rule val storage = TestStorage()

    @Test fun hourlyJobPrunesOnlyExpiredSentMessages() {
        val db = storage.open()
        val store = MessageStore(db)
        val now = System.currentTimeMillis()
        Settings.keepSentDays = 2
        val messages = (1..6).map { TestStorage.sms("Sample $it", now + it) }
        val rule = SampleConfig.sms.copy(destinationIds = listOf("target"))
        messages.forEachIndexed { index, m ->
            store.acceptBroadcast(m)
            if (index != 4) {
                val outcome = if (index == 5) Outcome.ERROR else Outcome.MATCHED
                store.finishEvaluation(m.id, listOf(RuleResult(rule, outcome, emptyList())))
            }
        }
        val (expired, recent, waiting, failed) = store.due(now)
        store.markSent(expired.id, "204")
        store.markSent(recent.id, "204")
        db.transaction { it.change("UPDATE deliveries SET sent_at = ? WHERE id = ?", now - 3 * DAY, expired.id) }
        store.markFailed(failed.id, "400")
        var kicked = false
        var checked = false
        val retry = InboxJob.process(InboxJobs.HOURLY, now, store, scan = { throw SecurityException() },
            kick = { kicked = true }, checkHealth = { checked = true })
        assertTrue(retry && kicked && checked)
        assertFalse(Settings.cleanupFailed)
        assertEquals(messages.drop(1).map { it.id }.toSet(),
            db.read { it.queryAll("SELECT id FROM messages") { row -> row.getString(0) }.toSet() })
        assertEquals(waiting.id, store.due(now).single().id)
        assertEquals(1, store.counts().failed)
        assertEquals(messages.takeLast(2), store.unevaluated())
        assertTrue(messages.last().id in store.ruleRetries())
    }

    @Test fun cleanupFailureDoesNotPreventSending() {
        val db = storage.open()
        db.transaction { it.execSQL("DROP TABLE seen") }
        var sent = false
        var checked = false
        val retry = InboxJob.process(InboxJobs.HOURLY, System.currentTimeMillis(), MessageStore(db),
            scan = {}, kick = { sent = true }, checkHealth = { checked = Settings.cleanupFailed })
        assertTrue(retry && sent && checked)
    }
}
