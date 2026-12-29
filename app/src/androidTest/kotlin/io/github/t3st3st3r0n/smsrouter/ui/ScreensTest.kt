package io.github.t3st3st3r0n.smsrouter.ui

import android.app.job.JobScheduler
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.ParcelFileDescriptor
import android.text.method.PasswordTransformationMethod
import android.view.View
import android.view.ViewGroup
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

abstract class ScreenFixture {
    protected val inst = InstrumentationRegistry.getInstrumentation()
    protected val app = inst.targetContext.applicationContext as App
    protected val d = Presets.webhook("https://example.invalid/invented-path").copy(id = "sample", name = "Parcel updates")
    protected val group = Condition.Group(Condition.Mode.ALL, listOf(Condition.Body(TextOp.CONTAINS, "parcel"),
        Condition.Sender(TextOp.CONTAINS, "1555")))
    protected val rule = Rule("r", "Delivery notices", true, Source.SMS, group, listOf(d.id))
    protected lateinit var screen: Screen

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
        // An import from a link leaves Home open.
        ui {
            val monitor = androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
            for (stage in androidx.test.runner.lifecycle.Stage.entries) {
                monitor.getActivitiesInStage(stage).toList().forEach { if (!it.isFinishing) it.finish() }
            }
        }
        inst.waitForIdleSync()
        Screen.overrideConfig = null
        app.getSystemService(JobScheduler::class.java)!!.cancelAll()
        app.db.transaction { db ->
            for (table in listOf("deliveries", "messages", "seen", "log", "latest", "destinations", "rules")) {
                db.delete(table, null, null)
            }
        }
        app.getSharedPreferences("settings", 0).edit().clear().commit()
    }

    protected fun <T> ui(block: () -> T): T {
        val task = FutureTask<T> { block() }
        inst.runOnMainSync(task)
        return task.get()
    }

    protected fun close() {
        if (::screen.isInitialized) ui { if (!screen.isFinishing) screen.finish() }
        inst.waitForIdleSync()
    }

    protected fun await(condition: () -> Boolean) {
        repeat(200) {
            if (condition()) return
            Thread.sleep(50)
        }
        fail("Screen did not reach expected state")
    }

    protected fun open(type: Class<out Screen>, id: String? = null) {
        close()
        val intent = Intent(app, type).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("id", id)
        if (type == ImportActivity::class.java && id == rule.id) {
            val sample = Config(listOf(d.copy(url = "http://example.invalid/invented-path")),
                listOf(rule.copy(skipCodes = false)))
            intent.action = Intent.ACTION_VIEW
            intent.data = android.net.Uri.parse(SetupLink.encode(sample, SetupLink.WEB_PAGE)
                .replace(SetupLink.WEB_PAGE + "#", "smsrouter://setup/"))
        }
        launch(intent)
    }

    protected fun launch(intent: Intent) {
        screen = inst.startActivitySync(intent) as Screen
        await { ui { screen.ready && screen.page.width > 0 && !screen.page.isLayoutRequested } }
        inst.waitForIdleSync()
    }

    protected fun view(tag: String) = requireNotNull(screen.window.decorView.findViewWithTag<View>(tag)) { "Missing $tag" }
    protected fun click(tag: String) = ui { assertTrue(view(tag).performClick()) }
    protected fun type(tag: String, text: String) = ui { (view(tag) as EditText).setText(text) }
    protected fun text(tag: String) = ui { (view(tag) as TextView).text.toString() }
    protected fun dialog() = ui { screen.confirmation?.findViewById<TextView>(android.R.id.message)?.text?.toString() }
    protected fun accept() = ui { screen.confirmation!!.getButton(-1).performClick() }

    protected fun seed(target: Destination = d) = app.config.replaceAll(Config(listOf(target), listOf(rule)))
}

class ScreensTest : ScreenFixture() {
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

