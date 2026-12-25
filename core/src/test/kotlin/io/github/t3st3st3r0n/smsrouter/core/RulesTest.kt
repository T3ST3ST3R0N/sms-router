package io.github.t3st3st3r0n.smsrouter.core

import io.github.t3st3st3r0n.smsrouter.core.Condition.Body
import io.github.t3st3st3r0n.smsrouter.core.Condition.FromApp
import io.github.t3st3st3r0n.smsrouter.core.Condition.Group
import io.github.t3st3st3r0n.smsrouter.core.Condition.Mode
import io.github.t3st3st3r0n.smsrouter.core.Condition.Sender
import io.github.t3st3st3r0n.smsrouter.core.Condition.SimSlot
import io.github.t3st3st3r0n.smsrouter.core.Condition.TimeOfDay
import io.github.t3st3st3r0n.smsrouter.core.Condition.Weekdays
import java.time.DayOfWeek
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RulesTest {
    private val zone = ZoneId.of("Asia/Tehran")
    private val engine = RuleEngine(zone, SafeRegex())
    private val everything = Group(Mode.ALL, emptyList())
    private val yes = Body(TextOp.CONTAINS, "hello")
    private val no = Body(TextOp.CONTAINS, "absent")
    private val broken = Body(TextOp.REGEX, "(")

    private fun message(
        body: String = "hello",
        sender: String = "+989120000000",
        contact: String? = null,
        source: Source = Source.SMS,
        sim: Sim? = null,
        receivedAt: Long = 0,
        app: String? = null,
    ) = Message("m1", source, sender, contact, body, sim, 0, receivedAt, app)

    private fun rule(
        condition: Condition,
        id: String = "r1",
        enabled: Boolean = true,
        source: Source = Source.SMS,
        stop: Boolean = false,
        skipCodes: Boolean = true,
    ) = Rule(id, id, enabled, source, condition, listOf("d1"), stopAfterMatch = stop, skipCodes = skipCodes)

    private fun outcome(c: Condition, m: Message = message()) = engine.evaluate(listOf(rule(c)), m).single().outcome
    private fun outcomes(m: Message, vararg rules: Rule) = engine.evaluate(rules.toList(), m).map { it.outcome }
    private fun matches(c: Condition, m: Message = message()) = outcome(c, m) == Outcome.MATCHED
    private fun at(day: Int, hour: Int, minute: Int) =
        LocalDateTime.of(2026, 1, day, hour, minute).atZone(zone).toInstant().toEpochMilli()

    @Test fun emptyRulesMatchNothing() = assertEquals(emptyList<RuleResult>(), engine.evaluate(emptyList(), message()))
    @Test fun emptyAllGroupMatchesEverything() = assertTrue(matches(Group(Mode.ALL, emptyList())))
    @Test fun emptyAnyGroupMatchesNothing() = assertEquals(Outcome.NOT_MATCHED, outcome(Group(Mode.ANY, emptyList())))

    @Test fun exactSenderIgnoresSpacesAndDashesInNumbers() {
        assertTrue(matches(Sender(TextOp.EXACT, "+98 912-000 0000")))
        assertTrue(matches(Sender(TextOp.EXACT, "+989120000000"), message(sender = "+98 912-000 0000")))
        assertTrue(matches(Sender(TextOp.EXACT, "BANK"), message(sender = "bank")))
        assertFalse(matches(Sender(TextOp.EXACT, "+98912000000")))
        assertFalse("spaces count in names", matches(Sender(TextOp.EXACT, "MyBank"), message(sender = "My Bank")))
    }

    @Test fun senderNumberMayUsePersianOrArabicDigits() {
        assertTrue(matches(Sender(TextOp.EXACT, "+۹۸ ۹۱۲-۰۰۰ ۰۰۰۰")))
        assertTrue(matches(Sender(TextOp.EXACT, "+٩٨٩١٢٠٠٠٠٠٠٠")))
        assertTrue(matches(Sender(TextOp.CONTAINS, "۹۱۲ ۰۰۰")))
        assertTrue(matches(Sender(TextOp.CONTAINS, "912"), message(sender = "۰۹۱۲۰۰۰۰۰۰۰")))
        assertTrue(matches(Sender(TextOp.CONTAINS, "۱۲-۳۴"), message(contact = "Shop 12-34")))
        assertFalse(matches(Sender(TextOp.NOT_CONTAINS, "۹۱۲")))
        assertFalse(matches(Sender(TextOp.EXACT, "+۹۸۹۱۲۰۰۰۰۰۰۱")))
    }

    @Test fun senderComparesTheFullNumber() = assertFalse(matches(Sender(TextOp.EXACT, "09120000000")))

    @Test fun senderNameIsTrimmed() {
        assertTrue(matches(Sender(TextOp.EXACT, " bank "), message(sender = "BANK")))
        assertTrue(matches(Sender(TextOp.CONTAINS, "bank "), message(sender = "MyBANK")))
        assertFalse("a blank value is not empty", matches(Sender(TextOp.CONTAINS, " "), message(sender = "BANK")))
    }

    @Test fun senderMatchesContactName() {
        val m = message(contact = "Sara Example")
        assertTrue(matches(Sender(TextOp.EXACT, "sara example"), m))
        assertTrue(matches(Sender(TextOp.CONTAINS, "Sara"), m))
        assertTrue(matches(Sender(TextOp.REGEX, "^Sara"), m))
        assertFalse(matches(Sender(TextOp.EXACT, "Sara Example")))
    }

    @Test fun senderNotContainsChecksBothNames() {
        val m = message(contact = "Sara Example")
        assertFalse(matches(Sender(TextOp.NOT_CONTAINS, "Sara"), m))
        assertFalse(matches(Sender(TextOp.NOT_CONTAINS, "98912"), m))
        assertTrue(matches(Sender(TextOp.NOT_CONTAINS, "Ali"), m))
    }

    @Test fun containsIgnoresCase() {
        assertTrue(matches(Body(TextOp.CONTAINS, "DEPOSIT"), message("New deposit")))
        assertFalse(matches(Body(TextOp.NOT_CONTAINS, "DEPOSIT"), message("New deposit")))
        assertTrue(matches(Sender(TextOp.CONTAINS, "912 000")))
    }

    @Test fun bodyRegexSeesLineBreaksAndTrailingSpaces() {
        assertTrue(matches(Body(TextOp.REGEX, "one\\r\\ntwo {2}\\z"), message("one\r\ntwo  ")))
        assertFalse(matches(Body(TextOp.REGEX, "two\\z"), message("one\r\ntwo  ")))
        assertFalse(matches(Body(TextOp.EXACT, "hello"), message("hello ")))
    }

    @Test fun timeRangeCrossesMidnight() {
        val night = TimeOfDay(22 * 60, 6 * 60)
        assertTrue(matches(night, message(receivedAt = at(1, 23, 30))))
        assertTrue(matches(night, message(receivedAt = at(1, 22, 0))))
        assertTrue(matches(night, message(receivedAt = at(1, 5, 59))))
        assertFalse(matches(night, message(receivedAt = at(1, 6, 0))))
    }

    @Test fun timeRangeWithinOneDay() {
        val work = TimeOfDay(9 * 60, 17 * 60)
        assertTrue(matches(work, message(receivedAt = at(1, 9, 0))))
        assertFalse(matches(work, message(receivedAt = at(1, 17, 0))))
        assertFalse(matches(work, message(receivedAt = at(1, 8, 59))))
    }

    @Test fun weekdayUsesTheZone() {
        // 1 January 2026 is a Thursday. At 01:00 in Tehran it is still Wednesday in UTC.
        val m = message(receivedAt = at(1, 1, 0))
        assertTrue(matches(Weekdays(setOf(DayOfWeek.THURSDAY)), m))
        assertFalse(matches(Weekdays(setOf(DayOfWeek.WEDNESDAY)), m))
    }

    @Test fun simSlot() {
        assertTrue(matches(SimSlot(1), message(sim = Sim(1, null))))
        assertFalse(matches(SimSlot(1), message(sim = Sim(0, null))))
        assertFalse(matches(SimSlot(0), message(sim = null)))
    }

    @Test fun nestedGroups() {
        val c = Group(Mode.ALL, listOf(Sender(TextOp.EXACT, "SHOP"), Group(Mode.NONE, listOf(Body(TextOp.CONTAINS, "ad")))))
        assertTrue(matches(c, message("Your parcel is here", sender = "SHOP")))
        assertFalse(matches(c, message("An ad for you", sender = "SHOP")))
        assertFalse(matches(c, message("Your parcel is here", sender = "OTHER")))
    }

    @Test fun disabledRuleIsSkipped() {
        val r = engine.evaluate(listOf(rule(everything, enabled = false, stop = true), rule(everything)), message())
        assertEquals(listOf(Outcome.NOT_MATCHED, Outcome.MATCHED), r.map { it.outcome })
        assertEquals(emptyList<Trace>(), r[0].trace)
    }

    @Test fun stopAfterMatchMarksLaterRulesNotReached() {
        val r = engine.evaluate(listOf(rule(no, "a", stop = true), rule(yes, "b", stop = true), rule(yes, "c")), message())
        assertEquals(listOf("a", "b", "c"), r.map { it.rule.id })
        assertEquals(listOf(Outcome.NOT_MATCHED, Outcome.MATCHED, Outcome.NOT_REACHED), r.map { it.outcome })
        assertEquals(emptyList<Trace>(), r[2].trace)
    }

    @Test fun skippedCodeDoesNotStopLaterRules() {
        val m = message("Your code is 482913")
        assertEquals(
            listOf(Outcome.SKIPPED_CODE, Outcome.MATCHED),
            outcomes(m, rule(everything, stop = true), rule(everything, skipCodes = false)),
        )
    }

    @Test fun codeThatDoesNotMatchIsNotSkipped() =
        assertEquals(Outcome.NOT_MATCHED, outcome(no, message("Your code is 482913")))

    @Test fun smsRuleIgnoresNotifications() {
        val m = message(source = Source.NOTIFICATION, app = "com.example.chat")
        val r = engine.evaluate(listOf(rule(everything), rule(FromApp("com.example.chat"), source = Source.NOTIFICATION)), m)
        assertEquals(listOf(Outcome.NOT_MATCHED, Outcome.MATCHED), r.map { it.outcome })
        assertEquals(emptyList<Trace>(), r[0].trace)
        assertEquals(listOf(Outcome.NOT_MATCHED), outcomes(m, rule(FromApp("com.example"), source = Source.NOTIFICATION)))
    }

    @Test fun slowRegexGivesErrorAndOtherRulesStillRun() {
        val m = message("a".repeat(40) + "!")
        // The back-reference turns off a JDK shortcut that makes plain (a+)+$ fast.
        val slow = Body(TextOp.REGEX, "(a+)+\\1$")
        val start = System.nanoTime()
        val r = engine.evaluate(listOf(rule(slow, stop = true), rule(everything)), m)
        assertTrue(System.nanoTime() - start < 2_000_000_000)
        assertEquals(listOf(Outcome.ERROR, Outcome.MATCHED), r.map { it.outcome })
        val error = r[0].trace.single().error
        assertNotNull(error)
        assertFalse(error!!.contains("aaa"))
    }

    @Test fun badRegexIsAnError() = assertEquals(Outcome.ERROR, outcome(broken))

    @Test fun errorCountsOnlyWhenItCouldChangeTheResult() {
        assertEquals(Outcome.ERROR, outcome(Group(Mode.ANY, listOf(broken, no))))
        assertEquals(Outcome.MATCHED, outcome(Group(Mode.ANY, listOf(broken, yes))))
        assertEquals(Outcome.ERROR, outcome(Group(Mode.ALL, listOf(broken, yes))))
        assertEquals(Outcome.NOT_MATCHED, outcome(Group(Mode.ALL, listOf(broken, no))))
        assertEquals(Outcome.ERROR, outcome(Group(Mode.NONE, listOf(broken, no))))
        assertEquals(Outcome.NOT_MATCHED, outcome(Group(Mode.NONE, listOf(broken, yes))))
        assertEquals("errors pass through groups", Outcome.ERROR, outcome(Group(Mode.NONE, listOf(Group(Mode.ANY, listOf(broken))))))
    }

    @Test fun traceStopsAtTheDecidingCondition() {
        val c = Group(Mode.ALL, listOf(yes, no, broken))
        val r = engine.evaluate(listOf(rule(c)), message()).single()
        assertEquals(listOf(Trace(yes, true, null), Trace(no, false, null), Trace(c, false, null)), r.trace)
        assertNull(r.trace.last().error)
    }
}
