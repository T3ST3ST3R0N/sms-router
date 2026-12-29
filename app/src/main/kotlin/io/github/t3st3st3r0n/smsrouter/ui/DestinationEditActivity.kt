package io.github.t3st3st3r0n.smsrouter.ui

import android.content.Intent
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
        startPage(if (itemId == null) R.string.add_destination else R.string.destination)
        async(work = { app.config.load() }) { config ->
            val saved = config.destinations.find { it.id == id }
            val missing = id in config.incompleteIds || (itemId != null && saved == null)
            val incomplete = id in config.incompleteIds
            if (missing) label(getString(if (incomplete) R.string.needs_secrets else R.string.lost_destination),
                color = R.color.danger)
            val d = saved ?: Presets.webhook("").copy(id = id, name = "")
            form(if (missing) d.copy(url = "") else d, incomplete)
            watchEdits()
            ready = true
        }
    }

    private fun form(d: Destination, incomplete: Boolean) {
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
        disclose(privateFields)
        lateinit var method: Spinner
        lateinit var bodyType: Spinner
        lateinit var template: EditText
        lateinit var fields: () -> List<Pair<String, String>>
        lateinit var headers: () -> List<Pair<String, String>>
        lateinit var authType: Spinner
        lateinit var user: EditText
        lateinit var password: EditText
        lateinit var signature: EditText
        lateinit var success: EditText
        lateinit var final: EditText
        lateinit var timeout: EditText
        lateinit var limit: EditText
        lateinit var proxyType: Spinner
        lateinit var host: EditText
        lateinit var port: EditText
        lateinit var proxyUser: EditText
        lateinit var proxyPassword: EditText
        section(R.string.advanced, "advanced", incomplete) {
            section(R.string.request_options, "requestOptions", d.method != "POST" || d.body !is Body.JsonBody) {
                method = choose(R.string.method, "method", methods, methods.indexOf(d.method))
                bodyType = choose(R.string.body_type, "bodyType", listOf(R.string.json, R.string.form, R.string.plain)
                    .map { getString(it) }, when (d.body) { is Body.Form -> 1; is Body.Plain -> 2; else -> 0 })
                template = secret(R.string.template, "template",
                    json ?: (d.body as? Body.Plain)?.template.orEmpty(), true)
                label(getString(R.string.json_hint))
                fields = fieldList(R.string.form_fields, "form", (d.body as? Body.Form)?.fields.orEmpty(), privateFields)
            }
            section(R.string.credentials, "credentials", d.auth != Auth.None || d.headers.isNotEmpty()) {
                headers = fieldList(R.string.headers, "header", d.headers, privateFields)
                val auth = d.auth
                authType = choose(R.string.auth, "auth", listOf(R.string.none, R.string.bearer, R.string.basic, R.string.hmac)
                    .map { getString(it) }, when (auth) { is Auth.Bearer -> 1; is Auth.Basic -> 2; is Auth.Hmac -> 3; else -> 0 })
                user = secret(R.string.username, "user", (auth as? Auth.Basic)?.user.orEmpty())
                password = secret(R.string.password, "password", when (auth) {
                    is Auth.Bearer -> auth.token
                    is Auth.Basic -> auth.password
                    is Auth.Hmac -> auth.secret
                    else -> ""
                })
                signature = secret(R.string.signature, "signature", (auth as? Auth.Hmac)?.header ?: "X-Signature")
            }
            section(R.string.delivery_options, "deliveryOptions", false) {
                success = field(R.string.success, "success", d.success)
                final = field(R.string.final_codes, "final", d.finalFailure)
                timeout = field(R.string.timeout, "timeout", d.timeoutSec.toString(), numeric = true)
                limit = field(R.string.limit, "limit", d.maxText?.toString().orEmpty(), numeric = true)
            }
            section(R.string.proxy, "proxyOptions", d.proxy != null) {
                val proxy = d.proxy
                proxyType = choose(R.string.proxy, "proxy", listOf(R.string.none, R.string.http, R.string.socks)
                    .map { getString(it) }, proxy?.type?.ordinal?.plus(1) ?: 0)
                host = secret(R.string.proxy_host, "host", proxy?.host.orEmpty())
                port = field(R.string.port, "port", proxy?.port?.toString().orEmpty(), numeric = true)
                proxyUser = secret(R.string.username, "proxyUser", proxy?.user.orEmpty())
                proxyPassword = secret(R.string.password, "proxyPassword", proxy?.password.orEmpty())
            }
        }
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
            // Only these put something into the body. Another address must not replace a custom body.
            val rebuilt = base.preset != d.preset || (index in 1..2 && detail != second)
            val body = when (bodyType.selectedItemPosition) {
                1 -> Body.Form(fields())
                2 -> Body.Plain(template.value())
                else -> if (rebuilt && template.value() == json) base.body else Body.JsonBody(template.value())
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
            if (incomplete) {
                val missingAuth = when (selectedAuth) {
                    Auth.None -> false
                    is Auth.Bearer -> selectedAuth.token.isEmpty()
                    is Auth.Basic -> selectedAuth.user.isEmpty() && selectedAuth.password.isEmpty()
                    is Auth.Hmac -> selectedAuth.secret.isEmpty()
                }
                val missingProxy = selectedProxy != null && ((d.proxy?.user != null && selectedProxy.user == null) ||
                    (d.proxy?.password != null && selectedProxy.password == null))
                if (missingAuth || missingProxy || headers().any { it.second.isEmpty() }) {
                    problem(R.string.needs_secrets)
                    return null
                }
            }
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
                ConfigCheck.destination(target).firstOrNull() ?: if (send) null else ConfigCheck.limits(updated).firstOrNull()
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
                            setResult(RESULT_OK, Intent().putExtra("id", target.id).putExtra("name", target.name))
                            finish()
                        }
                    }
                }
                val warning = target.transportWarning()
                if (warning == null) perform() else confirm(getString(warning), perform)
            }
        }
        editorActions(R.string.test, { submit(true) }, { submit(false) })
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
