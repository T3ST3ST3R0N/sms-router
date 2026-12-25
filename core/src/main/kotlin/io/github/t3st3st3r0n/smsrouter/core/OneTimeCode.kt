package io.github.t3st3st3r0n.smsrouter.core

/**
 * Guesses whether a text carries a one-time code. Losing a real message is worse than forwarding a code,
 * so every doubtful case is "no".
 */
object OneTimeCode {
    private val KEYWORDS = setOf("code", "otp", "verification", "password", "کد", "رمز")

    /** Next to a keyword, these mean another kind of code, such as the tracking code of a bank transfer. */
    private val OTHER_KINDS = setOf(
        "tracking", "reference", "order", "discount", "promo", "postal", "zip", "area", "country", "branch", "error",
        "پیگیری", "رهگیری", "مرجع", "سفارش", "تخفیف", "پستی", "ملی", "شعبه",
    )
    private val CURRENCIES = setOf("rial", "rials", "irr", "toman", "tomans", "usd", "eur", "gbp", "ریال", "تومان")
    private const val CURRENCY_SIGNS = "$€£"

    /** Between two digits, these make one longer number, date or time. */
    private const val SEPARATORS = ".,:/'٬٫،"

    private val SENTENCE_END = Regex("[\\r\\n]+|[.!?؟]+(?=\\s|$)")

    /**
     * True if a sentence has both a keyword and a standalone number of 4 to 8 digits,
     * or if the number is alone on the line after a sentence with a keyword.
     */
    fun looksLikeCode(body: String): Boolean {
        var keywordBefore = false
        // Some senders use the Arabic forms of these two Persian letters.
        for (part in body.replace('ك', 'ک').replace('ي', 'ی').split(SENTENCE_END)) {
            if (part.isBlank()) continue
            val keyword = hasKeyword(part)
            if ((keyword || keywordBefore && part.none { it.isLetter() }) && hasCodeNumber(part)) return true
            keywordBefore = keyword
        }
        return false
    }

    private fun hasKeyword(s: String) = runs(s) { it.isLetter() }.any {
        s.substring(it).lowercase() in KEYWORDS && wordBefore(s, it.first) !in OTHER_KINDS && wordAfter(s, it.last) !in OTHER_KINDS
    }

    private fun hasCodeNumber(s: String) = runs(s, ::isDigit).any {
        it.last - it.first in 3..7 && isStandalone(s, it) && !isAmount(s, it)
    }

    private fun isStandalone(s: String, number: IntRange): Boolean {
        val before = s.getOrNull(number.first - 1)
        val after = s.getOrNull(number.last + 1)
        return !joins(before, s.getOrNull(number.first - 2)) && !joins(after, s.getOrNull(number.last + 2))
    }

    /** True if [next], beside a number, makes it part of something longer. [beyond] is the character after that. */
    private fun joins(next: Char?, beyond: Char?): Boolean = when {
        next == null -> false
        next.isLetterOrDigit() || next == '*' || next == '_' || next == '+' -> true
        // "G-482913" is a code, but "-50000" is an amount.
        next == '-' -> beyond == null || !beyond.isLetter()
        else -> next in SEPARATORS && beyond != null && beyond.isDigit()
    }

    private fun isAmount(s: String, number: IntRange): Boolean =
        listOf(s.substring(0, number.first).trimEnd().lastOrNull(), s.substring(number.last + 1).trimStart().firstOrNull())
            .any { it != null && it in CURRENCY_SIGNS } ||
            wordBefore(s, number.first) in CURRENCIES || wordAfter(s, number.last) in CURRENCIES

    /** The word that ends just before [index], with only spaces between. */
    private fun wordBefore(s: String, index: Int) =
        s.substring(0, index).trimEnd().takeLastWhile { it.isLetter() }.lowercase()

    /** The word that starts just after [index], with only spaces between. */
    private fun wordAfter(s: String, index: Int) =
        s.substring(index + 1).trimStart().takeWhile { it.isLetter() }.lowercase()

    // Not Char.isDigit, which also accepts digits of scripts no code is sent in.
    private fun isDigit(c: Char) = c in '0'..'9' || c in '۰'..'۹' || c in '٠'..'٩'

    /** Every longest stretch of characters that pass [test]. */
    private fun runs(s: String, test: (Char) -> Boolean): List<IntRange> {
        val found = ArrayList<IntRange>()
        var i = 0
        while (i < s.length) {
            val start = i
            while (i < s.length && test(s[i])) i++
            if (i > start) found += start until i else i++
        }
        return found
    }
}