    @Test fun addDestinationReturnsToTheSameUnsavedRule() {
        open(RuleEditActivity::class.java)
        type("name", rule.name)
        click("advanced")
        type("text", "Parcel {{sender}}")
        ui {
            val stop = view("stop") as CompoundButton
            stop.performClick()
            assertTrue(stop.isChecked)
        }
        val editor = screen
        fun destination(save: Boolean) {
            val monitor = inst.addMonitor(DestinationEditActivity::class.java.name, null, false)
            try {
                click("addDestination")
                screen = requireNotNull(inst.waitForMonitorWithTimeout(monitor, 10000)) as Screen
                await { ui { screen.ready && screen.hasWindowFocus() } }
                if (save) {
                    type("name", d.name)
                    type("url", d.url)
                    click("save")
                } else click("back")
                await { ui { editor.hasWindowFocus() } }
            } finally {
                inst.removeMonitor(monitor)
                screen = editor
            }
            assertEquals(rule.name, text("name"))
            assertTrue(ui { view("text").isShown })
            assertEquals("Parcel {{sender}}", text("text"))
            assertTrue(app.config.rules().isEmpty())
        }
        destination(false)
        assertTrue(app.config.load().destinations.isEmpty())
        destination(true)
        assertTrue(ui { (view("target0") as CompoundButton).isChecked })
        assertEquals(d.name, text("target0"))
        click("save")
        await { app.config.rules().isNotEmpty() }
        val saved = app.config.load()
        assertTrue(saved.rules.single().stopAfterMatch)
        assertEquals(listOf(saved.destinations.single().id), saved.rules.single().destinationIds)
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

    @Test fun retryNowSendsAWaitingDeliveryBeforeItsDeadline() {
        TinyServer().use { server ->
            seed(d.copy(url = server.url))
            delivery()
            val id = app.messages.due(System.currentTimeMillis()).single().id
            app.messages.markRetry(id, System.currentTimeMillis() + 300000, "503")
            val response = server.serve { assertTrue("Your parcel is ready" in it.answer()) }
            open(LogActivity::class.java)
            click("retryWaiting0")
            response.verify()
            await { app.messages.counts().lastSentAt != null && ui {
                screen.ready && screen.window.decorView.findViewWithTag<View>("retryWaiting0") == null
            } }
            click("attempts0")
            assertNull(ui { screen.window.decorView.findViewWithTag<View>("retryWaiting0") })
        }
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

    @Test fun aFailureAndItsHistoryShareOneRowUntilExpanded() {
        seed()
        delivery(true)
        open(LogActivity::class.java)
        fun count() = ui {
            val senders = ArrayList<View>()
            screen.page.findViewsWithText(senders, "+15550100", View.FIND_VIEWS_WITH_TEXT)
            senders.size
        }
        assertEquals(1, count())
        click("history0")
        assertEquals(2, count())
        click("history0")
        assertEquals(1, count())
        assertTrue(ui { view("retry0").isShown && view("discard0").isShown })
    }

    private fun shown(view: View = screen.window.decorView): List<TextView> = when {
        view.visibility != View.VISIBLE -> emptyList()
        view is TextView -> listOf(view)
        view is ViewGroup -> (0 until view.childCount).flatMap { shown(view.getChildAt(it)) }
        else -> emptyList()
    }

    private fun texts() = ui { shown().map { it.text.toString() } }

    /** Beside a Persian zero, which is a dot, a middle dot reads as one more zero: 400 becomes 4000. */
    @Test fun noDotsBesidePersianNumbersAndNoLatinCommas() {
        twoBranches()
        delivery(true)
        Screen.overrideConfig = Configuration().apply { setLocale(Locale("fa")) }
        for (type in listOf(HomeActivity::class.java, DestinationsActivity::class.java, LogActivity::class.java,
            RulesActivity::class.java)) {
            open(type)
            if (type == LogActivity::class.java) click("history0")
            for (text in texts()) {
                assertFalse("${type.simpleName}: $text", "\u00b7" in text)
                assertFalse("${type.simpleName}: $text", ", " in text)
            }
        }
        open(HomeActivity::class.java)
        assertTrue(text("detail-sample"), "پاسخ سرور ۴۰۰" in text("detail-sample"))
    }

    @Test fun aDeliveredMessageIsNotAlsoShownAsWaiting() {
        seed()
        delivery()
        val id = app.messages.due(System.currentTimeMillis()).single().id
        app.messages.markRetry(id, System.currentTimeMillis(), "OFFLINE")
        app.messages.markSent(id, "200")
        for (type in listOf(HomeActivity::class.java, LogActivity::class.java)) {
            open(type)
            assertEquals(type.simpleName, 1, texts().count { "+15550100" in it })
            assertTrue(type.simpleName, texts().none { screen.getString(R.string.waiting) in it })
        }
        // The failed attempt is still there for who looks for it.
        click("attempts0")
        assertTrue(texts().any { screen.getString(R.string.waiting) in it })
    }

    @Test fun reviewOfADeletedDestinationOpensItsFailuresNotANewForm() {
        seed()
        delivery(true)
        val other = d.copy(id = "backup", name = "Backup")
        app.config.saveDestination(other)
        app.config.saveRule(rule.copy(destinationIds = listOf(other.id)))
        // Not through replaceAll, which keeps a destination that another test made unreadable.
        app.config.deleteDestination(d.id)
        open(HomeActivity::class.java)
        assertEquals("1 not delivered, server answered 400", text("detail-sample"))
        val home = screen
        val monitor = inst.addMonitor(LogActivity::class.java.name, null, false)
        try {
            click("review-sample")
            screen = requireNotNull(inst.waitForMonitorWithTimeout(monitor, 10000)) { "The log did not open" } as Screen
            await { ui { screen.ready } }
            assertTrue(ui { view("discard0").isShown })
        } finally {
            inst.removeMonitor(monitor)
            close()
            screen = home
        }
    }

    @Test fun homeShowsTheDayOfAnOlderMessage() {
        seed()
        delivery(true)
        val old = System.currentTimeMillis() - 3 * 86400000L
        app.db.transaction { it.execSQL("UPDATE log SET at = $old") }
        open(HomeActivity::class.java)
        val day = java.text.SimpleDateFormat("d MMM", Locale.ENGLISH).format(java.util.Date(old))
        assertTrue(texts().toString(), texts().any { it.startsWith(day) })
    }

    @Test fun anAdviceAboutTheBatteryIsNotCalledAProblem() {
        twoBranches()
        open(HomeActivity::class.java)
        val state = Health.check(app, System.currentTimeMillis())
        org.junit.Assume.assumeTrue(state.troubles.keys == setOf(Trouble.BATTERY_LIMITS))
        assertEquals(screen.getString(R.string.working), text("status"))
        assertTrue(screen.getString(R.string.problems) !in texts())
        assertTrue(ui { view("battery").isShown })
    }

    @Test fun theBottomBarReachesTheEdgeOfTheScreen() {
        org.junit.Assume.assumeTrue(android.os.Build.VERSION.SDK_INT >= 30)
        open(HomeActivity::class.java)
        ui {
            val root = screen.findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as ViewGroup
            root.dispatchApplyWindowInsets(android.view.WindowInsets.Builder()
                .setInsets(android.view.WindowInsets.Type.systemBars(), android.graphics.Insets.of(0, 60, 0, 90))
                .build())
            root.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(2340, View.MeasureSpec.EXACTLY))
            root.layout(0, 0, 1080, 2340)
            val bar = root.getChildAt(1)
            assertEquals("a strip in the color of the header stays below the bar", 2340, bar.bottom)
            val home = android.graphics.Rect()
            view("home").getDrawingRect(home)
            root.offsetDescendantRectToMyCoords(view("home"), home)
            assertTrue("the bar is under the system buttons", home.bottom <= 2340 - 90)
        }
    }

    @Test fun latinNamesStartOnTheRightInPersian() {
        seed()
        Screen.overrideConfig = Configuration().apply { setLocale(Locale("fa")) }
        open(RuleEditActivity::class.java, rule.id)
        for (tag in listOf("name", "target0")) ui {
            assertEquals(tag, View.TEXT_ALIGNMENT_VIEW_START, view(tag).textAlignment)
        }
    }

    @Test fun iconsAndChoicesKeepToTheRightInPersian() {
        seed()
        val wrong = ArrayList<String>()
        for (round in 1..2) for (mode in listOf("dark", "light")) {
            configure("en", mode, false)
            open(GroupActivity::class.java, rule.id)
            configure("fa", mode, false)
            open(GroupActivity::class.java, rule.id)
            fun check(state: String) {
                val back = view("back")
                val choice = view("mode") as Spinner
                val item = choice.selectedView
                val sides = "$round $mode $state: back ${back.paddingLeft} ${back.paddingRight}, choice " +
                    "${choice.paddingLeft} ${choice.paddingRight}, item ${item.left} ${item.right} of ${choice.width}, " +
                    "direction ${choice.layoutDirection}"
                if (back.paddingRight != 0 || choice.width - item.right > choice.width / 20) wrong += sides
            }
            ui {
                check("opened")
                val root = screen.findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
                root.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(2340, View.MeasureSpec.EXACTLY))
                root.layout(0, 0, 1080, 2340)
                check("resized")
            }
        }
        assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
    }

