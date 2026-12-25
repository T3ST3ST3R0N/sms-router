package io.github.t3st3st3r0n.smsrouter.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

/** Only for the JVM: Android's regex engine does not report this. SafeRegexLongTextTest in the app covers Android. */
class SafeRegexOverflowTest {
    @Test fun stackOverflowReachesTheCallerWithoutTheText() {
        val e = assertThrows(IllegalStateException::class.java) { SafeRegex(10_000).find("(x|y)*z", "xy".repeat(500_000)) }
        assertEquals("Regex failed: StackOverflowError", e.message)
        assertNull(e.cause)
    }
}
