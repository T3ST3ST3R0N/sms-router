package io.github.t3st3st3r0n.smsrouter.data

import android.database.DatabaseUtils
import io.github.t3st3st3r0n.smsrouter.core.Condition
import io.github.t3st3st3r0n.smsrouter.core.Message
import io.github.t3st3st3r0n.smsrouter.core.Outcome
import io.github.t3st3st3r0n.smsrouter.core.RetryPolicy
import io.github.t3st3st3r0n.smsrouter.core.Rule
import io.github.t3st3st3r0n.smsrouter.core.RuleResult
import io.github.t3st3st3r0n.smsrouter.core.SeenMatcher
import io.github.t3st3st3r0n.smsrouter.core.Source
import io.github.t3st3st3r0n.smsrouter.core.TextOp
import io.github.t3st3st3r0n.smsrouter.core.Trace
import io.github.t3st3st3r0n.smsrouter.data.TestStorage.Companion.DAY
import io.github.t3st3st3r0n.smsrouter.data.TestStorage.Companion.MINUTE
import io.github.t3st3st3r0n.smsrouter.data.TestStorage.Companion.T
import io.github.t3st3st3r0n.smsrouter.data.TestStorage.Companion.sms
import java.time.ZoneId
import java.util.concurrent.Callable
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class MessageStoreTest {
    @get:org.junit.Rule val storage = TestStorage()
    private lateinit var db: Db
    private lateinit var store: MessageStore

    @Before fun open() {
        db = storage.open()
        store = MessageStore(db)
    }

    private val condition = Condition.Body(TextOp.CONTAINS, "a")
    private fun rule(id: String, vararg to: String) =
        Rule(id, "Rule $id", true, Source.SMS, condition, to.toList(), "$id: {{body}}")

    private fun result(r: Rule, outcome: Outcome = Outcome.MATCHED, error: String? = null) =
        RuleResult(r, outcome, listOf(Trace(condition, outcome != Outcome.NOT_MATCHED, error)))

    private fun evaluate(m: Message, vararg results: RuleResult) = store.finishEvaluation(m.id, results.toList())

    /** Stores a message with one delivery to each of [to], and returns the deliveries. */
    private fun deliver(m: Message, vararg to: String): List<Delivery> {
        assertTrue(store.acceptBroadcast(m))
        evaluate(m, result(rule("r1", *to)))
        return due().filter { it.message.id == m.id }
    }

    private fun due() = store.due(System.currentTimeMillis())
    private fun rows(table: String) = db.read { DatabaseUtils.queryNumEntries(it, table) }

    // Receiving

    @Test fun acceptedMessageSurvivesReopen() {
        val a = sms("سلام\r\n  trailing \u0000 zero, cut emoji \uD83D next 😀 ", T, T + 5)
        val b = Message("n1", Source.NOTIFICATION, "App", null, "text", null, 0, T + 6, "com.example.app", "Title \uD83D")
        assertTrue(store.acceptBroadcast(a))
        assertTrue(store.acceptBroadcast(b))
        // The first connection stays open, as if the process was killed.
        assertEquals(listOf(a, b), MessageStore(storage.open()).unevaluated())
    }

    @Test fun sameMessageFromInboxIsRefused() {
        val m = sms("hello", T, T + 3000)
        assertTrue(store.acceptBroadcast(m))
        assertEquals(0, store.acceptInbox(listOf(m.copy(id = "i1", receivedAt = T + 4000))))
        assertFalse("a repeated broadcast", store.acceptBroadcast(m.copy(id = "b2")))
        assertEquals(1, store.unevaluated().size)
    }

    @Test fun sameMessageFromBroadcastAfterInboxIsRefused() {
        val m = sms("hello")
        assertEquals(1, store.acceptInbox(listOf(m)))
        assertFalse(store.acceptBroadcast(m.copy(id = "b1", receivedAt = T + 1000)))
        assertEquals(listOf(m), store.unevaluated())
    }

    @Test fun parallelAcceptStoresOne() {
        val pool = Executors.newFixedThreadPool(8)
        val start = CyclicBarrier(8)
        val m = sms("hello")
        val accepted = pool.invokeAll(
            List(8) { i ->
                Callable {
                    start.await()
                    val copy = m.copy(id = "copy$i")
                    if (i % 2 == 0) store.acceptBroadcast(copy) else store.acceptInbox(listOf(copy)) == 1
                }
            },
        ).map { it.get() }
        pool.shutdown()
        assertEquals(1, accepted.count { it })
        assertEquals(1, store.unevaluated().size)
        assertEquals(1L, rows("seen"))
    }

    @Test fun twoEqualEntriesAreClaimedSeparately() {
        // Without a sent time, two equal broadcasts are two messages.
        val m = sms("hello", sentAt = 0, receivedAt = T)
        assertTrue(store.acceptBroadcast(m.copy(id = "b1")))
        assertTrue(store.acceptBroadcast(m.copy(id = "b2")))
        val inbox = listOf("i1", "i2", "i3").map { m.copy(id = it, sentAt = T, receivedAt = T + 1000) }
        assertEquals(1, store.acceptInbox(inbox))
        assertEquals(3L, rows("seen"))
        assertEquals("every row has its own entry", 0, store.acceptInbox(inbox))
    }

    @Test fun secondScanFindsNothingNew() {
        val rows = listOf(sms("a"), sms("a", T + 1000), sms("b", 0, T), sms("a", T, sender = "+15550199"), sms("c", 0, 0))
        assertTrue(store.acceptBroadcast(rows[1].copy(id = "b1", receivedAt = T + 9000)))
        assertEquals(4, store.acceptInbox(rows))
        repeat(2) { assertEquals(0, store.acceptInbox(rows.map { it.copy(id = "again $it") }.shuffled())) }
        assertEquals(5, store.unevaluated().size)
    }

    /** The first copy was deleted from the inbox, so only the times show that the row is another message. */
    @Test fun equalTextIsNewWhenItsRowWasNeverScanned() {
        store.acceptInbox(listOf(sms("hello", T)))
        assertEquals(1, store.acceptInbox(listOf(sms("hello", T + MINUTE))))
    }

    /** A bank app can show the same text that the bank sends by SMS. */
    @Test fun notificationNeverHidesAnSms() {
        val sms = sms("hello", T, T, sender = "MyBank")
        val shown = sms.copy(id = "n1", source = Source.NOTIFICATION, app = "com.example.bank", sim = null)
        assertTrue(store.acceptBroadcast(shown))
        assertEquals("found by the inbox", 1, store.acceptInbox(listOf(sms)))
        assertEquals("only once", 0, store.acceptInbox(listOf(sms)))
        assertFalse(store.acceptBroadcast(sms.copy(id = "b1")))
        assertFalse(store.acceptBroadcast(shown.copy(id = "n2")))
        assertEquals(setOf(sms, shown), store.unevaluated().toSet())
    }

    @Test fun smsNeverHidesANotification() {
        val sms = sms("hello", T, T, sender = "MyBank")
        assertEquals(1, store.acceptInbox(listOf(sms)))
        assertTrue(store.acceptBroadcast(sms.copy(id = "n1", source = Source.NOTIFICATION)))
        assertEquals(2, store.unevaluated().size)
    }

    @Test fun wholeScanOrNothing() {
        val bad = listOf(sms("a"), sms("b").copy(id = "same"), sms("c").copy(id = "same"))
        assertTrue(runCatching { store.acceptInbox(bad) }.isFailure)
        assertEquals(0L, rows("seen"))
        assertEquals(0, store.unevaluated().size)
    }

    @Test fun unevaluatedIsOldestFirst() {
        store.acceptInbox(listOf(sms("new", T + 2), sms("old", T), sms("middle", T + 1)))
        assertEquals(listOf("old", "middle", "new"), store.unevaluated().map { it.body })
    }

    // Evaluation

    @Test fun unmatchedBodyIsErased() {
        val m = sms("INVENTED-BODY", T).copy(title = "INVENTED-TITLE")
        store.acceptBroadcast(m)
        for (s in listOf(m.body, m.title!!, m.contact!!)) assertTrue(s, storage.contains(s))
        evaluate(m, result(rule("r1", "d1"), Outcome.NOT_MATCHED), result(rule("r2", "d1"), Outcome.NOT_REACHED))
        for (s in listOf(m.body, m.title!!, m.contact!!)) assertFalse(s, storage.contains(s))
        db.close()
        for (s in listOf(m.body, m.title!!, m.contact!!)) assertFalse(s, storage.contains(s))
        assertTrue("the key remains", storage.contains(SeenMatcher.key(m.sender, m.body)))
        assertFalse(store.acceptBroadcast(m))
        assertEquals(emptyList<Message>(), store.unevaluated())
    }

    @Test fun deliveriesPerDestination() {
        val m = sms("hello")
        store.acceptBroadcast(m)
        val results = arrayOf(result(rule("r1", "d1", "d2")), result(rule("r2", "d1", "d2", "d1")))
        store.finishEvaluation(m.id, results.toList(), ZoneId.of("Asia/Tehran"))
        evaluate(m, *results)

        val all = due()
        assertEquals(listOf("r1 d1", "r1 d2", "r2 d1", "r2 d2"), all.map { "${it.ruleId} ${it.destinationId}" })
        for (d in all) {
            assertEquals(m, d.message)
            assertEquals("${d.ruleId}: {{body}}", d.textTemplate)
            assertEquals("Asia/Tehran", d.zone)
            assertEquals(State.WAITING, d.state)
            assertEquals(0, d.attempts)
            assertNull(d.lastResult)
        }
        assertEquals(emptyList<Message>(), store.unevaluated())
    }

    @Test fun skippedAndFailedRulesAreLoggedOnce() {
        val m = sms("INVENTED-BODY")
        store.acceptBroadcast(m)
        repeat(2) {
            evaluate(
                m, result(rule("r1", "d1"), Outcome.SKIPPED_CODE), result(rule("r2", "d1"), Outcome.ERROR, "Regex took too long"),
                result(rule("r3", "d1"), Outcome.NOT_MATCHED),
            )
        }
        val log = store.log(10)
        assertEquals(
            listOf(LogLine.ERROR to "Rule r2: Regex took too long", LogLine.SKIPPED_CODE to "Rule r1"),
            log.map { it.kind to it.detail },
        )
        assertTrue(log.all { it.sender == m.sender && it.deliveryId == null })
        assertEquals(emptyList<Delivery>(), due())
        assertEquals(listOf(m), MessageStore(storage.open()).unevaluated())
        evaluate(m, result(rule("r2", "d1"), Outcome.NOT_MATCHED))
        assertTrue(store.unevaluated().isEmpty())
        assertFalse(storage.contains(m.body))
    }

    @Test fun evaluatingAnUnknownMessageDoesNothing() {
        evaluate(sms("never stored"), result(rule("r1", "d1")))
        assertEquals(0L, rows("deliveries"))
    }

    // Sending

    @Test fun dueIsOldestFirstAndOnlyWhatMayBeSentNow() {
        val (late) = deliver(sms("late", T + 1), "d1")
        val (early) = deliver(sms("early", T), "d1")
        assertEquals(listOf(early.id, late.id), due().map { it.id })
        val now = System.currentTimeMillis()
        assertTrue("at once", store.nextAt()!! <= now)
        store.markRetry(early.id, now + MINUTE, "500")
        store.markRetry(late.id, now + 2 * MINUTE, "500")
        assertEquals(emptyList<Delivery>(), store.due(now + MINUTE - 1))
        assertEquals(listOf(early.id), store.due(now + MINUTE).map { it.id })
        assertEquals(now + MINUTE, store.nextAt())
    }

    @Test fun nothingWaitingHasNoNextTime() = assertNull(store.nextAt())

    /** Otherwise a clock that was once years ahead would block a message for years. */
    @Test fun clockSetBackDoesNotBlockAMessage() {
        val (d) = deliver(sms("a"), "d1")
        val wrong = System.currentTimeMillis() + 1000 * DAY
        store.markRetry(d.id, wrong, "500")
        assertEquals(listOf(d.id), due().map { it.id })
        assertEquals("nextAt agrees", 0L, store.nextAt())
        store.postpone("d1", System.currentTimeMillis() + MINUTE)
        assertEquals("a new time counts again", emptyList<Delivery>(), due())
    }

    /** The longest delay that RetryPolicy gives. A later time can only come from another clock. */
    @Test fun delaysUpToOneHourAreRespected() {
        val now = System.currentTimeMillis()
        val hour = RetryPolicy.LONGEST_MS
        deliver(sms("a"), "d1")
        store.postpone("d1", now + hour)
        assertEquals(emptyList<Delivery>(), store.due(now))
        assertEquals(now + hour, store.nextAt(now))
        assertEquals("the clock was set back", 1, store.due(now - 1).size)
        assertEquals(0L, store.nextAt(now - 1))
    }

    @Test fun retriesCountAndKeepTheReason() {
        val (d) = deliver(sms("a"), "d1")
        for (note in listOf("500", "500", "502")) store.markRetry(d.id, 0, note)
        val now = due().single()
        assertEquals(3, now.attempts)
        assertEquals("502", now.lastResult)
        assertEquals(State.WAITING, now.state)
        assertEquals("one line for each new reason", listOf("502", "500"), store.log(10).map { it.detail })
        assertEquals(setOf(LogLine.RETRY), store.log(10).map { it.kind }.toSet())
    }

    @Test fun sentAndFailedAreFinal() {
        val (a, b) = deliver(sms("a"), "d1", "d2")
        val before = System.currentTimeMillis()
        store.markSent(a.id, "200")
        store.markFailed(b.id, "400")
        // A late answer must not send it again.
        store.markRetry(a.id, 0, "500")
        store.markFailed(a.id, "400")
        assertEquals(emptyList<Delivery>(), due())
        assertEquals(
            listOf(Triple(LogLine.FAILED, "400", b.id), Triple(LogLine.SENT, "200", a.id)),
            store.log(10).map { Triple(it.kind, it.detail, it.deliveryId) },
        )
        assertTrue(store.log(1).single().at >= before)
    }

    @Test fun counts() {
        assertEquals(Counts(0, 0, null, null, null), store.counts())
        val before = System.currentTimeMillis()
        val (a, b) = deliver(sms("a", T, T + 1), "d1", "d2")
        deliver(sms("b", T + 5, T + 6), "d1")
        store.acceptBroadcast(sms("late", T - DAY))
        store.markFailed(b.id, "400")
        val c = store.counts()
        assertEquals(listOf<Any?>(2, 1, null, T + 6), listOf(c.waiting, c.failed, c.lastSentAt, c.lastReceivedAt))
        assertTrue(c.oldestWaitingAt!! in before..System.currentTimeMillis())
        store.markSent(a.id, null)
        assertTrue(store.counts().lastSentAt!! >= before)
        store.prune(System.currentTimeMillis() + 90 * DAY, 7)
        assertEquals("known after pruning too", T + 6, store.counts().lastReceivedAt)
        assertTrue(store.counts().lastSentAt!! >= before)
    }

    @Test fun postponeMovesOnlyOneDestinationAndOnlyLater() {
        val now = System.currentTimeMillis()
        val (a, b) = deliver(sms("a"), "d1", "d2")
        val (c) = deliver(sms("b"), "d1")
        store.markRetry(c.id, now + 5 * MINUTE, "500")
        store.postpone("d1", now + MINUTE)
        assertEquals(listOf(b.id), store.due(now).map { it.id })
        assertEquals(setOf(a.id, b.id), store.due(now + MINUTE).map { it.id }.toSet())
        assertEquals("not an attempt", 0, store.due(now + MINUTE).first { it.id == a.id }.attempts)
        assertEquals(3, store.due(now + 5 * MINUTE).size)
    }

    @Test fun retryNowOnlyAdvancesTheSelectedWaitingDelivery() {
        val (selected, other, failed) = deliver(sms("a"), "d1", "d2", "d3")
        val later = System.currentTimeMillis() + 5 * MINUTE
        store.markRetry(selected.id, later, "503")
        store.markRetry(other.id, later, "500")
        store.markFailed(failed.id, "400")
        assertTrue(due().isEmpty())
        assertTrue(store.retryNow(selected.id))
        val retry = due().single()
        assertEquals(selected.id, retry.id)
        assertEquals(1, retry.attempts)
        assertEquals("503", retry.lastResult)
        store.markSent(selected.id, "200")
        assertFalse(store.retryNow(selected.id))
        assertFalse(store.retryNow(failed.id))
        assertTrue(due().isEmpty())
        assertEquals(other.id, store.due(later).single().id)
    }

    @Test fun sendAgainResetsAttempts() {
        val (a, sent) = deliver(sms("a"), "d1", "d2")
        repeat(3) { store.markRetry(a.id, 0, "500") }
        store.markFailed(a.id, "400")
        store.markSent(sent.id, "200")
        val before = System.currentTimeMillis()
        store.sendAgain(a.id)
        store.sendAgain(sent.id)
        val again = due().single()
        assertEquals(a.id, again.id)
        assertEquals(0, again.attempts)
        assertEquals("sms text stays", "a", again.message.body)
        assertTrue("waiting only since now", store.counts().oldestWaitingAt!! >= before)
    }

    // Cleaning

    @Test fun pruneNeverTouchesWaitingOrFailed() {
        val (waiting, failed, sent) = deliver(sms("KEPT-BODY"), "d1", "d2", "d3")
        val (only) = deliver(sms("SENT-BODY"), "d1")
        val new = sms("NEW-BODY").also(store::acceptBroadcast)
        store.markFailed(failed.id, "400")
        store.markSent(sent.id, "200")
        store.markSent(only.id, "200")
        val now = System.currentTimeMillis()

        store.prune(now + 7 * DAY - MINUTE, 7)
        assertEquals("sent texts stay for 7 days", 4L, rows("deliveries"))
        assertTrue(storage.contains("SENT-BODY"))

        store.prune(now + 1000 * DAY, 7)
        assertFalse(storage.contains("SENT-BODY"))
        assertEquals(listOf(waiting.id), due().map { it.id })
        assertEquals("KEPT-BODY", due().single().message.body)
        assertEquals(1, store.counts().failed)
        assertEquals(listOf(new), store.unevaluated())
        store.sendAgain(failed.id)
        assertEquals(2, due().size)
    }

    /** The key stays while an inbox check could still read the message. */
    @Test fun seenEntriesOutliveEveryInboxCheck() {
        val day = { n: Int -> sms("day $n", T - n * DAY) }
        val scan = listOf(day(29), day(31), day(46), day(48))
        store.acceptInbox(scan)
        // The newest 1000 always stay, whatever their age.
        val sql = "INSERT INTO seen (message_key, source, sent_at, received_at, by_broadcast) VALUES ('k', 'SMS', $T, $T, 1)"
        db.transaction { t -> repeat(1000) { t.execSQL(sql) } }
        fun left() = rows("seen") - 1000

        Settings.lastInboxCheck = 0
        store.prune(T, 7)
        assertEquals("never checked", 4L, left())

        Settings.lastInboxCheck = T - 40 * DAY
        store.prune(T, 7)
        assertEquals("7 days before the last check", 3L, left())
        assertEquals(0, store.acceptInbox(scan.take(3)))

        Settings.lastInboxCheck = T
        store.prune(T, 7)
        assertEquals("30 days", 1L, left())
    }

    /** The next scan with the right clock would forward all of them again. */
    @Test fun clockFarAheadDoesNotForgetWhatWasSeen() {
        val scan = List(5) { sms("day $it", T - it * DAY) }
        store.acceptInbox(scan)
        val sql = "INSERT INTO seen (message_key, source, sent_at, received_at, by_broadcast) VALUES ('k', 'NOTIFICATION', $T, $T, 1)"
        db.transaction { t -> repeat(1000) { t.execSQL(sql) } }
        Settings.lastInboxCheck = T + 3000 * DAY
        store.prune(T + 3000 * DAY, 7)
        assertEquals("only the notifications", 5L, rows("seen"))
        assertEquals(0, store.acceptInbox(scan))
    }

    @Test fun pruneCorrectsTimesFromAClockThatWasAhead() {
        val (sent, waiting) = deliver(sms("SENT-BODY"), "d1", "d2")
        store.markSent(sent.id, "200")
        // Seen from ten days ago, everything here happened in the future.
        val now = System.currentTimeMillis() - 10 * DAY
        store.prune(now, 7)
        assertEquals("the alert for stuck messages works again", now, store.counts().oldestWaitingAt)
        store.prune(now + 7 * DAY, 7)
        assertEquals("not yet 7 days", 2L, rows("deliveries"))
        store.prune(now + 7 * DAY + 1, 7)
        assertEquals("does not stay for years", 1L, rows("deliveries"))
        assertEquals(listOf(waiting.id), due().map { it.id })
    }

    @Test fun pruneWithAResetClockChangesNothing() {
        val (sent) = deliver(sms("a"), "d1", "d2")
        store.markSent(sent.id, "200")
        val before = store.counts()
        store.prune(5_000, 7)
        assertEquals(before, store.counts())
        assertEquals(2L, rows("deliveries"))
        assertEquals(1L, rows("seen"))
    }

    // Clocks. Set up in June 2027, and a flat battery sets the phone back to January.

    private val june = 1_812_000_000_000
    private val january = june - 150 * DAY

    @Test fun clockMonthsBehindDoesNotReachMessagesFromBeforeTheSetup() {
        Settings.forwardingSince = june
        Settings.lastInboxCheck = june + DAY
        store.acceptBroadcast(sms("after the setup", june + MINUTE))
        val beforeSetup = sms("private, from March", june - 90 * DAY)
        store.correctTimes(january)
        assertEquals(june, Settings.forwardingSince)
        assertEquals(june + DAY, Settings.lastInboxCheck)
        assertTrue(beforeSetup.receivedAt < Settings.forwardingSince)
    }

    @Test fun clockAheadAtTheSetupIsRepairedOnceAnSmsShowsTheTime() {
        val ahead = june + 1000 * DAY
        Settings.forwardingSince = ahead
        Settings.lastInboxCheck = ahead
        store.correctTimes(june)
        assertEquals("no SMS yet, so the clock could also be behind now", ahead, Settings.forwardingSince)

        // The network gives the right time, whatever the phone shows.
        store.acceptBroadcast(sms("first", sentAt = june - DAY, receivedAt = ahead + DAY))
        store.correctTimes(june)
        assertEquals(june, Settings.forwardingSince)
        assertEquals(ahead, Settings.lastInboxCheck)
    }

    @Test fun oneAbsurdSentTimeDoesNotStopTheRepair() {
        store.acceptBroadcast(sms("sent in 2099", sentAt = june + 26_000 * DAY, receivedAt = june))
        Settings.forwardingSince = june + 1000 * DAY
        store.correctTimes(june)
        assertEquals("proves nothing alone", june + 1000 * DAY, Settings.forwardingSince)
        store.acceptBroadcast(sms("normal", june))
        store.correctTimes(june)
        assertEquals(june, Settings.forwardingSince)
    }

    @Test fun absurdSentTimeDoesNotHideThatTheClockIsBehind() {
        Settings.forwardingSince = june
        store.acceptBroadcast(sms("normal", june + MINUTE))
        store.acceptBroadcast(sms("sent in 2099", sentAt = june + 26_000 * DAY, receivedAt = june + 2 * MINUTE))
        store.correctTimes(january)
        assertEquals(june, Settings.forwardingSince)
    }

    @Test fun notificationsAndUnknownTimesAreNoEvidence() {
        val ahead = june + 1000 * DAY
        store.acceptBroadcast(Message("n1", Source.NOTIFICATION, "App", null, "a", null, june, june, "com.example.app"))
        store.acceptBroadcast(sms("no sent time", sentAt = 0, receivedAt = june))
        Settings.forwardingSince = ahead
        store.correctTimes(june)
        assertEquals(ahead, Settings.forwardingSince)
    }

    @Test fun oldEvidenceSurvivesPruning() {
        Settings.forwardingSince = june
        store.acceptBroadcast(sms("after the setup", june + MINUTE))
        Settings.lastInboxCheck = june + 300 * DAY
        store.prune(june + 300 * DAY, 7)
        store.correctTimes(january)
        assertEquals(june, Settings.forwardingSince)
    }

    @Test fun pruneWithAClockBehindKeepsWaitingTimes() {
        deliver(sms("a", System.currentTimeMillis()), "d1")
        val before = store.counts()
        store.prune(System.currentTimeMillis() - 10 * DAY, 7)
        assertEquals(before, store.counts())
    }

    @Test fun messagesByBroadcastDoNotDependOnTheClock() {
        Settings.forwardingSince = Long.MAX_VALUE
        assertTrue(store.acceptBroadcast(sms("a", june, january)))
        assertEquals(1, store.unevaluated().size)
    }

    @Test fun logIsCappedAndNewestFirst() {
        db.transaction { t ->
            repeat(2100) { t.execSQL("INSERT INTO log (at, kind, sender, detail) VALUES ($it, 'RETRY', 'a', 'note $it')") }
        }
        store.prune(System.currentTimeMillis(), 7)
        assertEquals(2000, store.log(5000).size)
        assertEquals(listOf("note 2099", "note 2098"), store.log(2).map { it.detail })
    }
}