    @Test fun failedDeliveryShowsWhoSentIt() {
        seed()
        delivery(true)
        open(LogActivity::class.java)
        ui {
            val card = view("retry0").parent.parent as LinearLayout
            val senders = ArrayList<View>()
            card.findViewsWithText(senders, "+15550100", View.FIND_VIEWS_WITH_TEXT)
            assertEquals("the user cannot tell which SMS failed", 1, senders.size)
        }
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
        click("history0")
        inst.waitForIdleSync()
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

    private val screens = listOf(HomeActivity::class.java, RulesActivity::class.java, RuleEditActivity::class.java,
            GroupActivity::class.java, RuleTestActivity::class.java, DestinationsActivity::class.java,
            DestinationEditActivity::class.java, LogActivity::class.java, SettingsActivity::class.java,
            SetupActivity::class.java, ImportActivity::class.java)

    @Test fun firstStartOffersTheNextStep() {
        open(HomeActivity::class.java)
        assertEquals(screen.getString(R.string.add_destination), text("setup"))
        assertTrue(ui { view("setup").isShown && view("setup").isClickable })
        app.config.saveDestination(d)
        open(HomeActivity::class.java)
        assertEquals(screen.getString(R.string.add_rule), text("setup"))
    }

    private fun twoBranches() {
        val other = d.copy(id = "backup", name = "Backup")
        app.config.replaceAll(Config(listOf(other, d), listOf(rule.copy(destinationIds = listOf(other.id, d.id)))))
    }

    @Test fun failureOnlyMarksItsOwnBranch() {
        twoBranches()
        delivery(true)
        open(HomeActivity::class.java)
        assertEquals("Review", text("review-sample"))
        assertEquals("Test", text("test-backup"))
        assertTrue("400" in text("detail-sample"))
        assertFalse("400" in text("detail-backup"))
        ui {
            val first = view("branch-sample")
            val second = view("branch-backup")
            assertSame(first.parent, second.parent)
            assertSame(first.parent, view("route-rules").parent)
            assertTrue(first.top < second.top)
            assertSame(view("review-sample"), first.findViewWithTag<View>("review-sample"))
            assertSame(view("test-backup"), second.findViewWithTag<View>("test-backup"))
        }
    }

    @Test fun waitingAndLockedDestinationsTakePriorityOverIdleOnes() {
        val targets = (1..5).map { d.copy(id = "sample$it", name = "Sample $it") } + d
        app.config.replaceAll(Config(targets, listOf(rule)))
        delivery()
        val id = app.messages.due(System.currentTimeMillis()).single().id
        app.messages.markRetry(id, System.currentTimeMillis() + 300000, "OFFLINE")
        app.db.transaction { it.execSQL("UPDATE destinations SET sealed = x'00' WHERE id = 'sample5'") }
        open(HomeActivity::class.java)
        assertTrue(ui { view("review-sample5").isShown && view("allDestinations").isClickable })
        assertTrue("waiting" in text("detail-sample").lowercase())
        assertTrue(ui { view("branch-sample5").top < view("branch-sample").top })
        open(LogActivity::class.java)
        ui {
            assertTrue(view("retryWaiting0").isShown)
            assertNull(screen.window.decorView.findViewWithTag<View>("retry0"))
            assertNull(screen.window.decorView.findViewWithTag<View>("discard0"))
        }
    }

    @Test fun removingAConditionCountsAsAnUnsavedEdit() {
        seed()
        open(RuleEditActivity::class.java, rule.id)
        assertTrue("parcel" in text("condition0"))
        click("remove0")
        assertTrue("1555" in text("condition0"))
        click("back")
        assertNotNull(dialog())
        accept()
        await { ui { screen.isFinishing } }
        assertEquals(group, app.config.rules().single().condition)
    }

    @Test fun ruleSwitchPersistsBothWaysAndChecksBeforeEnabling() {
        seed()
        open(RulesActivity::class.java)
        fun checked() = ui { (view("switch0") as CompoundButton).isChecked }
        // The rule is stored before the screen is drawn again, so wait for the switch itself.
        fun drawn(on: Boolean) = ui { screen.ready &&
            (screen.page.findViewWithTag<View>("switch0") as? CompoundButton)?.isChecked == on }
        assertTrue(checked())
        click("switch0")
        await { !app.config.rules().single().enabled && drawn(false) }
        assertFalse(checked())
        click("switch0")
        await { app.config.rules().single().enabled && drawn(true) }
        assertTrue(checked())
        app.config.saveRule(rule.copy(enabled = false, destinationIds = listOf("gone")))
        open(RulesActivity::class.java)
        click("switch0")
        await { text("error") == screen.getString(R.string.missing_destination) }
        assertFalse(checked())
        assertFalse(app.config.rules().single().enabled)
    }

    @Test fun leavingEditedScreensAsksBeforeThrowingAwayText() {
        seed()
        for ((activity, tag) in listOf(RuleEditActivity::class.java to "name",
            DestinationEditActivity::class.java to "name", SettingsActivity::class.java to "days")) {
            open(activity, if (activity == RuleEditActivity::class.java) rule.id else d.id)
            type(tag, "42")
            click("back")
            assertNotNull(dialog())
            assertFalse(ui { screen.isFinishing })
            ui { screen.confirmation!!.getButton(-2).performClick() }
            inst.waitForIdleSync()
            assertEquals("42", text(tag))
            ui { screen.onBackPressed() }
            assertTrue(ui { screen.confirmation!!.isShowing })
            accept()
            await { ui { screen.isFinishing } }
        }
        assertEquals(rule, app.config.rules().single())
        assertEquals(d.name, app.config.load().destinations.single().name)
    }

    @Test fun switchingTabsLeavesOnlyHomeBehindTheCurrentTab() {
        checkTabNavigation(1)
    }

    @Test fun persianTabMotionMirrorsTheNavigationBar() {
        Screen.overrideConfig = Configuration().apply { setLocale(Locale("fa")) }
        checkTabNavigation(-1)
    }

    private fun checkTabNavigation(forward: Int) {
        open(HomeActivity::class.java)
        val home = screen
        assertEquals(0, ui { home.tabEnterOffset })
        try {
            for ((key, type, direction) in listOf(Triple("rules", RulesActivity::class.java, forward),
                Triple("destinations", DestinationsActivity::class.java, forward),
                Triple("log", LogActivity::class.java, forward),
                Triple("rules", RulesActivity::class.java, -forward),
                Triple("home", HomeActivity::class.java, -forward),
                Triple("log", LogActivity::class.java, forward))) {
                if (type == HomeActivity::class.java) {
                    click(key)
                    await { ui { home.ready && home.hasWindowFocus() } }
                    screen = home
                    assertEquals(direction, ui { home.tabEnterOffset.compareTo(0) })
                    continue
                }
                val monitor = inst.addMonitor(type.name, null, false)
                val previous = screen
                try {
                    click(key)
                    screen = requireNotNull(inst.waitForMonitorWithTimeout(monitor, 10000)) as Screen
                } finally {
                    inst.removeMonitor(monitor)
                }
                await { ui { screen.ready && screen.hasWindowFocus() } }
                assertTrue(ui { screen.intent.flags and Intent.FLAG_ACTIVITY_NO_ANIMATION != 0 })
                assertEquals(direction, ui { screen.tabEnterOffset.compareTo(0) })
                if (previous !== home) assertTrue(ui { previous.isFinishing || previous.isDestroyed })
            }
            ui { screen.onBackPressed() }
            await { ui { home.hasWindowFocus() } }
        } finally {
            close()
            screen = home
        }
    }

    private fun checkFit(view: View, width: Int) {
        if (view.visibility != View.VISIBLE) return
        val title = "${screen.javaClass.simpleName} ${view.javaClass.simpleName} ${view.tag}"
        assertTrue(title, view.left >= 0 && view.right <= width + 1)
        if (view.isClickable && view !is ScrollView) {
            val target = (48 * screen.resources.displayMetrics.density).toInt()
            assertTrue("$title ${view.width} x ${view.height}", view.width >= target && view.height >= target)
        }
        if (view is TextView && view !is EditText && view.text.isNotEmpty()) {
            val layout = requireNotNull(view.layout) { title }
            assertTrue(title, layout.height <= view.height - view.compoundPaddingTop - view.compoundPaddingBottom + 1)
            assertTrue(title, layout.getLineEnd(layout.lineCount - 1) == layout.text.length)
            for (line in 0 until layout.lineCount) {
                assertEquals(title, 0, layout.getEllipsisCount(line))
                assertTrue(title, layout.getLineMax(line) <= view.width - view.compoundPaddingLeft - view.compoundPaddingRight + 2)
            }
        }
        if (view is ViewGroup) for (i in 0 until view.childCount) checkFit(view.getChildAt(i), view.width)
    }

    private fun configure(language: String, mode: String, narrow: Boolean) {
        Screen.overrideConfig = Configuration().apply {
            setLocale(Locale(language))
            uiMode = if (mode == "dark") Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
            densityDpi = 420
            fontScale = if (narrow) 1.3f else 1f
            screenWidthDp = if (narrow) 320 else 411
        }
    }

    private fun capture(file: String, narrow: Boolean = false) {
        val output = File(requireNotNull(InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")), "screens")
        output.mkdirs()
        val image = ui {
            val root = screen.findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
            assertEquals(420, screen.resources.displayMetrics.densityDpi)
            val w = if (narrow) 840 else 1080
            val h = if (narrow) 1680 else 2340
            root.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
            root.layout(0, 0, w, h)
            assertEquals(w, root.width)
            if (narrow) {
                assertEquals(1.3f, screen.resources.configuration.fontScale, 0.001f)
                checkFit(root, w)
                if (screen is RuleEditActivity) {
                    for (key in listOf("test", "save")) {
                        val rect = android.graphics.Rect()
                        view(key).getDrawingRect(rect)
                        (root as ViewGroup).offsetDescendantRectToMyCoords(view(key), rect)
                        assertTrue(key, rect.bottom <= h && rect.top > h / 2)
                    }
                }
            }
            // Fields scroll to their text right before drawing.
            root.viewTreeObserver.dispatchOnPreDraw()
            val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { root.draw(Canvas(it)) }
            if (narrow && screen is RuleEditActivity) {
                val keyboard = 700
                // Simulate the IME inset on edge-to-edge windows and adjustResize on older releases.
                val resize = android.os.Build.VERSION.SDK_INT < 30
                if (!resize && android.os.Build.VERSION.SDK_INT >= 30) {
                    root.dispatchApplyWindowInsets(android.view.WindowInsets.Builder()
                        .setInsets(android.view.WindowInsets.Type.ime(), android.graphics.Insets.of(0, 0, 0, keyboard))
                        .build())
                }
                val height = if (resize) h - keyboard else h
                root.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
                root.layout(0, 0, w, height)
                for (key in listOf("test", "save")) {
                    val bounds = android.graphics.Rect()
                    view(key).getDrawingRect(bounds)
                    (root as ViewGroup).offsetDescendantRectToMyCoords(view(key), bounds)
                    assertTrue(key, bounds.top >= 0 && bounds.bottom <= h - keyboard)
                    assertTrue(key, bounds.height() >= 126)
                }
            }
            bitmap
        }
        File(output, "$file.png").outputStream().use { assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        image.recycle()
    }

    @Test fun narrowPhoneAtLargeFontFitsBothLanguages() {
        seed(d.copy(name = "Sample destination with a very long name 123456789012345678901234567890"))
        delivery(true)
        val now = System.currentTimeMillis()
        val waiting = TestStorage.sms("Parcel reminder", now, sender = "Sample Shop")
        app.messages.acceptBroadcast(waiting)
        app.messages.finishEvaluation(waiting.id, listOf(RuleResult(rule, Outcome.MATCHED, emptyList())))
        app.messages.markRetry(app.messages.due(now).single().id, now + 300000, "503")
        for (language in listOf("en", "fa")) for (mode in listOf("light", "dark")) {
            configure(language, mode, true)
            for (type in screens) {
                open(type, if (type == DestinationEditActivity::class.java) d.id else rule.id)
                capture("$language-$mode-320-${type.simpleName}", true)
                if (type == DestinationEditActivity::class.java || type == SettingsActivity::class.java) {
                    click("advanced")
                    if (type == DestinationEditActivity::class.java) {
                        for (tag in listOf("requestOptions", "credentials", "deliveryOptions", "proxyOptions")) click(tag)
                    }
                    capture("$language-$mode-320-expanded-${type.simpleName}", true)
                }
            }
        }
    }

    @Test fun captureUpdateResults() {
        val original = UpdateCheck.open
        try {
            for (language in listOf("en", "fa")) for (mode in listOf("light", "dark")) {
                for (small in listOf(false, true)) {
                    configure(language, mode, small)
                    val size = if (small) "320" else "Phone"
                    val prefix = "$language-$mode-$size-Update"
                    open(SettingsActivity::class.java)
                    for ((name, status, tag) in listOf(Triple("New", 200, "v9.10.0"), Triple("Current", 200, "v0.1.0"),
                        Triple("Empty", 404, ""), Triple("Error", 503, ""))) {
                        val latch = java.util.concurrent.CountDownLatch(1)
                        UpdateCheck.open = {
                            latch.await(8, java.util.concurrent.TimeUnit.SECONDS)
                            Reply(it, status, """{"tag_name":"$tag"}""")
                        }
                        click("updates")
                        try {
                            if (name == "New") capture(prefix + "Checking", small)
                        } finally {
                            latch.countDown()
                        }
                        await { ui { view("updates").isEnabled } }
                        val message = when (name) {
                            "New" -> R.string.update_newer
                            "Current" -> R.string.update_current
                            "Empty" -> R.string.update_empty
                            else -> R.string.update_unavailable
                        }
                        assertEquals(screen.getString(message, "\u20689.10.0\u2069"), text("updateStatus"))
                        assertEquals(name == "New", ui { view("release").isShown })
                        capture(prefix + name, small)
                    }
                }
            }
        } finally {
            UpdateCheck.open = original
        }
    }

    @Test fun capturePasteAndExport() {
        seed()
        for (language in listOf("en", "fa")) for (mode in listOf("light", "dark")) {
            for (small in listOf(false, true)) {
                configure(language, mode, small)
                val size = if (small) "320" else "Phone"
                open(ImportActivity::class.java)
                capture("$language-$mode-$size-Paste", small)
                open(SettingsActivity::class.java)
                click("exportOptions")
                capture("$language-$mode-$size-Export", small)
            }
        }
    }

    @Test fun captureSetupAndWorkingHome() {
        fun home(state: String) {
            for (language in listOf("en", "fa")) for (mode in listOf("light", "dark")) {
                configure(language, mode, false)
                open(HomeActivity::class.java)
                capture("$language-$mode-$state")
            }
        }
        home("FirstStart")
        twoBranches()
        val m = TestStorage.sms("Sample receipt", System.currentTimeMillis() - 120000)
        app.messages.acceptBroadcast(m)
        app.messages.finishEvaluation(m.id, listOf(RuleResult(app.config.rules().single(), Outcome.MATCHED, emptyList())))
        app.messages.due(System.currentTimeMillis()).forEach { app.messages.markSent(it.id, "200") }
        home("Working")
    }

    @Test fun layoutIsRightToLeftInPersian() {
        twoBranches()
        val now = System.currentTimeMillis()
        val skipped = TestStorage.sms("Invented code", now - 240000, sender = "Sample Shop")
        app.messages.acceptBroadcast(skipped)
        app.messages.finishEvaluation(skipped.id, listOf(RuleResult(rule, Outcome.SKIPPED_CODE, emptyList())))
        val delivered = TestStorage.sms("Sample receipt", now - 120000, sender = "+15550101")
        app.messages.acceptBroadcast(delivered)
        app.messages.finishEvaluation(delivered.id, listOf(RuleResult(rule.copy(destinationIds = listOf("backup")),
            Outcome.MATCHED, emptyList())))
        app.messages.markSent(app.messages.due(System.currentTimeMillis()).single().id, "200")
        delivery(true)
        val output = File(requireNotNull(InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")), "screens")
        output.mkdirs()
        for (language in listOf("en", "fa")) for (mode in listOf("light", "dark")) {
            configure(language, mode, false)
            for (type in screens) {
                open(type, if (type == DestinationEditActivity::class.java) d.id else rule.id)
                val image = ui {
                    val page = screen.page
                    // A small emulator may only have 320 physical pixels. Match the phone capture at 420 dpi.
                    if (screen is SetupActivity || screen is ImportActivity) {
                        page.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                        page.layout(0, 0, page.measuredWidth, page.measuredHeight)
                    }
                    assertEquals(if (language == "fa") View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR, page.layoutDirection)
                    val bitmap = Bitmap.createBitmap(page.width, page.height, Bitmap.Config.ARGB_8888)
                    page.draw(Canvas(bitmap))
                    bitmap
                }
                val path = File(output, "$language-$mode-${type.simpleName}.png")
                path.outputStream().use { assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                image.recycle()
                capture("$language-$mode-Phone-${type.simpleName}")
            }
        }
    }
}
