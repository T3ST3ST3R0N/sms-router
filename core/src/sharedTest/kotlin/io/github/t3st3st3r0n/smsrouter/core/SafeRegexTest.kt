package io.github.t3st3st3r0n.smsrouter.core

import java.util.concurrent.TimeUnit
import java.util.regex.PatternSyntaxException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SafeRegexTest {
    // The back-reference turns off a JDK shortcut that makes plain (a+)+$ fast.
    private val slow = "(a+)+\\1$"

    // Long enough for the time limit, but short enough that the stuck threads end and do not slow down other tests.
    private val slowText = "a".repeat(30) + "!"

    @Test fun findsAnywhereInTheText() {
        assertTrue(SafeRegex().find("b+", "abbc"))
        assertFalse(SafeRegex().find("^b", "abbc"))
    }

    @Test fun problemReportsBadPattern() {
        assertNotNull(SafeRegex().problem("("))
        assertNull(SafeRegex().problem("a+"))
    }

    @Test fun badPatternThrows() {
        assertThrows(PatternSyntaxException::class.java) { SafeRegex().find("(", "a") }
    }

    @Test fun refusesASlowPatternForTenMinutes() {
        var now = 0L
        val regex = SafeRegex(100) { now }
        assertThrows(RegexTimeout::class.java) { regex.find(slow, slowText) }

        // "aa" matches quickly, so these throw only because the pattern is refused.
        assertThrows(RegexTimeout::class.java) { regex.find(slow, "aa") }
        now = TimeUnit.MINUTES.toNanos(10) - 1
        assertThrows(RegexTimeout::class.java) { regex.find(slow, "aa") }
        assertTrue("other patterns still work", regex.find("a+", "a"))

        now = TimeUnit.MINUTES.toNanos(10)
        assertTrue(regex.find(slow, "aa"))
    }

    @Test fun stuckThreadIsDaemon() {
        val before = Thread.getAllStackTraces().keys
        assertThrows(RegexTimeout::class.java) { SafeRegex(100).find(slow, slowText) }
        val left = Thread.getAllStackTraces().keys - before
        assertTrue("no thread was left, so this test proves nothing", left.any { it.name == "regex" })
        assertTrue(left.filter { it.name == "regex" }.all { it.isDaemon })
    }

    @Test fun stackOverflowReachesTheCallerWithoutTheText() {
        val e = assertThrows(IllegalStateException::class.java) { SafeRegex(10_000).find("(x|y)*z", "xy".repeat(500_000)) }
        assertEquals("Regex failed: StackOverflowError", e.message)
        assertNull(e.cause)
    }
}
