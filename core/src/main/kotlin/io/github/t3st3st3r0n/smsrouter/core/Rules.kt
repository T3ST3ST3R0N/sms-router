package io.github.t3st3st3r0n.smsrouter.core

import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import java.util.regex.PatternSyntaxException

enum class TextOp { EXACT, CONTAINS, NOT_CONTAINS, REGEX }

// Log and exception text can include toString, so here it never shows names, numbers or searched text.

/** Text comparisons ignore case, except [TextOp.REGEX], where the pattern decides. */
sealed interface Condition {
    /** Compares both the number and the contact name. */
    data class Sender(val op: TextOp, val value: String) : Condition {
        override fun toString() = "Sender($op)"
    }

    data class Body(val op: TextOp, val value: String) : Condition {
        override fun toString() = "Body($op)"
    }

    data class SimSlot(val slot: Int) : Condition

    /**
     * Minutes since midnight. [fromMinute] is included and [toMinute] is not. The range may cross midnight,
     * and two equal values mean the whole day.
     */
    data class TimeOfDay(val fromMinute: Int, val toMinute: Int) : Condition

    data class Weekdays(val days: Set<DayOfWeek>) : Condition

    data class FromApp(val packageName: String) : Condition

    data class Group(val mode: Mode, val items: List<Condition>) : Condition

    enum class Mode { ANY, ALL, NONE }
}

data class Rule(
    val id: String,
    val name: String,
    val enabled: Boolean,
    val source: Source,
    val condition: Condition,
    val destinationIds: List<String>,
    val textTemplate: String = "{{body}}",
    val stopAfterMatch: Boolean = false,
    val skipCodes: Boolean = true,
) {
    override fun toString() = "Rule(id=$id, source=$source)"
}

/** The result of one condition. [error] says why it could not be checked, and never quotes the message. */
data class Trace(val condition: Condition, val matched: Boolean, val error: String?, val refused: Boolean = false)

/**
 * [trace] lists the conditions that were checked, each group after its items, so the rule's own condition is last.
 * Items after the one that decided their group are not checked.
 */
data class RuleResult(val rule: Rule, val outcome: Outcome, val trace: List<Trace>)

enum class Outcome { MATCHED, NOT_MATCHED, SKIPPED_CODE, NOT_REACHED, ERROR }

class RuleEngine(val zone: ZoneId, val regex: SafeRegex) {
    /** Returns one result per rule, in the same order. */
    fun evaluate(rules: List<Rule>, m: Message): List<RuleResult> {
        var stopped = false
        return rules.map { rule ->
            val trace = ArrayList<Trace>()
            val outcome = when {
                !rule.enabled || rule.source != m.source -> Outcome.NOT_MATCHED
                stopped -> Outcome.NOT_REACHED
                else -> outcome(rule, m, trace)
            }
            if (outcome == Outcome.MATCHED && rule.stopAfterMatch) stopped = true
            RuleResult(rule, outcome, trace)
        }
    }

    private fun outcome(rule: Rule, m: Message, trace: MutableList<Trace>): Outcome {
        val result = check(rule.condition, m, trace)
        return when {
            result.error != null -> Outcome.ERROR
            !result.matched -> Outcome.NOT_MATCHED
            rule.skipCodes && OneTimeCode.looksLikeCode(m.body) -> Outcome.SKIPPED_CODE
            else -> Outcome.MATCHED
        }
    }

    private fun check(c: Condition, m: Message, trace: MutableList<Trace>): Trace {
        val result = if (c is Condition.Group) {
            checkGroup(c, m, trace)
        } else {
            try {
                Trace(c, matches(c, m), null)
            } catch (e: RegexTimeout) {
                Trace(c, false, e.message, e.refused)
            } catch (e: PatternSyntaxException) {
                Trace(c, false, "Bad regex")
            } catch (e: IllegalStateException) {
                Trace(c, false, e.message)
            }
        }
        trace += result
        return result
    }

    /** One item can decide a group alone. An error counts only when no item did. */
    private fun checkGroup(group: Condition.Group, m: Message, trace: MutableList<Trace>): Trace {
        val deciding = group.mode != Condition.Mode.ALL
        var error: String? = null
        for (item in group.items) {
            val result = check(item, m, trace)
            if (result.error != null) {
                error = error ?: result.error
            } else if (result.matched == deciding) {
                return Trace(group, group.mode == Condition.Mode.ANY, null)
            }
        }
        return Trace(group, error == null && group.mode != Condition.Mode.ANY, error)
    }

    private fun matches(c: Condition, m: Message): Boolean = when (c) {
        is Condition.Sender -> senderMatches(c, listOfNotNull(m.sender, m.contact))
        is Condition.Body -> when (c.op) {
            TextOp.EXACT -> m.body.equals(c.value, ignoreCase = true)
            TextOp.CONTAINS -> m.body.contains(c.value, ignoreCase = true)
            TextOp.NOT_CONTAINS -> !m.body.contains(c.value, ignoreCase = true)
            TextOp.REGEX -> regex.find(c.value, m.body)
        }
        is Condition.SimSlot -> m.sim?.slot == c.slot
        is Condition.TimeOfDay -> {
            val time = received(m)
            val minute = time.hour * 60 + time.minute
            if (c.fromMinute < c.toMinute) {
                minute >= c.fromMinute && minute < c.toMinute
            } else {
                minute >= c.fromMinute || minute < c.toMinute
            }
        }
        is Condition.Weekdays -> received(m).dayOfWeek in c.days
        is Condition.FromApp -> m.app == c.packageName
        is Condition.Group -> error("Groups are handled in checkGroup")
    }

    private fun senderMatches(c: Condition.Sender, names: List<String>): Boolean = when (c.op) {
        TextOp.EXACT -> names.any { SenderText.normalize(it).equals(SenderText.normalize(c.value), ignoreCase = true) }
        TextOp.CONTAINS -> names.any { containsNumberOrText(it, c.value) }
        TextOp.NOT_CONTAINS -> names.none { containsNumberOrText(it, c.value) }
        TextOp.REGEX -> names.any { regex.find(c.value, it) }
    }

    /** The first check finds a part of a name that has spaces or dashes, such as "12-34". */
    private fun containsNumberOrText(name: String, value: String) =
        SenderText.latinDigits(name).contains(SenderText.latinDigits(value), ignoreCase = true) ||
            SenderText.normalize(name).contains(SenderText.normalize(value), ignoreCase = true)

    private fun received(m: Message) = Instant.ofEpochMilli(m.receivedAt).atZone(zone)
}
