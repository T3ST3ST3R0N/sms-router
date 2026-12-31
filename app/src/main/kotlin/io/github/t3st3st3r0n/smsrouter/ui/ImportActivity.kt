package io.github.t3st3st3r0n.smsrouter.ui

import android.content.ContentResolver
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.widget.ScrollView
import io.github.t3st3st3r0n.smsrouter.R
import io.github.t3st3st3r0n.smsrouter.core.*
import io.github.t3st3st3r0n.smsrouter.health.Health
import io.github.t3st3st3r0n.smsrouter.receive.InboxJobs
import io.github.t3st3st3r0n.smsrouter.send.Pipeline
import io.github.t3st3st3r0n.smsrouter.send.transportWarning

import com.google.zxing.client.android.Intents
import com.journeyapps.barcodescanner.CaptureActivity
import com.journeyapps.barcodescanner.ScanOptions

class QrActivity : CaptureActivity() {
    override fun onCreate(state: Bundle?) {
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        super.onCreate(state)
    }
}

// Only this private entry point may launch the camera on entry. External links cannot request it.
class ScanImportActivity : ImportActivity()

open class ImportActivity : RuleScreen() {
    private var initialLink: String? = null
    private var picking = false
    private var saving = false
    private var fromLink = false

    /** The user tapped Add, and Android then asked for the SMS permission. */
    private var waiting: Config? = null

    /** [everything] holds the rules that match every message, [known] the destinations whose address the app has. */
    private class Preview(val config: Config, val everything: Set<String>, val known: Set<String>,
                          val fields: Map<String, Set<String>>)

    private fun examine(config: Config): Preview {
        val regex = SafeRegex(100, SystemClock::elapsedRealtimeNanos)
        val addresses = runCatching { app.config.load().destinations.map { it.url } }.getOrDefault(emptyList())
        return Preview(config, config.rules.filter { it.condition.constantMatch(regex) == true }.map { it.id }.toSet(),
            config.destinations.filter { it.url in addresses && it.id !in config.incompleteIds }.map { it.id }.toSet(),
            config.destinations.associate { it.id to RequestBuilder.templateFields(it) })
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        val config = waiting ?: return
        waiting = null
        if (code == SMS_REQUEST && Health.smsAllowed(this)) save(config)
    }

    override fun onCreate(state: Bundle?) {
        secure()
        if (state == null && intent.action == Intent.ACTION_VIEW) {
            initialLink = intent.dataString.orEmpty()
            fromLink = true
        }
        // Never consult caller extras, clip data, or any supplied file URI.
        intent = Intent(this, ImportActivity::class.java)
        super.onCreate(state)
        if (state == null && this is ScanImportActivity) scan()
        page.isSaveFromParentEnabled = false
        page.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
    }

    override fun render() {
        val link = initialLink
        initialLink = null
        if (link == null) paste() else preview { SetupLink.decode(link) }
    }

    private fun scan() {
        val intent = ScanOptions().setCaptureActivity(QrActivity::class.java)
            .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
            .setPrompt(getString(R.string.scan_prompt))
            .setOrientationLocked(false).setBeepEnabled(false).setBarcodeImageEnabled(false)
            .addExtra(Intents.Scan.SHOW_MISSING_CAMERA_PERMISSION_DIALOG, false)
            .createScanIntent(this)
        startActivityForResult(intent, 2)
    }

