package io.github.t3st3st3r0n.smsrouter.ui

import android.app.job.JobScheduler
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.ParcelFileDescriptor
import android.text.method.PasswordTransformationMethod
import android.view.View
import android.view.WindowManager
import android.widget.*
import androidx.test.platform.app.InstrumentationRegistry
import io.github.t3st3st3r0n.smsrouter.App
import io.github.t3st3st3r0n.smsrouter.R
import io.github.t3st3st3r0n.smsrouter.core.*
import io.github.t3st3st3r0n.smsrouter.data.*
import io.github.t3st3st3r0n.smsrouter.send.*
import io.github.t3st3st3r0n.smsrouter.health.Health
import io.github.t3st3st3r0n.smsrouter.health.Trouble
import java.io.File
import java.util.Locale
import java.util.concurrent.FutureTask
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.Assert.*

class ScreensTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val app = inst.targetContext.applicationContext as App
    private val d = Presets.webhook("https://example.invalid/invented-path").copy(id = "sample", name = "Parcel updates")
    private val group = Condition.Group(Condition.Mode.ALL, listOf(Condition.Body(TextOp.CONTAINS, "parcel"),
        Condition.Sender(TextOp.CONTAINS, "1555")))
    private val rule = Rule("r", "Delivery notices", true, Source.SMS, group, listOf(d.id))
    private lateinit var screen: Screen

    private var fresh = false

    @Before fun arrange() {
        // Only a freshly installed instrumentation target may supply public screenshots.
        check(app.config.load() == Config(emptyList(), emptyList()) && app.config.lostDestinationIds().isEmpty())
        check(app.messages.log(1).isEmpty() && app.messages.unevaluated().isEmpty())
        check(app.messages.counts() == Counts(0, 0, null, null, null))
        fresh = true
        for (permission in listOf("READ_SMS", "RECEIVE_SMS")) {
            val fd = inst.uiAutomation.executeShellCommand("pm grant ${app.packageName} android.permission.$permission")
            ParcelFileDescriptor.AutoCloseInputStream(fd).use { it.readBytes() }
        }
        assertTrue(app.config.load().destinations.isEmpty())
        Screen.overrideConfig = Configuration().apply { setLocale(Locale.ENGLISH) }
    }

    @After fun reset() {
        if (!fresh) return
        close()
        Screen.overrideConfig = null
        app.getSystemService(JobScheduler::class.java)!!.cancelAll()
        app.db.transaction { db ->
            for (table in listOf("deliveries", "messages", "seen", "log", "latest", "destinations", "rules")) {
                db.delete(table, null, null)
            }
        }
        app.getSharedPreferences("settings", 0).edit().clear().commit()
    }

    private fun <T> ui(block: () -> T): T {
        val task = FutureTask<T> { block() }
        inst.runOnMainSync(task)
        return task.get()
    }

    private fun close() {
        if (::screen.isInitialized) ui { if (!screen.isFinishing) screen.finish() }
        inst.waitForIdleSync()
    }

    private fun await(condition: () -> Boolean) {
        repeat(200) {
            if (condition()) return
            Thread.sleep(50)
        }
        fail("Screen did not reach expected state")
    }

    private fun open(type: Class<out Screen>, id: String? = null) {
        close()
        val intent = Intent(app, type).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("id", id)
        screen = inst.startActivitySync(intent) as Screen
        await { ui { screen.ready && screen.page.width > 0 && !screen.page.isLayoutRequested } }
        inst.waitForIdleSync()
    }

    private fun view(tag: String) = requireNotNull(screen.page.findViewWithTag<View>(tag)) { "Missing $tag" }
    private fun click(tag: String) = ui { assertTrue(view(tag).performClick()) }
    private fun type(tag: String, text: String) = ui { (view(tag) as EditText).setText(text) }
    private fun text(tag: String) = ui { (view(tag) as TextView).text.toString() }
    private fun dialog() = ui { screen.confirmation?.findViewById<TextView>(android.R.id.message)?.text?.toString() }
    private fun accept() = ui { screen.confirmation!!.getButton(-1).performClick() }

    private fun seed(target: Destination = d) = app.config.replaceAll(Config(listOf(target), listOf(rule)))
    private fun delivery(failed: Boolean = false) {
        val m = TestStorage.sms("Your parcel is ready", System.currentTimeMillis())
        app.messages.acceptBroadcast(m)
        app.messages.finishEvaluation(m.id, listOf(RuleResult(rule, Outcome.MATCHED, emptyList())))
        val id = app.messages.due(System.currentTimeMillis()).single().id
        if (failed) app.messages.markFailed(id, "400")
    }

    @Test fun createDestinationAndRuleThenHomeShowsWorking() {
        open(DestinationEditActivity::class.java)
        type("name", d.name)
        type("url", d.url)
        click("save")
        await { app.config.load().destinations.size == 1 }
        open(RuleEditActivity::class.java)
        type("name", rule.name)
        click("target0")
        click("save")
        await { app.config.rules().size == 1 }
        assertEquals(Condition.Mode.ALL, (app.config.rules().single().condition as Condition.Group).mode)
        open(HomeActivity::class.java)
        assertEquals(screen.getString(R.string.working), text("status"))
    }

    @Test fun brokenRegexCannotBeSaved() {
        seed()
        open(GroupActivity::class.java, rule.id)
        click("addBody")
        ui { (view("op2") as Spinner).setSelection(TextOp.REGEX.ordinal) }
        type("value2", "[")
        click("save")
        await { text("error") == screen.getString(R.string.bad_regex) }
        assertFalse(screen.isFinishing)
        assertEquals(rule, app.config.rules().single())
    }

    @Test fun plainHttpShowsWarning() {
        open(DestinationEditActivity::class.java)
        type("name", d.name)
        type("url", "http://example.invalid/test")
        click("save")
        await { dialog() == screen.getString(R.string.http_warning) }
        assertTrue(app.config.load().destinations.isEmpty())
        accept()
        await { app.config.load().destinations.size == 1 }
    }

    @Test fun testButtonShowsRealStatusAndAnswer() {
        TinyServer().use { server ->
            val response = server.serve { assertTrue(it.answer(202, text = "Sample accepted").contains("SMS Router test message")) }
            open(DestinationEditActivity::class.java)
            type("name", d.name)
            type("url", server.url)
            click("test")
            await { dialog() != null }
            accept()
            response.verify()
            await { "202" in text("answer") && "Sample accepted" in text("answer") }
            assertTrue(app.config.load().destinations.isEmpty())
        }
    }

    @Test fun savedAddressIsMaskedUntilRevealed() {
        seed()
        open(DestinationEditActivity::class.java, d.id)
        assertTrue(ui { (view("url") as EditText).transformationMethod is PasswordTransformationMethod })
        click("reveal")
        assertTrue(ui { (view("url") as EditText).transformationMethod == null })
        assertTrue(text("url") == d.url)
        assertTrue(screen.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
    }

    @Test fun ruleTestShowsDecidingCondition() {
        seed()
        delivery(true)
        open(RuleTestActivity::class.java, rule.id)
        type("body", "Invented note")
        click("evaluate")
        await { screen.getString(R.string.not_checked) in text("trace") && screen.getString(R.string.no_match) in text("trace") }
        click("past0")
        click("evaluate")
        await { screen.getString(R.string.matched) in text("trace") && screen.getString(R.string.not_checked) !in text("trace") }
    }

    @Test fun failedDeliveryCanBeSentAgain() {
        TinyServer().use { server ->
            seed(d.copy(url = server.url))
            delivery(true)
            val response = server.serve { it.answer() }
            open(LogActivity::class.java)
            click("retry0")
            response.verify()
            await { app.messages.counts().let { it.failed == 0 && it.waiting == 0 && it.lastSentAt != null } }
        }
    }

    @Test fun deletingDestinationWithWaitingMessagesAsksFirst() {
        seed()
        delivery()
        open(DestinationEditActivity::class.java, d.id)
        click("delete")
        await { dialog() == screen.getString(R.string.confirm_delete_destination, 1) }
        assertEquals(1, app.messages.counts().waiting)
        assertEquals(1, app.config.load().destinations.size)
    }

    @Test fun discardNeedsConfirmationAndKeepsOtherFailures() {
        seed()
        delivery(true)
        val second = TestStorage.sms("Another invented parcel", System.currentTimeMillis())
        app.messages.acceptBroadcast(second)
        app.messages.finishEvaluation(second.id, listOf(RuleResult(rule, Outcome.MATCHED, emptyList())))
        app.messages.markFailed(app.messages.due(System.currentTimeMillis()).single().id, "400")
        open(LogActivity::class.java)
        click("discard0")
        await { dialog() != null }
        assertEquals(2, app.messages.counts().failed)
        accept()
        await { app.messages.counts().failed == 1 }
        assertEquals(1, app.messages.recentSms().size)
    }

    @Test fun acknowledgeDamagePreservesRecoveryGuard() {
        val at = System.currentTimeMillis()
        Settings.databaseDamagedAt = at
        open(SettingsActivity::class.java)
        click("acknowledge")
        await { Trouble.DATABASE_DAMAGE !in Health.check(app, at).troubles }
        assertEquals(at, Settings.databaseDamagedAt)
        Settings.databaseDamagedAt = at + 1
        assertTrue(Trouble.DATABASE_DAMAGE in Health.check(app, at + 1).troubles)
    }

    @Test fun rulesOfADeletedDestinationCanBeRepairedOneByOne() {
        app.config.replaceAll(Config(listOf(d), listOf(rule.copy(destinationIds = listOf("gone")),
            rule.copy(id = "r2", destinationIds = listOf("gone")))))
        open(RuleEditActivity::class.java, rule.id)
        click("target0")
        click("save")
        await { app.config.rules().first { it.id == rule.id }.destinationIds == listOf(d.id) }
    }

    @Test fun missingDestinationsCanBeRestoredOneByOne() {
        app.config.replaceAll(Config(emptyList(), listOf(rule.copy(destinationIds = listOf("gone1")),
            rule.copy(id = "r2", destinationIds = listOf("gone2")))))
        open(DestinationEditActivity::class.java, "gone1")
        type("name", d.name)
        type("url", d.url)
        click("save")
        await { app.config.load().destinations.map { it.id } == listOf("gone1") }
    }

    @Test fun editingARuleKeepsItsLockedDestination() {
        seed()
        app.db.transaction { it.execSQL("UPDATE destinations SET sealed = x'00'") }
        assertEquals(listOf(d.id), app.config.lostDestinationIds())
        open(RuleEditActivity::class.java, rule.id)
        type("name", "Renamed")
        click("save")
        await { app.config.rules().single().name == "Renamed" }
        assertEquals(listOf(d.id), app.config.rules().single().destinationIds)
    }

    @Test fun rotationKeepsTypedText() {
        open(DestinationEditActivity::class.java)
        type("name", "Typed name")
        try {
            inst.uiAutomation.setRotation(android.app.UiAutomation.ROTATION_FREEZE_90)
            await { ui { screen.isDestroyed || screen.window.decorView.let { it.width > it.height } } }
            assertFalse("the editor was recreated and lost its text", ui { screen.isDestroyed })
            assertEquals("Typed name", text("name"))
        } finally {
            inst.uiAutomation.setRotation(android.app.UiAutomation.ROTATION_FREEZE_0)
            inst.waitForIdleSync()
            inst.uiAutomation.setRotation(android.app.UiAutomation.ROTATION_UNFREEZE)
        }
    }

    /** "Contains nothing" matches every message, which nobody means. */
    @Test fun blankConditionCannotBeSaved() {
        seed()
        for (tag in listOf("addBody", "addSender")) {
            open(GroupActivity::class.java, rule.id)
            click(tag)
            click("save")
            await { ui { screen.isFinishing } || text("error").isNotEmpty() }
            assertFalse(tag, ui { screen.isFinishing })
        }
    }

    @Test fun failedDeliveryShowsWhoSentIt() {
        seed()
        delivery(true)
        open(LogActivity::class.java)
        val card = ui { view("retry0").parent as LinearLayout }
        val texts = ui { (0 until card.childCount).mapNotNull { (card.getChildAt(it) as? TextView)?.text?.toString() } }
        assertTrue("the user cannot tell which SMS failed", texts.any { "+15550100" in it })
    }

    /** Where the text direction changes, one offset has two positions. The number starts at the left one. */
    private fun plusIsLeft(layout: android.text.Layout): Boolean {
        val plus = layout.text.indexOf('+')
        return minOf(layout.getPrimaryHorizontal(plus), layout.getSecondaryHorizontal(plus)) < layout.getPrimaryHorizontal(plus + 4)
    }

    @Test fun phoneNumberIsNotReversedInPersian() {
        seed()
        delivery(true)
        Screen.overrideConfig = Configuration().apply { setLocale(Locale("fa")) }
        open(LogActivity::class.java)
        val found = ArrayList<View>()
        ui {
            screen.page.findViewsWithText(found, "+15550100", View.FIND_VIEWS_WITH_TEXT)
            assertEquals("the failure and its log line", 2, found.size)
            for (view in found.map { it as TextView }) assertTrue(plusIsLeft(view.layout))
            // The same number without protection, to prove that the measurement can fail.
            val raw = "+15550100"
            val paint = (found[0] as TextView).paint
            assertFalse(plusIsLeft(android.text.StaticLayout.Builder.obtain(raw, 0, raw.length, paint, 1000)
                .setTextDirection(android.text.TextDirectionHeuristics.RTL).build()))
        }
    }

    @Test fun everyStringExistsInPersian() {
        val names = R.string::class.java.fields.filter { it.type == Int::class.javaPrimitiveType }
        val fa = app.createConfigurationContext(Configuration().apply { setLocale(Locale("fa")) })
        assertTrue(names.isNotEmpty())
        for (name in names) assertTrue(name.name, fa.getString(name.getInt(null)).isNotBlank())
    }

    @Test fun layoutIsRightToLeftInPersian() {
        seed()
        delivery(true)
        val output = File(requireNotNull(InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")), "screens")
        output.mkdirs()
        val screens = listOf(HomeActivity::class.java, RulesActivity::class.java, RuleEditActivity::class.java,
            GroupActivity::class.java, RuleTestActivity::class.java, DestinationsActivity::class.java,
            DestinationEditActivity::class.java, LogActivity::class.java, SettingsActivity::class.java)
        for (language in listOf("en", "fa")) for (mode in listOf("light", "dark")) {
            Screen.overrideConfig = Configuration().apply {
                setLocale(Locale(language))
                uiMode = if (mode == "dark") Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
            }
            for (type in screens) {
                open(type, if (type == DestinationEditActivity::class.java) d.id else rule.id)
                val image = ui {
                    val page = screen.page
                    assertEquals(if (language == "fa") View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR, page.layoutDirection)
                    val bitmap = Bitmap.createBitmap(page.width, page.height, Bitmap.Config.ARGB_8888)
                    page.draw(Canvas(bitmap))
                    bitmap
                }
                val path = File(output, "$language-$mode-${type.simpleName}.png")
                path.outputStream().use { assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                image.recycle()
            }
        }
    }
}
