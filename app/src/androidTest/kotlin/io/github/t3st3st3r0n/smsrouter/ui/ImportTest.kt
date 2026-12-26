package io.github.t3st3st3r0n.smsrouter.ui

import android.app.Activity
import android.app.Instrumentation
import android.content.ContentValues
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.text.method.PasswordTransformationMethod
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.TextView
import io.github.t3st3st3r0n.smsrouter.R
import io.github.t3st3st3r0n.smsrouter.core.*
import io.github.t3st3st3r0n.smsrouter.data.Settings
import org.junit.Assert.*
import org.junit.Test

class ImportTest : ScreenFixture() {
    private val target = d.copy(preset = "telegram", url = "http://login:sample@real.invalid:8888/private",
        auth = Auth.Bearer("invented-token"), headers = listOf("X-Sample" to "invented-header"),
        proxy = Proxy(ProxyType.HTTP, "proxy.invalid", 8080, "sample", "invented-pass"))
    private val incoming = Config(listOf(target), listOf(rule.copy(enabled = false,
        condition = Condition.Body(TextOp.CONTAINS, "before\u202eafter"), textTemplate = "Hi\u200b{{body}}")))

    private fun review(config: Config = incoming) {
        close()
        val link = SetupLink.encode(config, SetupLink.WEB_PAGE).replace(SetupLink.WEB_PAGE + "#", "smsrouter://setup/")
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(link)).setPackage(app.packageName)
            .addCategory(Intent.CATEGORY_BROWSABLE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        assertEquals(ImportActivity::class.java.name, intent.resolveActivity(app.packageManager)?.className)
        launch(intent)
    }

    private fun contents(): String = ui {
        fun read(v: View): String = when (v) {
            is TextView -> v.text.toString()
            is ViewGroup -> (0 until v.childCount).joinToString("\n") { read(v.getChildAt(it)) }
            else -> ""
        }
        read(screen.page)
    }

