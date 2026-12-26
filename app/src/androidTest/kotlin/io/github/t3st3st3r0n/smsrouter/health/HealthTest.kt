package io.github.t3st3st3r0n.smsrouter.health

import android.app.Notification
import android.app.NotificationManager
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import io.github.t3st3st3r0n.smsrouter.R
import io.github.t3st3st3r0n.smsrouter.core.*
import io.github.t3st3st3r0n.smsrouter.data.*
import io.github.t3st3st3r0n.smsrouter.data.TestStorage.Companion.DAY
import io.github.t3st3st3r0n.smsrouter.data.TestStorage.Companion.MINUTE
import io.github.t3st3st3r0n.smsrouter.send.*
import org.junit.*
import org.junit.Assert.*

class HealthTest {
    @get:org.junit.Rule val storage = TestStorage()
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val c = inst.targetContext
    private val nm = c.getSystemService(NotificationManager::class.java)!!
    private val db by lazy { storage.open() }
    private val store by lazy { MessageStore(db) }
    private val config by lazy { ConfigStore(db, Secrets()) }
    private val rule = SampleConfig.sms.copy(destinationIds = listOf("sample"))
    private val message = TestStorage.sms("Invented private sample", System.currentTimeMillis())
    private val address = "https://example.invalid/invented-secret"
    private val now = message.receivedAt

    @Before fun arrange() {
        // The jobs of the app check its real state, and would post or remove alerts during a test.
        c.getSystemService(android.app.job.JobScheduler::class.java)!!.cancelAll()
        if (Build.VERSION.SDK_INT >= 33) {
            val fd = inst.uiAutomation.executeShellCommand("pm grant ${c.packageName} android.permission.POST_NOTIFICATIONS")
            ParcelFileDescriptor.AutoCloseInputStream(fd).use { it.readBytes() }
        }
        config.saveDestination(SampleConfig.open.copy(id = "sample", url = address))
        store.acceptBroadcast(message)
    }

    @After fun reset() = Alerts.update(c, HealthState(emptyMap()))

    private fun evaluate(outcome: Outcome = Outcome.MATCHED) =
        store.finishEvaluation(message.id, listOf(RuleResult(rule, outcome, emptyList())))

    private fun problems(at: Long = now, permitted: Boolean = true, exempt: Boolean = true) =
        Health.inspect(c, at, store, config, permitted, exempt).troubles

    @Test fun stuckAfter30Minutes() {
        evaluate()
        val since = store.counts().oldestWaitingAt!!
        assertFalse(Trouble.STUCK in problems(since + 29 * MINUTE))
        assertTrue(Trouble.STUCK in problems(since + 31 * MINUTE))
        assertEquals(MINUTE, Health.nextDelay(store.counts(), since + 29 * MINUTE))
        assertNull(Health.nextDelay(store.counts(), since + 31 * MINUTE))
    }

    @Test fun certificateProblemMentionsClock() {
        evaluate()
        store.markRetry(store.due(now).single().id, now + MINUTE, "CERTIFICATE")
        assertEquals(c.getString(R.string.check_clock), problems(now + DAY)[Trouble.STUCK])
    }

    @Test fun ruleProblemTracksPendingAndFailedButNotOldLogs() {
        repeat(3) {
            evaluate(Outcome.ERROR)
            assertTrue(Trouble.RULE_ERROR in problems())
        }
        store.sendAgain(store.log(10).first { it.kind == LogLine.FAILED }.deliveryId!!)
        assertFalse(Trouble.RULE_ERROR in problems())
    }

    @Test fun revokedPermissionIsReported() {
        assertTrue(Trouble.SMS_PERMISSION in problems(permitted = false))
        assertFalse(Trouble.SMS_PERMISSION in problems())
    }

    @Test fun noSmsOnlyWhenEnabled() {
        assertFalse(Trouble.NO_SMS in problems(now + DAY))
        Settings.silenceHours = 10
        assertFalse(Trouble.NO_SMS in problems(now + MINUTE))
        assertTrue(Trouble.NO_SMS in problems(now + DAY))
    }

    @Test fun reminderOnlyWhenNotExempt() {
        Settings.lastOpenedAt = now
        assertFalse(Trouble.REMINDER in problems(now + 5 * DAY, exempt = false))
        assertTrue(Trouble.REMINDER in problems(now + 6 * DAY, exempt = false))
        assertFalse(Trouble.REMINDER in problems(now + 9 * DAY, exempt = true))
    }

