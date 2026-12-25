package io.github.t3st3st3r0n.smsrouter.core

import java.time.DayOfWeek

/** [incompleteIds] are the destinations that were exported without secrets. Ask for the missing parts before use. */
data class Config(
    val destinations: List<Destination>,
    val rules: List<Rule>,
    val incompleteIds: Set<String> = emptySet(),
)

/**
 * The JSON form of the configuration, for storage and inside setup links. docs/setup-link.md describes it.
 * The format is public, so no name or default value here can ever change.
 *
 * Reading throws only [SetupLinkException]: DAMAGED if the text is not JSON, and INVALID for a missing field, a wrong
 * type or an unknown word. It does not look at the values, and it has no version. So import only through
 * [SetupLink.decode], which checks both.
 */
object ConfigCodec {
    private const val DEFAULT_BODY = """{"text":"{{text}}"}"""

    /**
     * Without secrets, an address keeps only its scheme, host and port, and header values and logins are empty.
     * Body templates always stay.
     */
    fun toJson(c: Config, includeSecrets: Boolean): Map<String, Any?> = mapOf(
        "destinations" to c.destinations.map { d ->
            val json = write(if (includeSecrets) d else withoutSecrets(d))
            if (includeSecrets && d.id !in c.incompleteIds) json else json + ("incomplete" to true)
        },
        "rules" to c.rules.map(::write),
    )

    fun fromJson(v: Any?): Config {
        val fields = Fields(v)
        val destinations = fields.optional<List<*>>("destinations").orEmpty().map(::Fields)
        return Config(
            destinations.map(::readDestination),
            fields.optional<List<*>>("rules").orEmpty().map { readRule(Fields(it)) },
            destinations.filter { it.optional<Boolean>("incomplete") ?: false }.mapTo(LinkedHashSet()) { it.required("id") },
        )
    }

    /** Does not say whether [d] is incomplete, because only [Config] knows. */
    fun destinationToJson(d: Destination): String = Json.write(write(d))

    fun destinationFromJson(s: String): Destination = readDestination(Fields(parse(s)))

    /** Throws [IllegalArgumentException] if the groups are nested far deeper than [ConfigCheck] allows. */
    fun ruleToJson(r: Rule): String = Json.write(write(r))

    fun ruleFromJson(s: String): Rule = readRule(Fields(parse(s)))

    internal fun parse(s: String): Any? = try {
        Json.parse(s)
    } catch (e: JsonException) {
        throw SetupLinkException(Reason.DAMAGED)
    }

    private fun withoutSecrets(d: Destination) = d.copy(
        url = WebAddress.parse(d.url)?.origin.orEmpty(),
        headers = d.headers.map { it.copy(second = "") },
        auth = when (val auth = d.auth) {
            Auth.None -> auth
            is Auth.Bearer -> Auth.Bearer("")
            // Some services take a secret key as the user name.
            is Auth.Basic -> Auth.Basic("", "")
            is Auth.Hmac -> auth.copy(secret = "")
        },
        proxy = d.proxy?.let { p -> p.copy(user = p.user?.let { "" }, password = p.password?.let { "" }) },
    )

    private fun write(d: Destination): Map<String, Any?> = withoutNulls(
        "id" to d.id,
        "name" to d.name,
        "preset" to d.preset,
        "method" to d.method,
        "url" to d.url,
        "headers" to writePairs(d.headers),
        "auth" to when (val auth = d.auth) {
            Auth.None -> mapOf("type" to "none")
            is Auth.Bearer -> mapOf("type" to "bearer", "token" to auth.token)
            is Auth.Basic -> mapOf("type" to "basic", "user" to auth.user, "password" to auth.password)
            is Auth.Hmac -> mapOf("type" to "hmac", "secret" to auth.secret, "header" to auth.header)
        },
        "body" to when (val body = d.body) {
            is Body.JsonBody -> mapOf("type" to "json", "template" to body.template)
            is Body.Form -> mapOf("type" to "form", "fields" to writePairs(body.fields))
            is Body.Plain -> mapOf("type" to "text", "template" to body.template)
        },
        "success" to d.success,
        "finalFailure" to d.finalFailure,
        "timeoutSec" to d.timeoutSec,
        "proxy" to d.proxy?.let {
            withoutNulls(
                "type" to word(it.type),
                "host" to it.host,
                "port" to it.port,
                "user" to it.user,
                "password" to it.password,
            )
        },
        "maxText" to d.maxText,
    )

    private fun readDestination(f: Fields) = Destination(
        id = f.required("id"),
        name = f.required("name"),
        preset = f.optional("preset") ?: "webhook",
        method = f.optional("method") ?: "POST",
        url = f.required("url"),
        headers = f.optional<List<*>>("headers")?.let(::readPairs).orEmpty(),
        auth = f.child("auth")?.let(::readAuth) ?: Auth.None,
        body = f.child("body")?.let(::readBody) ?: Body.JsonBody(DEFAULT_BODY),
        success = f.optional("success") ?: "200-299",
        finalFailure = f.optional("finalFailure") ?: "400",
        timeoutSec = f.optionalInt("timeoutSec") ?: 30,
        proxy = f.child("proxy")?.let {
            Proxy(
                enumOf(it.required("type"), ::word),
                it.required("host"),
                it.requiredInt("port"),
                it.optional("user"),
                it.optional("password"),
            )
        },
        maxText = f.optionalInt("maxText"),
    )

    private fun readAuth(f: Fields): Auth = when (f.required<String>("type")) {
        "none" -> Auth.None
        "bearer" -> Auth.Bearer(f.required("token"))
        "basic" -> Auth.Basic(f.required("user"), f.required("password"))
        "hmac" -> Auth.Hmac(f.required("secret"), f.optional("header") ?: "X-Signature")
        else -> invalid()
    }

