package io.github.t3st3st3r0n.smsrouter.core

import java.net.URLEncoder
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** [body] is null when none is sent. [shortened] says that the text was cut to the service's limit. */
data class HttpRequest(
    val method: String,
    val url: String,
    val headers: List<Pair<String, String>>,
    val body: ByteArray?,
    val shortened: Boolean,
) {
    // Log and exception text can include this, so it shows no secrets and no message.
    override fun toString() = "HttpRequest($method ${Mask.url(url)}, ${body?.size ?: 0} bytes)"
}

fun userHeader(name: String) = name.lowercase() !in setOf(
    "host", "content-length", "transfer-encoding", "connection", "proxy-authorization", "proxy-connection",
)

object RequestBuilder {
    /**
     * Builds the request for one delivery. The same arguments always give the same bytes, because some servers
     * recognise a repeated message by them.
     *
     * [textTemplate] makes the `text` variable, which the templates of [d] use. [zone] is for `sentAt` and
     * `receivedAt`. Throws [JsonException] if the JSON template of [d] is not valid.
     */
    fun build(
        d: Destination,
        textTemplate: String,
        m: Message,
        device: String,
        zone: ZoneId = ZoneId.systemDefault(),
    ): HttpRequest {
        val variables = variables(m, device, zone)
        val fullText = Template.render(textTemplate, variables)
        val text = shorten(fullText, d.maxText)
        val values = variables + ("text" to text)

        val method = d.method.uppercase()
        val body = if (method == "GET" || method == "HEAD") null else body(d, values)
        return HttpRequest(
            method = method,
            url = Template.render(d.url, values, ::encodeUrlComponent),
            headers = headers(d, values, body),
            body = body,
            shortened = text != fullText,
        )
    }

    private fun variables(m: Message, device: String, zone: ZoneId) = mapOf(
        "body" to m.body,
        "sender" to m.sender,
        "contact" to m.contact.orEmpty(),
        "sim" to m.sim?.label.orEmpty(),
        "simSlot" to m.sim?.slot?.toString().orEmpty(),
        "sentAt" to isoTime(m.sentAt, zone),
        "receivedAt" to isoTime(m.receivedAt, zone),
        "sentAtMs" to m.sentAt.toString(),
        "receivedAtMs" to m.receivedAt.toString(),
        "id" to m.id,
        "device" to device,
        "app" to m.app.orEmpty(),
        "title" to m.title.orEmpty(),
    )

    private fun isoTime(ms: Long, zone: ZoneId) =
        DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(Instant.ofEpochMilli(ms).atZone(zone))

    private fun shorten(text: String, max: Int?): String {
        if (max == null || text.length <= max) return text
        val dots = "...".take(max.coerceAtLeast(0))
        var end = (max - dots.length).coerceAtLeast(0)
        // Never keep only the first half of a surrogate pair, such as an emoji.
        if (end > 0 && text[end - 1].isHighSurrogate() && text[end].isLowSurrogate()) end--
        return text.take(end) + dots
    }

    private fun body(d: Destination, values: Map<String, String>): ByteArray {
        val encode: (String) -> String = if (d.preset == Presets.SLACK) ::escapeForSlack else { s -> s }
        return when (val body = d.body) {
            is Body.JsonBody -> Json.write(mapStrings(Json.parse(body.template)) {
                Template.render(it, values, encode)
            })
            is Body.Form -> body.fields.joinToString("&") { (name, value) ->
                encodeFormPart(name) + "=" + encodeFormPart(Template.render(value, values, encode))
            }
            is Body.Plain -> Template.render(body.template, values, encode)
        }.toByteArray()
    }

    /** Works on the parsed template, so no value can end its string or add a field. */
    private fun mapStrings(v: Any?, transform: (String) -> String): Any? = when (v) {
        is String -> transform(v)
        is Map<*, *> -> v.mapValues { mapStrings(it.value, transform) }
        is List<*> -> v.map { mapStrings(it, transform) }
        else -> v
    }

    /** Only field names leave the configuration review. Never expose a header value, address or body literal. */
    fun templateFields(d: Destination): Set<String> = buildSet {
        fun inspect(value: String) { addAll(Template.fields(value)) }
        inspect(d.url.substringBefore('#'))
        val replaced = when (val auth = d.auth) {
            Auth.None -> null
            is Auth.Hmac -> auth.header
            else -> "Authorization"
        }
        for ((key, value) in d.headers) {
            if (userHeader(key) && !key.equals(replaced, ignoreCase = true)) inspect(value)
        }
        if (d.method != "GET" && d.method != "HEAD") when (val body = d.body) {
            is Body.JsonBody -> mapStrings(Json.parse(body.template)) { inspect(it); it }
            is Body.Form -> body.fields.forEach { inspect(it.second) }
            is Body.Plain -> inspect(body.template)
        }
        retainAll(setOf("text", "body", "sender", "contact", "sim", "simSlot", "sentAt", "receivedAt",
            "sentAtMs", "receivedAtMs", "id", "device", "app", "title"))
    }

    private fun headers(d: Destination, values: Map<String, String>, body: ByteArray?): List<Pair<String, String>> {
        val headers = d.headers.mapTo(ArrayList()) { (name, value) ->
            headerName(name) to headerValue(Template.render(value, values))
        }
        authHeader(d.auth, body)?.let { auth ->
            headers.removeAll { it.first.equals(auth.first, ignoreCase = true) }
            headers += auth
        }
        if (body != null && headers.none { it.first.equals("Content-Type", ignoreCase = true) }) {
            headers += "Content-Type" to contentType(d.body)
        }
        return headers.filter { it.first.isNotEmpty() }
    }

    private fun authHeader(auth: Auth, body: ByteArray?): Pair<String, String>? = when (auth) {
        Auth.None -> null
        is Auth.Bearer -> "Authorization" to headerValue("Bearer ${auth.token}")
        is Auth.Basic -> {
            val login = "${auth.user}:${auth.password}".toByteArray()
            "Authorization" to "Basic ${Base64.getEncoder().encodeToString(login)}"
        }
        is Auth.Hmac -> headerName(auth.header) to "sha256=${hmac(auth.secret, body ?: ByteArray(0))}"
    }

    private fun hmac(secret: String, data: ByteArray): String {
        // SecretKeySpec refuses an empty key. HMAC pads keys with zeros, so one zero byte is the same key.
        val key = if (secret.isEmpty()) ByteArray(1) else secret.toByteArray()
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data).joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
    }

    private fun contentType(body: Body) = when (body) {
        is Body.JsonBody -> "application/json"
        is Body.Form -> "application/x-www-form-urlencoded"
        is Body.Plain -> "text/plain; charset=utf-8"
    }

    /** Keeps only the characters HTTP allows in a header name. */
    internal fun headerName(name: String) =
        name.filter { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it in "!#$%&'*+-.^_`|~" }

    /**
     * Drops control characters: line breaks could add a header, and Android refuses the others, with an exception
     * that quotes the value. Other characters stay, and Android sends them as UTF-8.
     */
    private fun headerValue(value: String) = value.filter { it == '\t' || (it >= ' ' && it != '\u007f') }

    private fun encodeFormPart(s: String) = URLEncoder.encode(s, "UTF-8")

    /** Form encoding differs from URL encoding in these three characters only. */
    private fun encodeUrlComponent(s: String) =
        encodeFormPart(s).replace("+", "%20").replace("*", "%2A").replace("%7E", "~")

    private fun escapeForSlack(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
}
