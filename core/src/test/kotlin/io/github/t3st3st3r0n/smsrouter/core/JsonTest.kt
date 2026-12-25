package io.github.t3st3st3r0n.smsrouter.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test

class JsonTest {
    @Test fun keepsExactText() { val s = "واریز\n 1,500 \t \u200c "; assertEquals(s, Json.parse(Json.write(s))) }
    @Test fun escapesControlAndQuotes() = assertEquals("\"a\\\"\\\\\\n\\u0001\"", Json.write("a\"\\\n\u0001"))
    @Test fun escapesLoneSurrogate() = assertEquals("\"\\ud83d\"", Json.write("\ud83d"))
    @Test fun keepsKeyOrder() = assertEquals("""{"b":1,"a":[true,null]}""", Json.write(Json.parse("""{"b":1,"a":[true,null]}""")))
    @Test fun refusesTrailingText() { assertThrows(JsonException::class.java) { Json.parse("{} x") } }
    @Test fun refusesDeepNesting() { assertThrows(JsonException::class.java) { Json.parse("[".repeat(33) + "]".repeat(33)) } }

    @Test fun acceptsNestingAtTheLimit() {
        val s = "[".repeat(32) + "]".repeat(32)
        assertEquals(s, Json.write(Json.parse(s)))
    }

    @Test fun refusesToWriteDeepNesting() {
        var v: Any? = null
        repeat(33) { v = listOf(v) }
        assertThrows(IllegalArgumentException::class.java) { Json.write(v) }
    }

    @Test fun keepsPairsAndLoneSurrogates() {
        assertEquals("\"\ud83d\ude00\"", Json.write("\ud83d\ude00"))
        val s = "\ude00\ud83d\ud83d\ude00\ud83d"
        assertEquals(s, Json.parse(Json.write(s)))
    }

    @Test fun readsEveryEscape() = assertEquals("\"\\/\b\u000c\n\r\t\u0633A", Json.parse(""""\"\\\/\b\f\n\r\t\u0633\u0041""""))

    @Test fun readsNumbers() {
        assertEquals(
            listOf(0L, -12L, Long.MAX_VALUE, 1.5, -0.02, 1000.0),
            Json.parse(" [0, -12, 9223372036854775807, 1.5, -2e-2, 1E+3]\r\n"),
        )
        // Too large for a Long, so it is kept as the nearest Double.
        assertEquals(1e19, Json.parse("10000000000000000000"))
    }

    @Test fun writesNumbers() {
        assertEquals("""[1,2,1.5]""", Json.write(listOf(1, 2L, 1.5)))
        assertThrows(IllegalArgumentException::class.java) { Json.write(Double.NaN) }
        assertThrows(IllegalArgumentException::class.java) { Json.write(Double.POSITIVE_INFINITY) }
    }

    @Test fun readsEmptyContainers() = assertEquals("""{"a":{},"b":[]}""", Json.write(Json.parse(""" { "a" : { } , "b" : [ ] } """)))

    @Test fun refusesBadInput() {
        val bad = listOf(
            "", " ", "nul", "True", "[1,]", "[1 2]", "[", "{", "{\"a\"}", "{\"a\":1,}", "{a:1}", "{1:1}", "]",
            "01", "+1", "-", "1.", ".5", "1e", "1e999", "NaN", "0x1", "\u06f1", "1\u06f1",
            "\"a", "\"\\", "\"\\x\"", "\"\\u12\"", "\"\\u+123\"", "\"\\u00\u06f1\u06f1\"", "\"a\nb\"", "'a'",
        )
        for (s in bad) assertThrows("accepted: $s", JsonException::class.java) { Json.parse(s) }
    }

    @Test fun errorGivesPositionButNoContent() {
        val e = assertThrows(JsonException::class.java) { Json.parse("""{"secret":hidden}""") }
        assertEquals(10, e.position)
        assertFalse(e.message!!.contains("hidden") || e.message!!.contains("secret"))
    }

    @Test fun refusesToWriteUnknownTypes() {
        val e = assertThrows(IllegalArgumentException::class.java) { Json.write(StringBuilder("hidden")) }
        assertFalse(e.message!!.contains("hidden"))
        assertThrows(IllegalArgumentException::class.java) { Json.write(mapOf(1 to "a")) }
    }

    @Test fun refusesRepeatedKeys() {
        val bad = listOf("""{"a":1,"a":1}""", """{"a":1,"b":2,"\u0061":3}""", """[{"b":{"a":null,"a":1}}]""")
        for (s in bad) assertThrows("accepted: $s", JsonException::class.java) { Json.parse(s) }
        assertEquals("""{"a":{"a":1},"A":2}""", Json.write(Json.parse("""{"a":{"a":1},"A":2}""")))
    }

    @Test fun minusZeroBecomesZero() = assertEquals("0", Json.write(Json.parse("-0")))
}