    private fun readBody(f: Fields): Body = when (f.required<String>("type")) {
        "json" -> Body.JsonBody(f.required("template"))
        "form" -> Body.Form(readPairs(f.required("fields")))
        "text" -> Body.Plain(f.required("template"))
        else -> invalid()
    }

    private fun writePairs(pairs: List<Pair<String, String>>) =
        pairs.map { (name, value) -> mapOf("name" to name, "value" to value) }

    private fun readPairs(list: List<*>): List<Pair<String, String>> =
        list.map { v -> Fields(v).let { it.required<String>("name") to it.required<String>("value") } }

    private fun write(r: Rule): Map<String, Any?> = mapOf(
        "id" to r.id,
        "name" to r.name,
        "enabled" to r.enabled,
        "source" to word(r.source),
        "condition" to write(r.condition),
        "destinationIds" to r.destinationIds,
        "textTemplate" to r.textTemplate,
        "stopAfterMatch" to r.stopAfterMatch,
        "skipCodes" to r.skipCodes,
    )

    /** The condition is required: with a default, a misspelled field name would forward every message. */
    private fun readRule(f: Fields) = Rule(
        id = f.required("id"),
        name = f.required("name"),
        enabled = f.optional("enabled") ?: true,
        source = f.optional<String>("source")?.let { enumOf(it, ::word) } ?: Source.SMS,
        condition = readCondition(Fields(f.required("condition"))),
        destinationIds = f.required<List<*>>("destinationIds").map { it as? String ?: invalid() },
        textTemplate = f.optional("textTemplate") ?: "{{body}}",
        stopAfterMatch = f.optional("stopAfterMatch") ?: false,
        skipCodes = f.optional("skipCodes") ?: true,
    )

    private fun write(c: Condition): Map<String, Any?> = when (c) {
        is Condition.Sender -> mapOf("type" to "sender", "op" to word(c.op), "value" to c.value)
        is Condition.Body -> mapOf("type" to "body", "op" to word(c.op), "value" to c.value)
        is Condition.SimSlot -> mapOf("type" to "sim", "slot" to c.slot)
        is Condition.TimeOfDay -> mapOf("type" to "time", "fromMinute" to c.fromMinute, "toMinute" to c.toMinute)
        is Condition.Weekdays -> mapOf("type" to "weekdays", "days" to c.days.sorted().map(::word))
        is Condition.FromApp -> mapOf("type" to "app", "package" to c.packageName)
        is Condition.Group -> mapOf("type" to word(c.mode), "items" to c.items.map(::write))
    }

    // Json refuses deep nesting, so this cannot run out of stack.
    private fun readCondition(f: Fields): Condition = when (val type = f.required<String>("type")) {
        "sender" -> Condition.Sender(enumOf(f.required("op"), ::word), f.required("value"))
        "body" -> Condition.Body(enumOf(f.required("op"), ::word), f.required("value"))
        "sim" -> Condition.SimSlot(f.requiredInt("slot"))
        "time" -> Condition.TimeOfDay(f.requiredInt("fromMinute"), f.requiredInt("toMinute"))
        "weekdays" -> Condition.Weekdays(
            f.required<List<*>>("days").mapTo(LinkedHashSet()) { enumOf(it as? String ?: invalid(), ::word) },
        )
        "app" -> Condition.FromApp(f.required("package"))
        else -> Condition.Group(
            enumOf(type, ::word),
            f.required<List<*>>("items").map { readCondition(Fields(it)) },
        )
    }

    // Written out, so that renaming a constant cannot change the format.

    private fun word(v: Source) = when (v) {
        Source.SMS -> "sms"
        Source.NOTIFICATION -> "notification"
    }

    private fun word(v: TextOp) = when (v) {
        TextOp.EXACT -> "exact"
        TextOp.CONTAINS -> "contains"
        TextOp.NOT_CONTAINS -> "excludes"
        TextOp.REGEX -> "regex"
    }

    private fun word(v: Condition.Mode) = when (v) {
        Condition.Mode.ANY -> "any"
        Condition.Mode.ALL -> "all"
        Condition.Mode.NONE -> "none"
    }

    private fun word(v: ProxyType) = when (v) {
        ProxyType.HTTP -> "http"
        ProxyType.SOCKS5 -> "socks5"
    }

    private fun word(v: DayOfWeek) = v.name.lowercase()

    private inline fun <reified T : Enum<T>> enumOf(word: String, wordOf: (T) -> String): T =
        enumValues<T>().firstOrNull { wordOf(it) == word } ?: invalid()

    private fun withoutNulls(vararg fields: Pair<String, Any?>) = fields.toMap().filterValues { it != null }

    private fun invalid(): Nothing = throw SetupLinkException(Reason.INVALID)

    /** The fields of a JSON object. A field that is null counts as missing. */
    private class Fields(v: Any?) {
        val map = v as? Map<*, *> ?: invalid()

        inline fun <reified T : Any> optional(name: String): T? = map[name]?.let { it as? T ?: invalid() }

        inline fun <reified T : Any> required(name: String): T = optional<T>(name) ?: invalid()

        fun child(name: String): Fields? = map[name]?.let(::Fields)

        fun optionalInt(name: String): Int? = optional<Long>(name)?.let {
            if (it in Int.MIN_VALUE..Int.MAX_VALUE) it.toInt() else invalid()
        }

        fun requiredInt(name: String): Int = optionalInt(name) ?: invalid()
    }
}
