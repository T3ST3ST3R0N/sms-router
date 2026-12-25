package io.github.t3st3st3r0n.smsrouter.core

/**
 * Guesses whether a text carries a one-time code. Losing a real message is worse than forwarding a code,
 * so only the known forms below count, and anything else is "no".
 */
object OneTimeCode {
    private const val NUMBER = "([0-9۰-۹٠-٩]{4,8})"

    private const val KIND = "(?:verification|log[ -]?in|sign[ -]?in|security|authentication|activation|one[ -]?time|otp)"
    private const val PERSIAN_KIND =
        "(?:ورود|پویا|تایید|تأیید|تائید|فعال ?سازی|یک ?بار ?مصرف|عبور|دوم|امنیتی|احراز هویت)"

    /** Clear enough alone. A bare "code" is not: it can be a booking code or a transaction code. */
    private const val KEYWORD =
        "(?:$KIND code|your code|otp|password|رمز(?: $PERSIAN_KIND)*(?: شما)?|کد(?: $PERSIAN_KIND)+(?: شما)?|کد شما)"

    /** A bare "code" counts only at the start of a sentence and with a colon or "is", as in "Code: 482913". */
    private const val BARE_CODE = "(?:^|[.!?؟\\n]) *(?:code|کد)(?= is| ?:)"

    /** "Your login code is 482913". The number may be on a later line. */
    private val KEYWORD_FIRST = Regex("(?:(?<!\\p{L})$KEYWORD|$BARE_CODE)(?!\\p{L})(?: is)?([ \\n:=#(\"-]{0,10})$NUMBER")

    /** "482913 is your login code", with up to three other words, such as the name of a service. */
    private val NUMBER_FIRST = Regex("$NUMBER is your (?:code|(?:[\\p{L}-]+ ){0,3}(?:$KIND code|otp|password))(?!\\p{L})")

    /** Between two digits, these make one longer number, date or time. */
    private const val SEPARATORS = ".,:/'٬٫،"

    private val CURRENCIES = setOf("rial", "rials", "irr", "toman", "tomans", "usd", "eur", "gbp", "ریال", "تومان")
    private const val CURRENCY_SIGNS = "$€£"

    fun looksLikeCode(body: String): Boolean {
        val s = normalize(body)
        return KEYWORD_FIRST.findAll(s).any {
            val number = it.groups[2]!!.range
            isCodeNumber(s, number) && (!isLooseLink(it.groupValues[1]) || endsLine(s, number))
        } || NUMBER_FIRST.findAll(s).any { isCodeNumber(s, it.groups[1]!!.range) }
    }

    /**
     * Lower case, single spaces and Persian letters where senders use the similar Arabic ones.
     * Invisible characters, such as the joiner inside Persian words, become spaces too.
     */
    private fun normalize(body: String): String {
        val out = StringBuilder(body.length)
        for (c in body) {
            when {
                c == '\n' || c == '\r' -> out.append('\n')
                c.isWhitespace() || c.category == CharCategory.FORMAT -> if (!out.endsWith(' ')) out.append(' ')
                c == 'ك' -> out.append('ک')
                c == 'ي' -> out.append('ی')
                else -> out.append(c.lowercaseChar())
            }
        }
        return out.toString()
    }

    /** A line break or a spaced dash may start a new sentence, so the number after it can be about something else. */
    private fun isLooseLink(gap: String) = '\n' in gap || ('-' in gap && ' ' in gap)

    private fun isCodeNumber(s: String, number: IntRange) = isStandalone(s, number) && !isAmount(s, number)

    private fun isStandalone(s: String, number: IntRange): Boolean =
        !joins(s.getOrNull(number.first - 1), s.getOrNull(number.first - 2)) &&
            !joins(s.getOrNull(number.last + 1), s.getOrNull(number.last + 2))

    /** True if [next], beside a number, makes it part of something longer. [beyond] is the character after that. */
    private fun joins(next: Char?, beyond: Char?): Boolean = when {
        next == null -> false
        next.isLetterOrDigit() || next == '*' || next == '_' || next == '+' -> true
        // "G-482913" is a code, but "-50000" is an amount.
        next == '-' -> beyond == null || !beyond.isLetter()
        else -> next in SEPARATORS && beyond != null && beyond.isDigit()
    }

    private fun isAmount(s: String, number: IntRange): Boolean {
        val before = s.substring(0, number.first).trimEnd()
        val after = s.substring(number.last + 1).trimStart()
        return before.lastOrNull().let { it != null && it in CURRENCY_SIGNS } ||
            after.firstOrNull().let { it != null && it in CURRENCY_SIGNS } ||
            after.takeWhile { it.isLetter() } in CURRENCIES
    }

    /** True if no word or other number follows on the same line. */
    private fun endsLine(s: String, number: IntRange) =
        s.substring(number.last + 1).substringBefore('\n').none { it.isLetterOrDigit() }
}