    @Test fun linkShowsRulesAndHostBeforeSaving() {
        review()
        assertNull(screen.intent.data)
        assertTrue(screen.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
        val shown = contents()
        for (part in listOf("real.invalid:8888", "proxy.invalid", rule.name, "before", "U+202E", "U+200B",
            "{{body}}", screen.getString(R.string.http_warning), screen.getString(R.string.disabled),
            screen.getString(R.string.skip))) assertTrue(part, part in shown)
        for (part in listOf("login", "private", "invented-", "\u202e", "\u200b")) assertFalse(part in shown)
        assertTrue(app.config.load().destinations.isEmpty())
    }

    @Test fun cancelSavesNothing() {
        review(Config(listOf(d), listOf(rule)))
        click("cancel")
        await { ui { screen.isFinishing } }
        assertEquals(Config(emptyList(), emptyList()), app.config.load())
        assertEquals(0L, Settings.forwardingSince)
    }

    @Test fun importKeepsExistingRules() {
        seed()
        review()
        click("import")
        await { ui { screen.isFinishing } }
        val config = app.config.load()
        assertEquals(2, config.rules.size)
        assertEquals(rule, config.rules.first())
        assertEquals(d, config.destinations.first())
        assertNotEquals(d.id, config.destinations.last().id)
        assertNotEquals(rule.id, config.rules.last().id)
        assertEquals(listOf(config.destinations.last().id), config.rules.last().destinationIds)
        assertFalse(config.rules.last().enabled)
    }

    @Test fun oldBrokenRulesAndUnreadableDestinationsRemainUntouched() {
        seed()
        app.config.saveRule(rule.copy(id = "missing", destinationIds = listOf("deleted")))
        app.db.transaction { it.execSQL("UPDATE destinations SET sealed = x'00'") }
        val before = app.config.rules()
        review(Config(listOf(d), listOf(rule)))
        click("import")
        await { ui { screen.isFinishing } }
        assertEquals(listOf(d.id), app.config.lostDestinationIds())
        assertEquals(before, app.config.rules().take(2))
        assertEquals(3, app.config.rules().size)
    }

    @Test fun limitsIncludeLockedDestinationsEvenWhenAddedDuringReview() {
        review()
        app.config.replaceAll(Config((1..50).map { d.copy(id = it.toString()) }, emptyList()))
        app.db.transaction { it.execSQL("UPDATE destinations SET sealed = x'00' WHERE id = '1'") }
        click("import")
        await { text("error") == screen.getString(R.string.link_large) }
        assertEquals(49, app.config.load().destinations.size)
        assertTrue(app.config.rules().isEmpty())
    }

    @Test fun importWarnsWhenEverythingIsForwardedOrCodesAreIncluded() {
        val never = Condition.Group(Condition.Mode.ANY, emptyList())
        val all = listOf(Condition.Group(Condition.Mode.ALL, emptyList()), Condition.Group(Condition.Mode.NONE, emptyList()),
            Condition.Body(TextOp.CONTAINS, ""), Condition.Sender(TextOp.REGEX, ""), Condition.TimeOfDay(4, 4),
            Condition.Group(Condition.Mode.NONE, listOf(never, Condition.Weekdays(emptySet()))),
            Condition.Group(Condition.Mode.ANY, listOf(group, Condition.Body(TextOp.REGEX, ""))))
        val rules = (all + never + group).mapIndexed { i, c -> rule.copy(id = i.toString(), condition = c, skipCodes = i != 0) }
        review(Config(listOf(d), rules))
        val shown = contents()
        assertEquals(all.size, shown.split(screen.getString(R.string.matches_everything)).size - 1)
        assertEquals(1, shown.split(screen.getString(R.string.includes_codes)).size - 1)
    }

    @Test fun pastedLinkStaysMaskedAndIncompleteDestinationNeedsSecrets() {
        open(ImportActivity::class.java)
        ui {
            val input = view("link") as EditText
            assertFalse(input.isSaveEnabled)
            assertTrue(input.transformationMethod is PasswordTransformationMethod)
        }
        type("link", SetupLink.encode(incoming, SetupLink.WEB_PAGE, false))
        click("preview")
        await { ui { screen.ready && screen.window.decorView.findViewWithTag<View>("import") != null } }
        assertTrue(screen.getString(R.string.needs_secrets) in contents())
        click("import")
        await { ui { screen.isFinishing } }
        val id = app.config.load().incompleteIds.single()
        open(DestinationEditActivity::class.java, id)
        assertEquals("", text("url"))
        click("save")
        assertEquals(setOf(id), app.config.load().incompleteIds)
    }

    @Test fun exportWithoutSecretsByDefault() {
        seed(target)
        val file = SetupFile.export(app.config)
        assertTrue(file.startsWith(SetupLink.WEB_PAGE + "#v1."))
        val config = SetupFile.read(file.byteInputStream())
        assertEquals(setOf(d.id), config.incompleteIds)
        assertEquals("http://real.invalid:8888", config.destinations.single().url)
        assertEquals(Auth.Bearer(""), config.destinations.single().auth)
        assertEquals(listOf(rule), config.rules)
        assertEquals(target, SetupLink.decode(SetupFile.export(app.config, true)).destinations.single())
        open(SettingsActivity::class.java)
        click("exportOptions")
        click("exportSecrets")
        assertEquals(screen.getString(R.string.export_warning), dialog())
    }

    @Test fun systemDocumentPickersRoundTripTheDefaultExport() {
        seed(target)
        // Android 10+ allows an app to create its own private pending download without storage permissions.
        val resolver = app.contentResolver
        val uri = if (Build.VERSION.SDK_INT >= 29) {
            requireNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "sample-setup.txt")
                put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }))
        } else null
        fun pick(action: String, key: String) {
            val filter = IntentFilter(action).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                addDataType("text/plain")
            }
            val result = if (uri == null) Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
                else Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(uri))
            val monitor = inst.addMonitor(filter, result, true)
            try {
                click(key)
                await { monitor.hits == 1 }
                inst.waitForIdleSync()
            } finally { inst.removeMonitor(monitor) }
        }
        try {
            open(SettingsActivity::class.java)
            click("exportOptions")
            pick(Intent.ACTION_CREATE_DOCUMENT, "export")
            if (uri != null) {
                await {
                    runCatching { resolver.openInputStream(uri)!!.use(SetupFile::read).incompleteIds == setOf(d.id) }
                        .getOrDefault(false)
                }
            }
            open(ImportActivity::class.java)
            pick(Intent.ACTION_OPEN_DOCUMENT, "file")
            if (uri != null) {
                await { screen.getString(R.string.needs_secrets) in contents() }
                click("cancel")
            }
            assertEquals(listOf(target), app.config.load().destinations)
        } finally {
            if (uri != null) resolver.delete(uri, null, null)
        }
    }

    @Test fun oversizedFileStopsReadingAndEachReasonHasItsOwnMessage() {
        try {
            SetupFile.read("x".repeat(65537).byteInputStream())
            fail()
        } catch (e: SetupLinkException) {
            assertEquals(Reason.TOO_LARGE, e.reason)
        }
        val messages = Reason.entries.map { app.getString(it.description()) }
        assertTrue(messages.all { it.isNotBlank() })
        assertEquals(Reason.entries.size, messages.distinct().size)
    }

    @Test fun hostileLinkCannotSaveOrQuoteItsContents() {
        open(ImportActivity::class.java)
        type("link", "smsrouter://setup/v2.invented-secret")
        click("preview")
        await { text("error") == screen.getString(R.string.link_newer) }
        assertNull(ui { screen.window.decorView.findViewWithTag<View>("import") })
        assertTrue(app.config.rules().isEmpty())
    }
}