    private fun active() = nm.activeNotifications.filter { it.notification.channelId == "problems" &&
        // A check that already runs can still post this. No test here uses it.
        it.tag != Trouble.BATTERY_LIMITS.name }
    private fun awaitCount(n: Int) {
        repeat(100) {
            if (active().size == n) return
            Thread.sleep(50)
        }
        assertEquals(n, active().size)
    }

    /** Android 8 can ignore a cancel while it still posts the alert, so this cancels until the alert is gone. */
    private fun remove(cancel: () -> Unit) {
        repeat(100) {
            cancel()
            if (active().isEmpty()) return
            Thread.sleep(50)
        }
        fail("Android did not remove the alert")
    }

    @Test fun alertIsShownOnceAndRemovedWhenSolved() {
        val state = HealthState(problems(permitted = false))
        Alerts.update(c, state)
        awaitCount(1)
        val posted = active().single().postTime
        Thread.sleep(100)
        Alerts.update(c, state)
        Thread.sleep(200)
        assertEquals(posted, active().single().postTime)
        reset()
        awaitCount(0)
    }

    @Test fun alertNeverContainsBodyOrFullAddress() {
        evaluate()
        store.markFailed(store.due(now).single().id, "DELETED")
        Alerts.update(c, HealthState(problems()))
        awaitCount(1)
        val extras = active().single().notification.extras
        val content = listOf(Notification.EXTRA_TITLE, Notification.EXTRA_TEXT, Notification.EXTRA_BIG_TEXT)
            .joinToString { extras.getCharSequence(it).toString() }
        assertTrue(c.getString(R.string.delivery_deleted) in content)
        assertFalse(message.body in content || address in content || "invented-secret" in content)
    }

    @Test fun heartbeatSendsCountsOnly() {
        evaluate()
        TinyServer().use { server ->
            Settings.heartbeatAddress = server.url
            val response = server.serve {
                val json = Json.parse(it.answer().substringAfter("\r\n\r\n")) as Map<*, *>
                assertEquals(setOf("app", "version", "waiting", "failed", "lastReceivedAt"), json.keys)
                assertEquals("sms-router", json["app"])
                assertEquals(1L, json["waiting"])
                assertEquals(0L, json["failed"])
                assertEquals(now, json["lastReceivedAt"])
            }
            assertNull(HeartbeatJob.send(c, store))
            assertFalse(response.isDone)
            Settings.heartbeatMinutes = 15
            assertEquals(200, (HeartbeatJob.send(c, store) as SendResult.Answered).code)
            response.verify()
        }
    }

    /** What Android does when the user swipes an alert away. */
    private fun swipeAway() {
        val alert = active().single()
        val dismiss = alert.notification.deleteIntent
        assertNotNull("the app does not learn that the alert was dismissed", dismiss)
        dismiss.send()
        remove { nm.cancel(alert.tag, alert.id) }
        // Android delivers the broadcast later, on a slow phone much later.
        repeat(200) {
            if (Trouble.entries.any { Settings.dismissedAlert(it.name) != null }) return
            Thread.sleep(50)
        }
        fail("The dismissal was not stored")
    }

    @Test fun dismissedAlertStaysAwayUntilTheProblemReturns() {
        val state = HealthState(problems(permitted = false))
        Alerts.update(c, state)
        awaitCount(1)
        swipeAway()
        Alerts.update(c, state)
        Thread.sleep(300)
        awaitCount(0)
        Alerts.update(c, HealthState(emptyMap()))
        Alerts.update(c, state)
        awaitCount(1)
    }

    @Test fun newFailureIsShownAfterAnEarlierOneWasDismissed() {
        evaluate()
        store.markFailed(store.due(now).single().id, "400")
        Alerts.update(c, Health.inspect(c, now, store, config, permitted = true, exempt = true))
        awaitCount(1)
        swipeAway()
        val next = TestStorage.sms("Second invented sample", now + 1)
        store.acceptBroadcast(next)
        store.finishEvaluation(next.id, listOf(RuleResult(rule, Outcome.MATCHED, emptyList())))
        store.markFailed(store.due(now).single().id, "400")
        Alerts.update(c, Health.inspect(c, now, store, config, permitted = true, exempt = true))
        awaitCount(1)
    }

    @Test fun alertThatWasNotDismissedReturnsAfterReboot() {
        val state = HealthState(problems(permitted = false))
        Alerts.update(c, state)
        awaitCount(1)
        // A reboot removes notifications without telling the app.
        remove { nm.cancelAll() }
        Alerts.update(c, state)
        awaitCount(1)
    }
}
