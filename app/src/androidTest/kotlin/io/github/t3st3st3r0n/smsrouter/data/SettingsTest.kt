package io.github.t3st3st3r0n.smsrouter.data

import io.github.t3st3st3r0n.smsrouter.data.TestStorage.Companion.DAY
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class SettingsTest {
    @get:Rule val storage = TestStorage()

    /** A clock that can be right. */
    private val now = System.currentTimeMillis()

    /** Shows that the clock is not behind. */
    private val newestSms = now - DAY

    /** Clocks after a flat battery: 1970, 2010 and 2023. */
    private val resetClocks = listOf(5_000L, 1_262_304_000_000, 1_672_531_200_000)

    @Test fun forwardingStartsOnlyOnce() {
        Settings.startForwarding(now, newestSms)
        Settings.startForwarding(now + DAY, newestSms)
        assertEquals(now, Settings.forwardingSince)
    }

    @Test fun timesFromAClockThatWasAheadAreCorrected() {
        Settings.forwardingSince = now + 1000 * DAY
        Settings.lastInboxCheck = now + 1000 * DAY
        Settings.correctTimes(now, newestSms)
        assertEquals(now, Settings.forwardingSince)
        assertEquals("the real time is unknown, so look back far", now - 30 * DAY, Settings.lastInboxCheck)
    }

    @Test fun startingAgainAlsoCorrects() {
        Settings.forwardingSince = now + 1000 * DAY
        Settings.startForwarding(now, newestSms)
        assertEquals(now, Settings.forwardingSince)
    }

    @Test fun rightTimesStay() {
        Settings.forwardingSince = now - DAY
        Settings.lastInboxCheck = now
        Settings.correctTimes(now, newestSms)
        assertEquals(now - DAY, Settings.forwardingSince)
        assertEquals(now, Settings.lastInboxCheck)
    }

    @Test fun nothingIsCorrectedBeforeTheFirstRule() {
        Settings.lastInboxCheck = now + DAY
        Settings.correctTimes(now, newestSms)
        assertEquals(0L, Settings.forwardingSince)
        assertEquals(now + DAY, Settings.lastInboxCheck)
    }

    /** Otherwise the whole inbox would be forwarded as soon as the clock is right again. */
    @Test fun resetClockNeverMovesTimesBack() {
        Settings.forwardingSince = now - DAY
        Settings.lastInboxCheck = now
        for (reset in resetClocks) {
            Settings.correctTimes(reset, newestSms)
            Settings.startForwarding(reset, newestSms)
        }
        assertEquals(now - DAY, Settings.forwardingSince)
        assertEquals(now, Settings.lastInboxCheck)
    }

    @Test fun forwardingThatStartsWithAResetClockCountsFromTheRightTime() {
        for (reset in resetClocks) {
            Settings.forwardingSince = 0
            Settings.startForwarding(reset, newestSms)
            assertTrue("no old message is new enough", Settings.forwardingSince > now)
            Settings.correctTimes(now, newestSms)
            assertEquals(now, Settings.forwardingSince)
        }
    }

    @Test fun clockBehindTheNewestSmsMovesNothing() {
        Settings.forwardingSince = now + 100 * DAY
        Settings.lastInboxCheck = now + 101 * DAY
        Settings.correctTimes(now, now + DAY + 1)
        assertEquals(now + 100 * DAY, Settings.forwardingSince)
        assertEquals(now + 101 * DAY, Settings.lastInboxCheck)
        Settings.correctTimes(now, now + DAY)
        assertEquals("one day is no evidence", now, Settings.forwardingSince)
    }

    @Test fun withoutAnySmsNothingMoves() {
        Settings.forwardingSince = now + 100 * DAY
        Settings.lastInboxCheck = now + 101 * DAY
        Settings.correctTimes(now, null)
        assertEquals(now + 100 * DAY, Settings.forwardingSince)
        assertEquals(now + 101 * DAY, Settings.lastInboxCheck)
    }

    @Test fun forwardingThatStartsWithAClockBehindWaits() {
        Settings.startForwarding(now, now + 100 * DAY)
        assertTrue(Settings.forwardingSince > now + 100 * DAY)
        Settings.correctTimes(now + 101 * DAY, now + 100 * DAY)
        assertEquals(now + 101 * DAY, Settings.forwardingSince)
    }

    @Test fun firstRuleNeedsNoSms() {
        Settings.startForwarding(now, null)
        assertEquals(now, Settings.forwardingSince)
    }

    @Test fun valueThatCouldNotBeSavedIsNotUsed() {
        Settings.keepSentDays = 3
        storage.breakSettings()
        assertThrows(IOException::class.java) { Settings.startForwarding(now, newestSms) }
        assertThrows(IOException::class.java) { Settings.keepSentDays = 9 }
        storage.repairSettings()
        assertEquals(0L, Settings.forwardingSince)
        assertEquals(3, Settings.keepSentDays)
        Settings.startForwarding(now, newestSms)
        assertEquals("the next try saves it", now, Settings.forwardingSince)
    }
}
