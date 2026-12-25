package io.github.t3st3st3r0n.smsrouter.core

enum class ProblemKind {
    /** Not http or https, no valid host or port, or a space or control character in it. */
    BAD_ADDRESS,
    BAD_METHOD,
    BAD_HEADER_NAME,
    BAD_BODY_JSON,
    BAD_CODE_LIST,
    BAD_TIMEOUT,
    BAD_PROXY,
    BAD_MAX_TEXT,
    BAD_REGEX,
    BAD_SIM_SLOT,
    BAD_TIME,
    TOO_DEEP,
    NO_DESTINATION,
    MISSING_DESTINATION,

    /** A notification rule that could match every app. */
    NO_APP,
    DUPLICATE_ID,
}

/** [where] is the path of the field in the JSON form, such as `rules[0].condition.value`. It never holds a value. */
data class Problem(val where: String, val kind: ProblemKind)

/** Finds what would make a destination or rule fail or forward too much. An empty list means it can be saved. */
object ConfigCheck {
    private const val MAX_GROUP_DEPTH = 5
    private val METHODS = setOf("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD")
    private val MINUTES = 0..1439
    private val SIM_SLOTS = 0..3
    private val regex = SafeRegex()

    fun destination(d: Destination): List<Problem> = destinationProblems(d, "").toList()

    /** [destinationIds] are the ids that exist. */
    fun rule(r: Rule, destinationIds: Set<String>): List<Problem> = ruleProblems(r, destinationIds, "").toList()

    fun config(c: Config): List<Problem> = problems(c).toList()

    /** Checks only as far as the caller reads, so a hostile link cannot make many slow patterns run. */
    internal fun problems(c: Config): Sequence<Problem> = sequence {
        val destinationIds = HashSet<String>()
        c.destinations.forEachIndexed { i, d ->
            if (!destinationIds.add(d.id)) yield(Problem("destinations[$i].id", ProblemKind.DUPLICATE_ID))
            yieldAll(destinationProblems(d, "destinations[$i]."))
        }
        val ruleIds = HashSet<String>()
        c.rules.forEachIndexed { i, r ->
            if (!ruleIds.add(r.id)) yield(Problem("rules[$i].id", ProblemKind.DUPLICATE_ID))
            yieldAll(ruleProblems(r, destinationIds, "rules[$i]."))
        }
    }

    private fun destinationProblems(d: Destination, path: String): Sequence<Problem> = sequence {
        suspend fun SequenceScope<Problem>.expect(ok: Boolean, field: String, kind: ProblemKind) {
            if (!ok) yield(Problem(path + field, kind))
        }
        expect(isAddress(d.url), "url", ProblemKind.BAD_ADDRESS)
        expect(d.method.uppercase() in METHODS, "method", ProblemKind.BAD_METHOD)
        d.headers.forEachIndexed { i, (name, _) ->
            expect(isHeaderName(name), "headers[$i].name", ProblemKind.BAD_HEADER_NAME)
        }
        val auth = d.auth
        if (auth is Auth.Hmac) expect(isHeaderName(auth.header), "auth.header", ProblemKind.BAD_HEADER_NAME)
        val body = d.body
        if (body is Body.JsonBody) expect(isJson(body.template), "body.template", ProblemKind.BAD_BODY_JSON)
        expect(CodeList.problem(d.success) == null, "success", ProblemKind.BAD_CODE_LIST)
        expect(CodeList.problem(d.finalFailure) == null, "finalFailure", ProblemKind.BAD_CODE_LIST)
        expect(d.timeoutSec in 1..120, "timeoutSec", ProblemKind.BAD_TIMEOUT)
        d.proxy?.let {
            expect(isProxyHost(it.host), "proxy.host", ProblemKind.BAD_PROXY)
            expect(it.port in 1..65535, "proxy.port", ProblemKind.BAD_PROXY)
        }
        expect(d.maxText == null || d.maxText > 0, "maxText", ProblemKind.BAD_MAX_TEXT)
    }

    private fun ruleProblems(r: Rule, destinationIds: Set<String>, path: String): Sequence<Problem> = sequence {
        if (r.destinationIds.isEmpty()) yield(Problem("${path}destinationIds", ProblemKind.NO_DESTINATION))
        val seen = HashSet<String>()
        r.destinationIds.forEachIndexed { i, id ->
            val where = "${path}destinationIds[$i]"
            if (id !in destinationIds) yield(Problem(where, ProblemKind.MISSING_DESTINATION))
            if (!seen.add(id)) yield(Problem(where, ProblemKind.DUPLICATE_ID))
        }
        if (r.source == Source.NOTIFICATION && !namesApp(r.condition)) {
            yield(Problem("${path}condition", ProblemKind.NO_APP))
        }
        conditionProblems(r.condition, "${path}condition", 1)
    }

    /** [depth] is the number of groups around [c], plus one. */
    private suspend fun SequenceScope<Problem>.conditionProblems(c: Condition, where: String, depth: Int) {
        when (c) {
            is Condition.Sender -> checkRegex(c.op, c.value, where)
            is Condition.Body -> checkRegex(c.op, c.value, where)
            is Condition.SimSlot -> if (c.slot !in SIM_SLOTS) yield(Problem("$where.slot", ProblemKind.BAD_SIM_SLOT))
            is Condition.TimeOfDay -> {
                if (c.fromMinute !in MINUTES) yield(Problem("$where.fromMinute", ProblemKind.BAD_TIME))
                if (c.toMinute !in MINUTES) yield(Problem("$where.toMinute", ProblemKind.BAD_TIME))
            }
            is Condition.Weekdays, is Condition.FromApp -> Unit
            is Condition.Group -> if (depth > MAX_GROUP_DEPTH) {
                yield(Problem(where, ProblemKind.TOO_DEEP))
            } else {
                c.items.forEachIndexed { i, item -> conditionProblems(item, "$where.items[$i]", depth + 1) }
            }
        }
    }

    private suspend fun SequenceScope<Problem>.checkRegex(op: TextOp, value: String, where: String) {
        if (op == TextOp.REGEX && regex.problem(value) != null) yield(Problem("$where.value", ProblemKind.BAD_REGEX))
    }

    /** True if [c] can only match messages of apps it names. */
    private fun namesApp(c: Condition): Boolean = when (c) {
        is Condition.FromApp -> c.packageName.isNotBlank()
        is Condition.Group -> when (c.mode) {
            Condition.Mode.ALL -> c.items.any(::namesApp)
            Condition.Mode.ANY -> c.items.isNotEmpty() && c.items.all(::namesApp)
            Condition.Mode.NONE -> false
        }
        else -> false
    }

    private fun isAddress(url: String) =
        url.none { it.isWhitespace() || it.isISOControl() } && WebAddress.parse(url) != null

    private fun isHeaderName(name: String) = name.isNotEmpty() && RequestBuilder.headerName(name) == name

    private fun isProxyHost(host: String) =
        host.isNotEmpty() && host.none { it.isWhitespace() || it.isISOControl() || it in "/\\?#@" }

    private fun isJson(s: String) = try {
        Json.parse(s)
        true
    } catch (e: JsonException) {
        false
    }
}
