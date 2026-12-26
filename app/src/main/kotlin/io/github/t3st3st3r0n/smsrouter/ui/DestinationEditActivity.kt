package io.github.t3st3st3r0n.smsrouter.ui

import android.os.Build
import android.view.View
import android.widget.*
import io.github.t3st3st3r0n.smsrouter.R
import io.github.t3st3st3r0n.smsrouter.core.*
import io.github.t3st3st3r0n.smsrouter.send.*
import java.time.ZoneId
import java.util.UUID

class DestinationEditActivity : Screen() {
    private val id by lazy { itemId ?: UUID.randomUUID().toString() }
    private val presets = listOf("webhook", "telegram", "ntfy", "discord", "slack")
    private val methods = listOf("POST", "GET", "PUT", "PATCH", "DELETE", "HEAD")

    override fun render() {
        secure()
        startPage(R.string.destination)
        async(work = { app.config.load() }) { config ->
            val saved = config.destinations.find { it.id == id }
            val missing = id in config.incompleteIds || (itemId != null && saved == null)
            if (missing) label(getString(R.string.lost_destination), color = R.color.danger)
            val d = saved ?: Presets.webhook("").copy(id = id, name = "")
            form(if (missing) d.copy(url = "") else d)
            ready = true
        }
    }

    private fun form(d: Destination) {
        val privateFields = mutableListOf<EditText>()
        fun secret(label: Int, key: String, value: String, multi: Boolean = false) =
            field(label, key, value, secret = true, multi = multi).also { privateFields.add(it) }
        val name = field(R.string.name, "name", d.name)
        val preset = choose(R.string.preset, "preset", listOf(R.string.webhook, R.string.telegram,
            R.string.ntfy, R.string.discord, R.string.slack).map { getString(it) }, presets.indexOf(d.preset))
        val json = (d.body as? Body.JsonBody)?.template
        val params = runCatching { json?.let { Json.parse(it) as? Map<*, *> } }.getOrNull()
        val second = when (d.preset) {
            "telegram" -> params?.get("chat_id")?.toString()
            "ntfy" -> params?.get("topic")?.toString()
            else -> null
        }.orEmpty()
        val initialUrl = if (d.preset == "telegram") d.url.removePrefix("https://api.telegram.org/bot")
            .removeSuffix("/sendMessage") else d.url
        val address = secret(R.string.url, "url", initialUrl)
        val extra = secret(R.string.chat, "extra", second)
        label(getString(R.string.preset_help))
        val method = choose(R.string.method, "method", methods, methods.indexOf(d.method))
        val bodyType = choose(R.string.body_type, "bodyType", listOf(R.string.json, R.string.form, R.string.plain)
            .map { getString(it) }, when (d.body) { is Body.Form -> 1; is Body.Plain -> 2; else -> 0 })
        val template = secret(R.string.template, "template",
            json ?: (d.body as? Body.Plain)?.template.orEmpty(), true)
        label(getString(R.string.json_hint))
        fun pairs(title: Int, items: List<Pair<String, String>>, prefix: String): () -> List<Pair<String, String>> {
            heading(title)
            val rows = mutableListOf<Pair<EditText, EditText>>()
            fun row(key: String, value: String) {
                val n = rows.size
                val left = secret(R.string.field_key, "$prefix-key$n", key)
                val right = secret(R.string.field_value, "$prefix-value$n", value, true)
                rows.add(left to right)
            }
            items.forEach { (k, v) -> row(k, v) }
            action(R.string.add_field, prefix) {
                row("", "")
                rows.last().first.requestFocus()
            }
            return { rows.map { (k, v) -> k.value() to v.value() }.filterNot { it.first.isEmpty() && it.second.isEmpty() } }
        }
        val fields = pairs(R.string.form_fields, (d.body as? Body.Form)?.fields.orEmpty(), "form")
        val headers = pairs(R.string.headers, d.headers, "header")
        val auth = d.auth
        val authType = choose(R.string.auth, "auth", listOf(R.string.none, R.string.bearer, R.string.basic, R.string.hmac)
            .map { getString(it) }, when (auth) { is Auth.Bearer -> 1; is Auth.Basic -> 2; is Auth.Hmac -> 3; else -> 0 })
        val user = secret(R.string.username, "user", (auth as? Auth.Basic)?.user.orEmpty())
        val password = secret(R.string.password, "password", when (auth) {
            is Auth.Bearer -> auth.token
            is Auth.Basic -> auth.password
            is Auth.Hmac -> auth.secret
            else -> ""
        })
        val signature = secret(R.string.signature, "signature", (auth as? Auth.Hmac)?.header ?: "X-Signature")
        val success = field(R.string.success, "success", d.success)
        val final = field(R.string.final_codes, "final", d.finalFailure)
        val timeout = field(R.string.timeout, "timeout", d.timeoutSec.toString(), numeric = true)
        val limit = field(R.string.limit, "limit", d.maxText?.toString().orEmpty(), numeric = true)
        val proxy = d.proxy
        val proxyType = choose(R.string.proxy, "proxy", listOf(R.string.none, R.string.http, R.string.socks)
            .map { getString(it) }, proxy?.type?.ordinal?.plus(1) ?: 0)
        val host = secret(R.string.proxy_host, "host", proxy?.host.orEmpty())
        val port = field(R.string.port, "port", proxy?.port?.toString().orEmpty(), numeric = true)
        val proxyUser = secret(R.string.username, "proxyUser", proxy?.user.orEmpty())
        val proxyPassword = secret(R.string.password, "proxyPassword", proxy?.password.orEmpty())
        disclose(privateFields)
        val answer = label("", 16, R.color.ink).apply { tag = "answer" }

        fun read(): Destination? {
            val index = preset.selectedItemPosition
            val url = address.value()
            val detail = extra.value()
            if (url.isBlank() || (index in 1..2 && detail.isBlank())) {
                problem(R.string.bad_address)
                return null
            }
            val base = when (index) {
                1 -> Presets.telegram(url, detail)
                2 -> Presets.ntfy(url, detail)
                3 -> Presets.discord(url)
                4 -> Presets.slack(url)
                else -> Presets.webhook(url)
            }
            val changed = base.preset != d.preset || url != initialUrl || detail != second
            val body = when (bodyType.selectedItemPosition) {
                1 -> Body.Form(fields())
                2 -> Body.Plain(template.value())
                else -> if (changed && template.value() == json) base.body else Body.JsonBody(template.value())
            }
            val selectedAuth = when (authType.selectedItemPosition) {
                1 -> Auth.Bearer(password.value())
                2 -> Auth.Basic(user.value(), password.value())
                3 -> Auth.Hmac(password.value(), signature.value())
                else -> Auth.None
            }
            val selectedProxy = if (proxyType.selectedItemPosition == 0) null else Proxy(
                ProxyType.entries[proxyType.selectedItemPosition - 1], host.value().trim(), port.value().toIntOrNull() ?: 0,
                proxyUser.value().ifEmpty { null }, proxyPassword.value().ifEmpty { null })
            val max = if (base.preset != d.preset && limit.value() == d.maxText?.toString().orEmpty()) base.maxText
                else if (limit.value().isBlank()) null else limit.value().toIntOrNull() ?: 0
            return base.copy(id = id, name = name.value().trim(), method = methods[method.selectedItemPosition],
                url = if (changed) base.url else d.url, headers = headers(), auth = selectedAuth, body = body,
                success = success.value(), finalFailure = final.value(), timeoutSec = timeout.value().toIntOrNull() ?: 0,
                maxText = max, proxy = selectedProxy)
        }

        fun submit(send: Boolean) {
            val target = read() ?: return
            async(work = {
                val config = app.config.load()
                val updated = config.copy(destinations = config.destinations.filterNot { it.id == id } + target,
                    incompleteIds = config.incompleteIds - id)
                if (send) ConfigCheck.destination(target).firstOrNull()
                else ConfigCheck.config(updated).firstOrNull()
            }) { issue ->
                if (issue != null) {
                    problem(issue.kind.description())
                    return@async
                }
                val perform = {
                    if (send) {
                        answer.setText(R.string.testing)
                        async(network = true, work = { test(target) }) { result ->
                            answer.text = when (result) {
                                is SendResult.Answered -> getString(R.string.response, result.code, result.body)
                                is SendResult.NoAnswer -> reason(result.kind.name)
                            }
                            answer.requestRectangleOnScreen(android.graphics.Rect(0, 0, answer.width, answer.height))
                        }
                    } else {
                        async(work = { app.config.saveDestination(target) }) {
                            runCatching { Pipeline.kick(app) }
                            finish()
                        }
                    }
                }
                val warning = target.transportWarning()
                if (warning == null) perform() else confirm(getString(warning), perform)
            }
        }
        action(R.string.test, "test") { submit(true) }
        action(R.string.save, "save", true) { submit(false) }
        if (itemId != null) action(R.string.delete, "delete") {
            async(work = { app.messages.waitingFor(id) }) { count ->
                confirm(getString(R.string.confirm_delete_destination, count)) {
                    async(work = { app.config.deleteDestination(id) }) { finish() }
                }
            }
        }
    }

    fun test(d: Destination): SendResult {
        val now = System.currentTimeMillis()
        val message = Message(UUID.randomUUID().toString(), Source.SMS, getString(R.string.app_name),
            null, getString(R.string.test_message), null, now, now)
        val request = RequestBuilder.build(d, "{{body}}", message, Build.MODEL, ZoneId.systemDefault())
        return HttpSender().send(request, d.timeoutSec, d.proxy)
    }
}
