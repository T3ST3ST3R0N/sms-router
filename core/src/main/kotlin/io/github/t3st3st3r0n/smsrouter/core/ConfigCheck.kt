package io.github.t3st3st3r0n.smsrouter.core

enum class ProblemKind {
    /** Not http or https, no valid host or port, or an "@", space or control character where it is not allowed. */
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

    /** The id is blank. */
    BAD_ID,

    /** Blank, or with a character that hides or reorders text, such as a line break. */
    BAD_NAME,
    BAD_PRESET,

    /** Empty, or with anything but ASCII letters, digits, "_" and ".". */
    BAD_PACKAGE,

    // The limits. Nothing else is reported while one is exceeded.
    TOO_MANY_DESTINATIONS,
    TOO_MANY_RULES,
    TOO_MANY_CONDITIONS,
    TOO_MANY_REGEXES,
    REGEX_TOO_LONG,
}

/** [where] is the path of the field in the JSON form, such as `rules[0].condition.value`. It never holds a value. */
data class Problem(val where: String, val kind: ProblemKind)

/** Finds what would make a destination or rule fail or forward too much. An empty list means it can be saved. */
object ConfigCheck {
    private const val MAX_GROUP_DEPTH = 5
    private const val MAX_DESTINATIONS = 50
    private const val MAX_RULES = 100
    private const val MAX_CONDITIONS = 500
    private const val MAX_REGEXES = 50
    private const val MAX_REGEX_LENGTH = 1000
    private val METHODS = setOf("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD")
    private val MINUTES = 0..1439
    private val SIM_SLOTS = 0..3
    private val regex = SafeRegex()

    fun destination(d: Destination): List<Problem> = destinationProblems(d, "").toList()

    /** [destinationIds] are the ids that exist. */
    fun rule(r: Rule, destinationIds: Set<String>): List<Problem> =
        limitProblems(conditions(r, "").toList(), "condition").ifEmpty { ruleProblems(r, destinationIds, "").toList() }

    fun config(c: Config): List<Problem> = problems(c).toList()

    /**
     * Only the totals. To save one rule or destination, check this and the item itself, not [config]: a problem
     * elsewhere, such as another rule of a deleted destination, must not block the repair of this one.
     */
    fun limits(c: Config): List<Problem> = limits(c.destinations.size, c.rules)

    /** Count stored destinations even when their encrypted content is unavailable. */
    fun limits(destinationCount: Int, rules: List<Rule>): List<Problem> {
        val conditions = rules.flatMapIndexed { i, r -> conditions(r, "rules[$i].").toList() }
        val limits = limitProblems(conditions, "rules").toMutableList()
        if (rules.size > MAX_RULES) limits += Problem("rules", ProblemKind.TOO_MANY_RULES)
        if (destinationCount > MAX_DESTINATIONS) limits += Problem("destinations", ProblemKind.TOO_MANY_DESTINATIONS)
        return limits
    }

    /**
     * Checks only as far as the caller reads. If a limit is exceeded, only that is reported, so a hostile link cannot
     * make many or huge patterns compile.
     */
    internal fun problems(c: Config): Sequence<Problem> = sequence {
        val limits = limits(c)
        yieldAll(limits)
        if (limits.isNotEmpty()) return@sequence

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

    /** [where] is for the totals. */
    private fun limitProblems(conditions: List<Placed>, where: String): List<Problem> {
        val patterns = conditions.filter { it.pattern != null }
        return listOfNotNull(
            Problem(where, ProblemKind.TOO_MANY_CONDITIONS).takeIf { conditions.size > MAX_CONDITIONS },
            Problem(where, ProblemKind.TOO_MANY_REGEXES).takeIf { patterns.size > MAX_REGEXES },
        ) + patterns.filter { it.pattern!!.length > MAX_REGEX_LENGTH }
            .map { Problem("${it.where}.value", ProblemKind.REGEX_TOO_LONG) }
    }

    private fun destinationProblems(d: Destination, path: String): Sequence<Problem> = sequence {
        suspend fun SequenceScope<Problem>.expect(ok: Boolean, field: String, kind: ProblemKind) {
            if (!ok) yield(Problem(path + field, kind))
        }
        expect(d.id.isNotBlank(), "id", ProblemKind.BAD_ID)
        expect(isName(d.name), "name", ProblemKind.BAD_NAME)
        expect(d.preset in Presets.NAMES, "preset", ProblemKind.BAD_PRESET)
        expect(isAddress(d.url), "url", ProblemKind.BAD_ADDRESS)
        expect(d.method in METHODS, "method", ProblemKind.BAD_METHOD)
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
            expect(WebAddress.isProxyHost(it.host), "proxy.host", ProblemKind.BAD_PROXY)
            expect(it.port in 1..65535, "proxy.port", ProblemKind.BAD_PROXY)
        }
        expect(d.maxText == null || d.maxText > 0, "maxText", ProblemKind.BAD_MAX_TEXT)
    }

