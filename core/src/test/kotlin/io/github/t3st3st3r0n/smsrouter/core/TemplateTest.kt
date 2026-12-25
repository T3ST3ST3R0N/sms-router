package io.github.t3st3st3r0n.smsrouter.core

import org.junit.Assert.assertEquals
import org.junit.Test

class TemplateTest {
    private val values = mapOf("body" to "{{sender}} \$1 \\", "sender" to "Bank", "title" to "")

    @Test fun replacesKnownNames() = assertEquals("Bank: , Bank", Template.render("{{sender}}: {{title}}, {{sender}}", values))

    @Test fun insertedValuesAreNotExpanded() = assertEquals("{{sender}} \$1 \\ Bank", Template.render("{{body}} {{sender}}", values))

    @Test fun valuesCannotCombineIntoAVariable() =
        assertEquals("{{sender}}", Template.render("{{{a}}sender}}", mapOf("a" to "{", "sender" to "Bank")))

    @Test fun unknownNamesStayAsWritten() {
        for (t in listOf("{{nope}}", "{{Sender}}", "{sender}", "{{}}", "{{sender", " \n")) {
            assertEquals(t, Template.render(t, values))
        }
    }

    @Test fun onlyValuesAreEncoded() = assertEquals("a<BANK>", Template.render("a{{sender}}", values) { "<${it.uppercase()}>" })
}
