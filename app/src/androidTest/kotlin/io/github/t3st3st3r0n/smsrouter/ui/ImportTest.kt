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
import com.google.zxing.client.android.Intents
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

    @Test fun addMenuOffersScanPasteAndManualSetup() {
        for (page in listOf(HomeActivity::class.java, DestinationsActivity::class.java)) {
            open(page)
            click("add")
            ui {
                val list = screen.confirmation!!.listView
                val titles = listOf(R.string.scan_qr, R.string.paste_setup, R.string.manual_setup)
                assertEquals(titles.map { screen.getString(it) }, (0 until list.count).map { list.getItemAtPosition(it) })
                screen.confirmation!!.dismiss()
            }
        }
    }

    private fun scanResult(code: Int, result: Intent) {
        val monitor = inst.addMonitor(QrActivity::class.java.name, Instrumentation.ActivityResult(code, result), true)
        try {
            click("scan")
            await { monitor.hits == 1 }
            inst.waitForIdleSync()
        } finally { inst.removeMonitor(monitor) }
    }

    @Test fun scanUsesReviewAndPermissionDenialKeepsPasteAvailable() {
        open(ImportActivity::class.java)
        scanResult(Activity.RESULT_CANCELED, Intent().putExtra(Intents.Scan.MISSING_CAMERA_PERMISSION, true))
        await { text("error") == screen.getString(R.string.camera_denied) }
        assertTrue(ui { view("link").isEnabled })
        scanResult(Activity.RESULT_OK, Intent().putExtra(Intents.Scan.RESULT, "https://example.invalid/private"))
        await { ui { screen.ready } && text("error").isNotEmpty() }
        assertFalse("private" in contents())
        scanResult(Activity.RESULT_OK, Intent().putExtra(Intents.Scan.RESULT, SetupLink.encode(incoming, SetupLink.WEB_PAGE)))
        await { "real.invalid:8888" in contents() }
        assertFalse("invented-token" in contents())
        assertTrue(app.config.load().destinations.isEmpty())
    }

    @Test fun linkShowsRulesAndHostBeforeSaving() {
        review()
        assertNull(screen.intent.data)
        assertTrue(screen.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
        val shown = contents()
        for (part in listOf("real.invalid:8888", "proxy.invalid", rule.name, "before", "U+202E", "U+200B",
            "{{body}}", screen.getString(R.string.http_warning), screen.getString(R.string.disabled),
            screen.getString(R.string.skip))) assertTrue(part, part in shown)
        assertFalse("Show just the origin, without wrapping dots onto a separate line", "/..." in shown)
        for (part in listOf("login", "private", "invented-", "\u202e", "\u200b")) assertFalse(part in shown)
        assertTrue(app.config.load().destinations.isEmpty())
    }

    @Test fun destinationCanSendMessageEvenWhenRuleTemplateIsConstant() {
        val raw = d.copy(body = Body.JsonBody("""{"private-key":"{{body}}"}"""),
            headers = listOf("X-Private" to "secret-{{sender}}"))
        review(Config(listOf(raw), listOf(rule.copy(textTemplate = "New message"))))
        val shown = contents()
        assertTrue(screen.getString(R.string.direct_body) in shown)
        assertTrue("{{sender}}" in shown)
        for (secret in listOf("private-key", "X-Private", "secret-")) assertFalse(secret in shown)
        review(Config(listOf(Presets.webhook(d.url).copy(id = d.id)), listOf(rule)))
        assertFalse(screen.getString(R.string.direct_body) in contents())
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

    @Test fun enteringAnAddressKeepsTheBodyOfAnImportedDestination() {
        val body = Body.JsonBody("{\"message\":\"{{text}}\",\"from\":\"{{sender}}\"}")
        app.config.append(SetupLink.decode(SetupLink.encode(Config(listOf(d.copy(body = body)), emptyList()),
            SetupLink.WEB_PAGE, false)))
        val id = app.config.load().incompleteIds.single()
        for (address in listOf(d.url, "https://example.invalid/another-path")) {
            open(DestinationEditActivity::class.java, id)
            type("url", address)
            click("save")
            await { ui { screen.isFinishing } }
            val saved = app.config.load().destinations.single()
            assertEquals(address, saved.url)
            assertEquals("the server would get another format", body, saved.body)
        }
    }

    @Test fun importFromALinkEndsOnHomeSoTheUserSeesTheResult() {
        review(Config(listOf(d), listOf(rule)))
        val monitor = inst.addMonitor(HomeActivity::class.java.name, null, false)
        try {
            click("import")
            assertNotNull("nothing shows that it worked", inst.waitForMonitorWithTimeout(monitor, 10000))
        } finally { inst.removeMonitor(monitor) }
        assertEquals(1, app.config.rules().size)
    }

    @Test fun importingTheSameAddressAgainIsWarnedAbout() {
        val id = app.resources.getIdentifier("same_address", "string", app.packageName)
        assertNotEquals("no such warning", 0, id)
        review(Config(listOf(d), listOf(rule)))
        assertFalse(app.getString(id) in contents())
        seed()
        review(Config(listOf(d, d.copy(id = "other", url = "https://example.invalid/other")), listOf(rule)))
        assertEquals(1, contents().split(screen.getString(id)).size - 1)
    }

    @Test fun patternsThatMatchAnythingAreWarnedAbout() {
        val all = listOf(Condition.Body(TextOp.REGEX, ".*"), Condition.Sender(TextOp.REGEX, "[\\s\\S]"),
            Condition.Body(TextOp.REGEX, "(?i)^"))
        val some = listOf(Condition.Body(TextOp.REGEX, "parcel"), Condition.Body(TextOp.REGEX, "[0-9]+"),
            Condition.Body(TextOp.REGEX, "^$"))
        review(Config(listOf(d), (all + some).mapIndexed { i, c -> rule.copy(id = "$i", condition = c) }))
        assertEquals(all.size, contents().split(screen.getString(R.string.matches_everything)).size - 1)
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
