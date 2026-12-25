package io.github.t3st3st3r0n.smsrouter.core

/** One spelling for senders that mean the same. Letter case stays, so callers must ignore it. */
internal object SenderText {
    /** Removes spaces and dashes from a phone number, and only the outer spaces from any other text. */
    fun normalize(sender: String): String {
        val s = latinDigits(sender)
        val compact = s.filterNot { it.isWhitespace() || it == '-' }
        // A blank text stays blank: an empty one would be "contained" in every sender.
        return if (isNumber(compact)) compact else s.trim().ifEmpty { s }
    }

    /** True for digits with an optional "+" before them. */
    fun isNumber(normalized: String): Boolean {
        val digits = normalized.removePrefix("+")
        return digits.isNotEmpty() && digits.all { it.isDigit() }
    }

    /** Converts Persian, Arabic and any other decimal digits to 0-9. */
    fun latinDigits(s: String): String =
        String(CharArray(s.length) { if (s[it].isDigit()) '0' + s[it].digitToInt() else s[it] })
}
