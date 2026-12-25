package io.github.t3st3st3r0n.smsrouter.core

import org.junit.Assert.assertEquals
import org.junit.Test

class RetryPolicyTest {
    private fun seconds(failedAttempts: Int, serverAskedMs: Long? = null) =
        RetryPolicy.delayMs(failedAttempts, serverAskedMs) / 1000.0

    @Test fun doublesFromTenSecondsToOneHour() {
        val expected = mapOf(1 to 10.0, 2 to 20.0, 3 to 40.0, 9 to 2560.0, 10 to 3600.0, 1000 to 3600.0)
        assertEquals(expected, expected.mapValues { seconds(it.key) })
    }

    @Test fun anyAttemptCountIsSafe() {
        for (n in listOf(0, -1, Int.MIN_VALUE)) assertEquals(10.0, seconds(n), 0.0)
        for (n in listOf(33, 65, Int.MAX_VALUE)) assertEquals(3600.0, seconds(n), 0.0)
    }

    @Test fun serverDelayWinsWhenLonger() {
        assertEquals(30.0, seconds(1, 30_000), 0.0)
        assertEquals(40.0, seconds(3, 30_000), 0.0)
        assertEquals(3600.0, seconds(1, 3_600_001), 0.0)
        assertEquals(3600.0, seconds(1, Long.MAX_VALUE), 0.0)
    }

    @Test fun negativeServerDelayIsIgnored() = assertEquals(10.0, seconds(1, Long.MIN_VALUE), 0.0)
}