    private fun paste() {
        startPage(R.string.import_setup)
        action(R.string.scan_qr, "scan") { scan() }
        label(getString(R.string.review_hint))
        val input = field(R.string.paste_link, "link", secret = true)
        action(R.string.open_file, "file") {
            try {
                picking = true
                startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), 1)
            } catch (_: RuntimeException) {
                picking = false
                problem(R.string.cannot_complete)
            }
        }
        fixed {
            action(R.string.review, "preview", true) {
                val text = input.value()
                input.text.clear()
                preview { SetupLink.decode(text) }
            }.flex()
        }
        ready = true
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 2) {
            if (resultCode == RESULT_OK) {
                val link = data?.getStringExtra(Intents.Scan.RESULT).orEmpty()
                preview { SetupLink.decode(link) }
            } else if (data?.getBooleanExtra(Intents.Scan.MISSING_CAMERA_PERMISSION, false) == true) {
                problem(R.string.camera_denied)
            }
            return
        }
        if (!picking || requestCode != 1) return
        picking = false
        if (resultCode != RESULT_OK) return
        val uri = data?.data
        if (uri == null || uri.scheme != ContentResolver.SCHEME_CONTENT) {
            problem(R.string.cannot_complete)
            return
        }
        preview { requireNotNull(contentResolver.openInputStream(uri)).use(SetupFile::read) }
    }

    private fun preview(decode: () -> Config) {
        startPage(R.string.import_setup)
        async(network = true, work = { runCatching { examine(decode()) } }) { result ->
            result.fold({ preview ->
                if (preview.config.destinations.isEmpty()) {
                    paste()
                    problem(R.string.empty_setup)
                } else review(preview)
            }) { error ->
                paste()
                problem((error as? SetupLinkException)?.reason?.description() ?: R.string.cannot_complete)
            }
        }
    }

    private fun review(preview: Preview) {
        val config = preview.config
        startPage(R.string.review_setup)
        (page.parent as ScrollView).scrollTo(0, 0)
        label(getString(R.string.review_hint), color = R.color.ink)
        heading(R.string.destinations)
        val numbers = config.destinations.mapIndexed { i, d -> d.id to (i + 1) }.toMap()
        config.destinations.forEachIndexed { index, d ->
            card {
                label(getString(R.string.rule_number, index + 1, isolated(visible(d.name))), 16, R.color.ink, true)
                label(isolated(d.method + " " + Mask.url(d.url).removeSuffix("/...")), 16, R.color.accent, true)
                val fields = preview.fields.getValue(d.id)
                if ("body" in fields) warning(R.string.direct_body)
                if ("text" in fields) label(getString(R.string.uses_template), 14, R.color.ink)
                else label(getString(R.string.ignores_template), 14, R.color.wait)
                val extra = fields - setOf("body", "text")
                if (extra.isNotEmpty()) {
                    val names = extra.joinToString(comma) { isolated("{{$it}}") }
                    label(getString(R.string.direct_fields, names), 14, R.color.ink)
                }
                d.proxy?.let {
                    val host = if (':' in it.host && !it.host.startsWith("[")) "[${it.host}]" else it.host
                    label(getString(R.string.proxy) + comma + isolated("${it.type} $host:${it.port}"), color = R.color.ink)
                }
                d.transportWarning()?.let { warning(it) }
                if (d.id in preview.known) warning(R.string.same_address)
                if (d.id in config.incompleteIds) warning(R.string.needs_secrets)
            }
        }
        heading(R.string.rules)
        if (config.rules.isEmpty()) label(getString(R.string.no_rules))
        config.rules.forEachIndexed { i, r ->
            card {
                label(getString(R.string.rule_number, i + 1, isolated(visible(r.name))), 16, R.color.ink, true)
                label(getString(if (r.enabled) R.string.enabled else R.string.disabled) + comma +
                    getString(if (r.source == Source.SMS) R.string.sms else R.string.notification), 15, R.color.accent, true)
                label(summary(r.condition.forReview()), color = R.color.ink)
                if (r.id in preview.everything) warning(R.string.matches_everything)
                if (r.skipCodes) label(getString(R.string.skip)) else warning(R.string.includes_codes)
                if (r.stopAfterMatch) label(getString(R.string.stop))
                label(getString(R.string.rule_template), 13).pad(0, 4)
                label(isolated("«" + visible(r.textTemplate) + "»"), color = R.color.ink)
                val targets = r.destinationIds.joinToString(comma) { getString(R.string.target_number, numbers.getValue(it)) }
                label(getString(R.string.to_name, targets), color = R.color.accent, bold = true)
            }
        }
        gap(12)
        action(R.string.add_setup, "import", true) { save(config) }.filterTouchesWhenObscured = true
        action(R.string.cancel_setup, "cancel") { finish() }
        ready = true
    }

    private fun warning(res: Int) = label(getString(res), 15, R.color.danger, true).pad(0, 5)

    private fun save(config: Config) {
        if (saving) return
        if (config.rules.any { it.enabled } && !Health.smsAllowed(this)) {
            problem(R.string.sms_permission)
            waiting = config
            requestSms()
            return
        }
        saving = true
        page.findViewWithTag<View>("cancel").isEnabled = false
        async(work = {
            runCatching {
                app.config.append(config)
                runCatching { InboxJobs.scheduleAll(app) }
                runCatching { Pipeline.kick(app) }
            }
        }) { result ->
            result.fold({
                // Back in the browser nothing would show that it worked, and the user would add it again.
                if (fromLink) startActivity(Intent(this, HomeActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
                finish()
            }) { error ->
                saving = false
                page.findViewWithTag<View>("cancel").isEnabled = true
                problem((error as? SetupLinkException)?.reason?.description() ?: R.string.cannot_complete)
            }
        }
    }
}
