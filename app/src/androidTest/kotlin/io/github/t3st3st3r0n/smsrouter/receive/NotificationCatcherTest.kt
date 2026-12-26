package io.github.t3st3st3r0n.smsrouter.receive

import android.app.Notification
import android.content.ComponentName
import android.content.pm.PackageManager
import android.os.Process
import android.service.notification.StatusBarNotification
import androidx.test.platform.app.InstrumentationRegistry
import io.github.t3st3st3r0n.smsrouter.core.*
import io.github.t3st3st3r0n.smsrouter.data.*
import org.junit.Assert.*
import org.junit.Test

class NotificationCatcherTest {
    @get:org.junit.Rule val storage = TestStorage()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val db by lazy { storage.open() }
    private val store by lazy { MessageStore(db) }
    private val chosen = "com.example.chosen"
    private val rule = Rule("n", "Sample", true, Source.NOTIFICATION, Condition.FromApp(chosen), listOf("d"))
    private val config by lazy {
        ConfigStore(db, Secrets(), rulesChanged = { NotificationCatcher.sync(context, it) })
    }
    private val intake by lazy { NotificationIntake(context, store) { listOf(rule) } }

    private fun post(text: String = "Sample", pkg: String = chosen, flags: Int = 0, id: Int = 1,
                     big: String? = null, title: String = "Heading"): StatusBarNotification {
        val n = Notification.Builder(context, "samples").setContentTitle(title).setContentText(text).build()
        n.flags = flags
        if (big != null) n.extras.putCharSequence(Notification.EXTRA_BIG_TEXT, big)
        return StatusBarNotification(pkg, pkg, id, null, Process.myUid(), Process.myPid(), n,
            Process.myUserHandle(), null, 1234L)
    }

    @Test fun offByDefault() {
        val component = ComponentName(context, NotificationCatcher::class.java)
        val pm = context.packageManager
        fun enabled() = pm.getComponentEnabledSetting(component) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        assertFalse(pm.getServiceInfo(component, PackageManager.MATCH_DISABLED_COMPONENTS).enabled)
        try {
            config.saveRule(rule.copy(enabled = false))
            assertFalse(enabled())
            config.saveRule(rule)
            assertTrue(enabled())
            config.deleteRule(rule.id)
            assertFalse(enabled())
            config.replaceAll(Config(listOf(SampleConfig.open.copy(id = "d")), listOf(rule)))
            assertTrue(enabled())
            config.saveRule(rule.copy(enabled = false))
            assertFalse(enabled())
        } finally {
            NotificationCatcher.sync(context, emptyList())
        }
    }

    @Test fun onlyAppsNamedInRules() {
        assertFalse(intake.accept(post(pkg = "com.example.other")))
        assertTrue(store.unevaluated().isEmpty())
        assertTrue(intake.accept(post(big = "  Long sample\n ")))
        val message = store.unevaluated().single()
        assertEquals(Source.NOTIFICATION, message.source)
        assertEquals(chosen, message.app)
        assertEquals("Heading", message.title)
        assertTrue(message.body == "  Long sample\n ")
        assertTrue(ConfigCheck.rule(rule.copy(condition = Condition.Group(Condition.Mode.ANY,
            listOf(rule.condition, Condition.Body(TextOp.CONTAINS, "a")))), setOf("d")).any { it.kind == ProblemKind.NO_APP })
    }

    @Test fun sameTextUpdateIsIgnored() {
        assertTrue(intake.accept(post()))
        assertFalse(intake.accept(post(title = "Other heading")))
        assertTrue(intake.accept(post(id = 2)))
        assertEquals(2, store.unevaluated().size)
    }

    @Test fun changedTextIsNew() {
        assertTrue(intake.accept(post()))
        assertTrue(intake.accept(post(text = "Sample two")))
        assertTrue(intake.accept(post()))
        intake.removed(post().key)
        assertTrue(intake.accept(post()))
        assertEquals(4, store.unevaluated().size)
    }

    @Test fun ignoresOngoingGroupSummariesAndOwn() {
        assertFalse(intake.accept(post(flags = Notification.FLAG_ONGOING_EVENT)))
        assertFalse(intake.accept(post(flags = Notification.FLAG_GROUP_SUMMARY)))
        val own = NotificationIntake(context, store) { listOf(rule.copy(condition = Condition.FromApp(context.packageName))) }
        assertFalse(own.accept(post(pkg = context.packageName)))
        assertTrue(store.unevaluated().isEmpty())
    }

    @Test fun emptyTextIsIgnored() {
        assertFalse(intake.accept(post("   ")))
        assertTrue(intake.accept(post(big = "")))
    }

    @Test fun sameTextCannotHideSms() {
        assertTrue(intake.accept(post()))
        assertTrue(store.acceptBroadcast(TestStorage.sms("Sample", 1234, sender = chosen)))
        assertEquals(setOf(Source.NOTIFICATION, Source.SMS), store.unevaluated().map { it.source }.toSet())
    }
}