    private fun ruleProblems(r: Rule, destinationIds: Set<String>, path: String): Sequence<Problem> = sequence {
        if (r.id.isBlank()) yield(Problem("${path}id", ProblemKind.BAD_ID))
        if (!isName(r.name)) yield(Problem("${path}name", ProblemKind.BAD_NAME))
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
        for (placed in conditions(r, path)) checkCondition(placed)
    }

    private suspend fun SequenceScope<Problem>.checkCondition(placed: Placed) {
        val where = placed.where
        val pattern = placed.pattern
        if (pattern != null && regex.problem(pattern) != null) yield(Problem("$where.value", ProblemKind.BAD_REGEX))
        when (val c = placed.condition) {
            is Condition.SimSlot -> if (c.slot !in SIM_SLOTS) yield(Problem("$where.slot", ProblemKind.BAD_SIM_SLOT))
            is Condition.TimeOfDay -> {
                if (c.fromMinute !in MINUTES) yield(Problem("$where.fromMinute", ProblemKind.BAD_TIME))
                if (c.toMinute !in MINUTES) yield(Problem("$where.toMinute", ProblemKind.BAD_TIME))
            }
            is Condition.FromApp ->
                if (!isPackage(c.packageName)) yield(Problem("$where.package", ProblemKind.BAD_PACKAGE))
            is Condition.Group -> if (placed.depth > MAX_GROUP_DEPTH) yield(Problem(where, ProblemKind.TOO_DEEP))
            is Condition.Sender, is Condition.Body, is Condition.Weekdays -> Unit
        }
    }

    /** A condition and its path. [depth] is the number of groups around it, plus one. */
    private class Placed(val condition: Condition, val where: String, val depth: Int) {
        val pattern: String? = when (condition) {
            is Condition.Sender -> condition.value.takeIf { condition.op == TextOp.REGEX }
            is Condition.Body -> condition.value.takeIf { condition.op == TextOp.REGEX }
            else -> null
        }
    }

    /** Every condition of [r], groups included. Leaves out what is inside a group that is nested too deeply. */
    private fun conditions(r: Rule, path: String): Sequence<Placed> = sequence {
        place(r.condition, "${path}condition", 1)
    }

    private suspend fun SequenceScope<Placed>.place(c: Condition, where: String, depth: Int) {
        yield(Placed(c, where, depth))
        if (c is Condition.Group && depth <= MAX_GROUP_DEPTH) {
            c.items.forEachIndexed { i, item -> place(item, "$where.items[$i]", depth + 1) }
        }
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

    /** True for control characters, line breaks and marks that change the text direction. */
    private fun misleads(c: Char) = c.isISOControl() || c in "\u2028\u2029\u061c\u200e\u200f" ||
        c in '\u202a'..'\u202e' || c in '\u2066'..'\u2069'

    /** Invisible characters alone count as blank. Next to others they are fine: Persian needs U+200C. */
    private fun isName(s: String) =
        s.none(::misleads) && s.any { !it.isWhitespace() && it.category != CharCategory.FORMAT }

    private fun isAddress(url: String) =
        url.none { it.isWhitespace() || misleads(it) } && WebAddress.parse(url) != null

    private fun isHeaderName(name: String) = name.isNotEmpty() && RequestBuilder.headerName(name) == name

    private fun isPackage(s: String) =
        s.isNotEmpty() && s.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it in "_." }

    private fun isJson(s: String) = try {
        Json.parse(s)
        true
    } catch (e: JsonException) {
        false
    }
}
