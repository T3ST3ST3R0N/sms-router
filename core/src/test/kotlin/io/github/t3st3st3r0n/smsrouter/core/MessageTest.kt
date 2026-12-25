package io.github.t3st3st3r0n.smsrouter.core

import java.time.ZoneOffset
import org.junit.Assert.assertFalse
import org.junit.Test

class MessageTest {
    private val message = Message(
        "m1", Source.NOTIFICATION, "private sender", "private contact", "private body", Sim(0, "private label"), 0, 0,
        "com.example.app", "private title",
    )
    private val conditions = TextOp.entries.flatMap {
        listOf(Condition.Sender(it, "private value"), Condition.Body(it, "private value"))
    }
    private val rule = Rule(
        "r1", "private name", true, Source.SMS, Condition.Group(Condition.Mode.ANY, conditions), listOf("d1"),
        textTemplate = "private template",
    )

    @Test fun textFormsHidePersonalData() {
        val results = RuleEngine(ZoneOffset.UTC, SafeRegex()).evaluate(listOf(rule), message.copy(source = Source.SMS))
        for (o in conditions + message + rule + results) {
            assertFalse(o.javaClass.simpleName, o.toString().contains("private"))
        }
    }
}
