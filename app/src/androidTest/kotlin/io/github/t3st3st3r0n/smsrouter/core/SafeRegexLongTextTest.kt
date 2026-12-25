package io.github.t3st3st3r0n.smsrouter.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Android's regex engine says "no match" when it runs out of memory for backtracking, and nothing shows the difference.
 * So this makes sure that it does not happen with an SMS.
 */
class SafeRegexLongTextTest {
    @Test fun longestPossibleSmsStillMatches() {
        // 255 parts of 153 characters.
        val body = "xy".repeat(255 * 153 / 2) + "z"
        assertTrue(SafeRegex(10_000).find("^(x|y)*z$", body))
        assertTrue(SafeRegex(10_000).find("^(?:(x)|(y)|(z))*$", body))
    }

    /** If this fails, Android has become better, and the notes about it here and in SafeRegex can go. */
    @Test fun hugeTextIsSilentlyMissed() {
        assertFalse(SafeRegex(10_000).find("^(x|y)*z$", "xy".repeat(500_000) + "z"))
    }
}
