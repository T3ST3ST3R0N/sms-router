package io.github.t3st3st3r0n.smsrouter.send

import io.github.t3st3st3r0n.smsrouter.core.*
import io.github.t3st3st3r0n.smsrouter.data.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class PipelineTest {
    @get:org.junit.Rule val storage = TestStorage()
    private val db by lazy { storage.open() }
    private val store by lazy { MessageStore(db) }
    private val config by lazy { ConfigStore(db, Secrets()) }
    private var now = System.currentTimeMillis()
    private val d = SampleConfig.open.copy(url = "https://example.invalid/", preset = "webhook")
    private val rule = SampleConfig.sms.copy(enabled = true, condition = Condition.Body(TextOp.CONTAINS, "sample"),
        destinationIds = listOf(d.id))
    private val calls = AtomicInteger()
    private fun answer(code: Int) = SendResult.Answered(code, null, "")
    private var respond: (HttpRequest) -> SendResult = { answer(200) }
    private var online = true
    private val runner by lazy {
        Runner(store, config, { now }, { online }) { request, _, _ ->
            calls.incrementAndGet()
            respond(request)
        }
    }

    @Before fun setup() {
        config.replaceAll(Config(listOf(d), listOf(rule)))
        add(1)
    }

    private fun add(number: Int) {
        store.acceptBroadcast(TestStorage.sms("sample $number", now + number))
    }

    @Test fun retriesUntilAccepted() {
        respond = { answer(500) }
        for (i in 1..2) {
            assertEquals(1, runner.run().waiting)
            now += RetryPolicy.delayMs(i)
            assertEquals(i, store.due(now).single().attempts)
        }
        respond = { answer(200) }
        assertEquals(RunSummary(1, 0, 0), runner.run())
        assertEquals(3, calls.get())
    }

    @Test fun status400IsFinal() {
        respond = { answer(400) }
        assertEquals(RunSummary(0, 1, 0), runner.run())
        assertEquals(LogLine.FAILED, store.log(1).single().kind)
    }

    @Test fun noAnswerPostponesWholeDestination() {
        for (i in 2..50) add(i)
        respond = { SendResult.NoAnswer(Problem.CERTIFICATE) }
        assertEquals(50, runner.run().waiting)
        assertEquals(1, calls.get())
        assertTrue(store.due(now).isEmpty())
        assertEquals("CERTIFICATE", store.due(now + 10000).first().lastResult)
    }

    @Test fun serverErrorOnOneMessageDoesNotStopTheNext() {
        add(2)
        respond = { if (calls.get() == 1) SendResult.Answered(500, "99999", "") else answer(200) }
        assertEquals(RunSummary(1, 0, 1), runner.run())
        assertEquals(now + RetryPolicy.LONGEST_MS, store.nextAt(now))
    }

    @Test fun deadServerDoesNotDelayOther() {
        val second = d.copy(id = "other", url = "https://other.invalid/")
        config.saveDestination(second)
        config.saveRule(rule.copy(destinationIds = listOf(d.id, second.id)))
        val reached = CountDownLatch(1)
        respond = {
            if (it.url == d.url) {
                assertTrue(reached.await(3, TimeUnit.SECONDS))
                SendResult.NoAnswer(Problem.TIMEOUT)
            } else {
                reached.countDown()
                answer(200)
            }
        }
        assertEquals(RunSummary(1, 0, 1), runner.run())
    }

    @Test fun offlineDoesNotCountAsAttempt() {
        online = false
        assertEquals(1, runner.run().waiting)
        assertEquals(0, calls.get())
        assertEquals(0, store.due(now + 60000).single().attempts)
    }

    @Test fun editedDestinationIsUsedForWaiting() {
        respond = { answer(500) }
        runner.run()
        now += 10000
        val changed = d.copy(url = "https://edited.invalid/")
        config.saveDestination(changed)
        respond = { assertEquals(changed.url, it.url); answer(200) }
        assertEquals(1, runner.run().sent)
    }

    @Test fun parallelKicksSendOnce() {
        val tasks = List(6) { java.util.concurrent.FutureTask { runner.run() } }
        tasks.forEach { Thread(it).start() }
        tasks.forEach { it.get(10, TimeUnit.SECONDS) }
        assertEquals(1, calls.get())
    }

    @Test fun missingKeyKeepsDeliveryButDeletionFailsVisibly() {
        TestStorage.deleteKeys()
        assertEquals(1, runner.run().waiting)
        assertEquals(0, calls.get())
        config.deleteDestination(d.id)
        assertEquals(1, store.counts().failed)
        assertEquals(LogLine.FAILED, store.log(1).single().kind)
    }

    @Test fun danglingRuleFailsVisibly() {
        config.deleteDestination(d.id)
        assertEquals(1, runner.run().failed)
    }

    @Test fun damagedDatabaseWithNoRulesKeepsSms() {
        config.deleteRule(rule.id)
        Settings.databaseDamagedAt = now
        runner.run()
        assertEquals(1, store.unevaluated().size)
    }

    @Test fun interruptedAndOutOfMemoryKeepMessage() {
        for (error in listOf(InterruptedException(), OutOfMemoryError())) {
            try {
                runner.evaluate { _, _ -> throw error }
                assertEquals(1, store.unevaluated().size)
            } finally {
                Thread.interrupted()
            }
        }
    }

    @Test fun deliveryKeepsItsTimeZone() {
        val message = store.unevaluated().single()
        val timed = rule.copy(textTemplate = "{{receivedAt}}")
        val zone = java.time.ZoneId.of("Pacific/Kiritimati")
        store.finishEvaluation(message.id, listOf(RuleResult(timed, Outcome.MATCHED, emptyList())), zone)
        respond = {
            assertTrue(String(it.body!!).contains("+14:00"))
            answer(200)
        }
        assertEquals(1, runner.run().sent)
    }

    @Test fun incompleteDestinationWaitsForInput() {
        config.replaceAll(Config(listOf(d), listOf(rule), setOf(d.id)))
        assertEquals(1, runner.run().waiting)
        assertEquals(0, calls.get())
    }

    @Test fun configuredHttpIsAllowedWithWarning() {
        val plain = d.copy(url = "http://example.invalid/")
        assertEquals(io.github.t3st3st3r0n.smsrouter.R.string.http_warning, plain.transportWarning())
        assertNull(d.transportWarning())
        config.saveDestination(plain)
        respond = { assertEquals(plain.url, it.url); answer(200) }
        assertEquals(1, runner.run().sent)
    }

    @Test fun editDuringBatchAppliesToNextWaitingDelivery() {
        add(2)
        val changed = d.copy(url = "https://new.invalid/")
        val addresses = mutableListOf<String>()
        respond = {
            addresses += it.url
            config.saveDestination(changed)
            answer(200)
        }
        assertEquals(2, runner.run().sent)
        assertEquals(listOf(d.url, changed.url), addresses)
    }

    @Test fun deliveryDeletedAndRecreatedDuringBatchStaysFailed() {
        add(2)
        respond = {
            config.deleteDestination(d.id)
            config.saveDestination(d)
            answer(200)
        }
        runner.run()
        assertEquals(1, calls.get())
        assertEquals(2, store.counts().failed)
    }

    @Test fun newSmsReachesOtherDestinationWhileFirstIsStillSending() {
        val other = d.copy(id = "fast", url = "https://fast.invalid/")
        config.saveDestination(other)
        val blocked = CountDownLatch(1)
        val release = CountDownLatch(1)
        val reached = CountDownLatch(1)
        respond = {
            if (it.url == d.url) {
                blocked.countDown()
                release.await(8, TimeUnit.SECONDS)
            } else {
                reached.countDown()
            }
            answer(200)
        }
        val first = java.util.concurrent.FutureTask { runner.run() }
        val second = java.util.concurrent.FutureTask { runner.run() }
        var started = false
        Thread(first).start()
        try {
            assertTrue(blocked.await(3, TimeUnit.SECONDS))
            config.saveRule(rule.copy(destinationIds = listOf(other.id)))
            add(2)
            Thread(second).start()
            started = true
            assertTrue(reached.await(3, TimeUnit.SECONDS))
        } finally {
            release.countDown()
            first.get()
            if (started) second.get()
        }
        assertEquals(2, calls.get())
    }

    @Test fun oneSilentMessageCannotStarveItsNeighbors() {
        add(2)
        respond = {
            if (String(it.body!!).contains("sample 1")) SendResult.NoAnswer(Problem.TIMEOUT) else answer(200)
        }
        assertEquals(2, runner.run().waiting)
        assertEquals(1, calls.get())
        now += 10000
        assertEquals(RunSummary(1, 0, 1), runner.run())
    }

    @Test fun badZoneIsLoggedAndOnlyThatMessageRetries() {
        runner.evaluate { engine, m -> engine.evaluate(listOf(rule), m) }
        db.transaction { it.execSQL("UPDATE deliveries SET zone = 'Invalid/Example'") }
        add(2)
        assertEquals(RunSummary(1, 0, 1), runner.run())
        assertEquals(now + 10000, store.nextAt(now))
        assertEquals("REQUEST", store.log(10).single { it.kind == LogLine.RETRY }.detail)
    }

    @Test fun refusedRegexGetsATurnBeforeTheMessageThatTimedOut() {
        add(2)
        runner.evaluate { _, message ->
            val trace = Trace(rule.condition, false, "Regex took too long", refused = message.body == "sample 2")
            listOf(RuleResult(rule, Outcome.ERROR, listOf(trace)))
        }
        val order = mutableListOf<String>()
        runner.evaluate { engine, message ->
            order += message.body
            engine.evaluate(listOf(rule), message)
        }
        assertEquals(listOf("sample 2", "sample 1"), order)
        assertEquals(2, runner.run().sent)
    }

    @Test fun retryOnlyErroredRuleAfterRestart() {
        config.saveRule(rule.copy(stopAfterMatch = false))
        val broken = rule.copy(id = "broken", stopAfterMatch = false, condition = Condition.Body(TextOp.REGEX, "["))
        config.saveRule(broken)
        assertEquals(1, runner.run().sent)
        assertEquals(1, MessageStore(storage.open()).unevaluated().size)
        assertEquals(0, runner.run().sent)
        assertEquals(1, store.log(10).count { it.kind == LogLine.ERROR })
        config.saveRule(broken.copy(condition = rule.condition))
        config.saveRule(rule.copy(id = "unrelated"))
        assertEquals(1, runner.run().sent)
        assertTrue(store.unevaluated().isEmpty())
    }

    @Test fun ruleThatKeepsFailingBecomesAVisibleFailure() {
        config.saveRule(rule.copy(condition = Condition.Body(TextOp.REGEX, "[")))
        repeat(2) { runner.run() }
        assertEquals("two failures can still recover", 1, store.unevaluated().size)
        repeat(2) { runner.run() }
        assertTrue("retried without end", store.unevaluated().isEmpty())
        assertTrue(store.ruleRetries().isEmpty())
        assertEquals(1, store.counts().failed)
        assertEquals(0, calls.get())
        val line = store.log(10).single { it.kind == LogLine.FAILED }
        assertEquals("RULE", line.detail)

        var body = ""
        respond = { body = String(it.body!!); answer(200) }
        store.sendAgain(line.deliveryId!!)
        assertEquals(RunSummary(1, 0, 0), runner.run())
        assertTrue("the text must survive", body.contains("sample 1"))
    }

    @Test fun refusedMessageNeverUsesUpItsAttempts() {
        repeat(5) {
            runner.evaluate { _, _ ->
                listOf(RuleResult(rule, Outcome.ERROR, listOf(Trace(rule.condition, false, "Regex took too long", refused = true))))
            }
        }
        assertEquals(1, store.unevaluated().size)
        assertEquals(0, store.counts().failed)
        assertEquals(1, runner.run().sent)
    }

    @Test fun failedRuleWaitsForTheCooldownButNewMessagesDoNot() {
        runner.evaluate { _, _ ->
            listOf(RuleResult(rule, Outcome.ERROR, listOf(Trace(rule.condition, false, "Regex took too long"))))
        }
        assertEquals(600000L, store.evaluationDelay())
        add(2)
        assertEquals(60000L, store.evaluationDelay())
        runner.run()
        assertNull(store.evaluationDelay())
    }
}
