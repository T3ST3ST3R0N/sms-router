package io.github.t3st3st3r0n.smsrouter.core

/** What a server's answer means for one delivery. */
sealed interface Verdict {
    data object Accepted : Verdict

    /** The server will never accept this message, so trying again is useless. */
    data class Final(val code: Int) : Verdict

    /** [afterMs] is the delay the server asked for, if any. */
    data class Retry(val code: Int, val afterMs: Long?) : Verdict
}

/** Status codes and ranges separated by commas, such as `200-299,304`. */
object CodeList {
    private val CODES = 100..599

    /** Says what is wrong with [list], or null if it is fine. Check this before saving a destination. */
    fun problem(list: String): String? =
        list.split(',').firstOrNull { range(it) == null }?.let { "Not a status code or range: \"${it.trim()}\"" }

    /** Uses [fallback] if [list] is not valid. */
    internal fun contains(list: String, fallback: IntRange, code: Int): Boolean {
        val ranges = list.split(',').map { range(it) ?: return code in fallback }
        return ranges.any { code in it }
    }

    private fun range(item: String): IntRange? {
        val ends = item.split('-').map { it.trim().toIntOrNull() ?: return null }
        if (ends.size > 2 || ends.any { it !in CODES } || ends.first() > ends.last()) return null
        return ends.first()..ends.last()
    }
}

object Answer {
    private val SECONDS = Regex("""[0-9]+(\.[0-9]+)?""")

    /**
     * [retryAfter] is the `Retry-After` header. If it holds no number of seconds, the delay is read from [body],
     * where Telegram and Discord put it. A list that is not valid counts as its default, so a typo loses no message.
     */
    fun judge(d: Destination, code: Int, retryAfter: String?, body: String): Verdict = when {
        CodeList.contains(d.success, 200..299, code) -> Verdict.Accepted
        CodeList.contains(d.finalFailure, 400..400, code) -> Verdict.Final(code)
        else -> Verdict.Retry(code, headerDelayMs(retryAfter) ?: bodyDelayMs(body))
    }

    /** The header can also be a date, which is ignored: the phone's clock can be wrong. */
    private fun headerDelayMs(header: String?): Long? =
        header?.trim()?.takeIf(SECONDS::matches)?.let { toMs(it.toDouble()) }

    private fun bodyDelayMs(body: String): Long? {
        val answer = try {
            Json.parse(body) as? Map<*, *>
        } catch (e: JsonException) {
            null
        } ?: return null
        val telegram = (answer["parameters"] as? Map<*, *>)?.get("retry_after")
        val seconds = telegram as? Number ?: answer["retry_after"] as? Number
        return seconds?.toDouble()?.takeIf { it >= 0 }?.let(::toMs)
    }

    private fun toMs(seconds: Double): Long = Math.round(seconds * 1000)
}
