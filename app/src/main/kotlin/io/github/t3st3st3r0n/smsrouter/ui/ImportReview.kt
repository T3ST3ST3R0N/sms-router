package io.github.t3st3st3r0n.smsrouter.ui

import io.github.t3st3st3r0n.smsrouter.core.Condition
import io.github.t3st3st3r0n.smsrouter.core.TextOp

// Display control codes as text before adding our own directional isolates.
internal fun visible(value: String): String = buildString {
    var i = 0
    while (i < value.length) {
        val cp = value.codePointAt(i)
        i += Character.charCount(cp)
        if (Character.isISOControl(cp) || Character.getType(cp) == Character.FORMAT.toInt() ||
            (cp != 32 && (Character.isSpaceChar(cp) || Character.isWhitespace(cp))) ||
            cp in 0xFE00..0xFE0F || cp in 0xE0100..0xE01EF || cp in 0x115F..0x1160 ||
            cp == 0x034F || cp == 0x2800 || cp == 0x3164 || cp == 0xFFA0) {
            append("[U+").append(cp.toString(16).uppercase().padStart(4, '0')).append(']')
        } else appendCodePoint(cp)
    }
}

internal fun Condition.forReview(): Condition = when (this) {
    is Condition.Sender -> copy(value = visible(value))
    is Condition.Body -> copy(value = visible(value))
    is Condition.Group -> copy(items = items.map { it.forReview() })
    else -> this
}

// Only structural certainties, never execute a supplied pattern during review.
private fun textMatch(op: TextOp, value: String): Boolean? = when {
    value.isNotEmpty() || op == TextOp.EXACT -> null
    else -> op != TextOp.NOT_CONTAINS
}

internal fun Condition.constantMatch(): Boolean? = when (this) {
    is Condition.Body -> textMatch(op, value)
    is Condition.Sender -> textMatch(op, value)
    is Condition.TimeOfDay -> if (fromMinute == toMinute) true else null
    is Condition.Weekdays -> when (days.size) { 0 -> false; 7 -> true; else -> null }
    is Condition.Group -> {
        val values = items.map { it.constantMatch() }
        val deciding = mode != Condition.Mode.ALL
        when {
            deciding in values -> mode == Condition.Mode.ANY
            null in values -> null
            else -> mode != Condition.Mode.ANY
        }
    }
    else -> null
}
