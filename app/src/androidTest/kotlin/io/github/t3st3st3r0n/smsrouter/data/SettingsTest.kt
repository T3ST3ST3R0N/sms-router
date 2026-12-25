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

    /** Clocks after a flat battery: 1970, 2010 and 2023. */
    private val resetClocks = listOf(5_000L, 1_262_304_000_000, 1_672_531_200_000)

    @Test fun forwardingStartsOnlyOnce() {
        Settings.startForwarding(now)
        Settings.startForwarding(now + DAY)
        assertEquals(now, Settings.forwardingSince)
    }

    @Test fun timesFromAClockThatWasAheadAreCorrected() {
        Settings.forwardingSince = now + 1000 * DAY
        Settings.lastInboxCheck = now + 1000 * DAY
        Settings.correctTimes(now)
        assertEquals(now, Settings.forwardingSince)
        assertEquals("the real time is unknown, so look back far", now - 30 * DAY, Settings.lastInboxCheck)
    }

    @Test fun startingAgainAlsoCorrects() {
        Settings.forwardingSince = now + 1000 * DAY
        Settings.startForwarding(now)
        assertEquals(now, Settings.forwardingSince)
    }

    @Test fun rightTimesStay() {
        Settings.forwardingSince = now - DAY
        Settings.lastInboxCheck = now
        Settings.correctTimes(now)
        assertEquals(now - DAY, Settings.forwardingSince)
        assertEquals(now, Settings.lastInboxCheck)
    }

    @Test fun nothingIsCorrectedBeforeTheFirstRule() {
        Settings.lastInboxCheck = now + DAY
        Settings.correctTimes(now)
        assertEquals(0L, Settings.forwardingSince)
        assertEquals(now + DAY, Settings.lastInboxCheck)
    }

    /** Otherwise the whole inbox would be forwarded as soon as the clock is right again. */
    @Test fun resetClockNeverMovesTimesBack() {
        Settings.forwardingSince = now - DAY
        Settings.lastInboxCheck = now
        for (reset in resetClocks) {
            Settings.correctTimes(reset)
            Settings.startForwarding(reset)
        }
        assertEquals(now - DAY, Settings.forwardingSince)
        assertEquals(now, Settings.lastInboxCheck)
    }

    @Test fun forwardingThatStartsWithAResetClockCountsFromTheRightTime() {
        for (reset in resetClocks) {
            Settings.forwardingSince = 0
            Settings.startForwarding(reset)
            assertTrue("no old message is new enough", Settings.forwardingSince > now)
            Settings.correctTimes(now)
            assertEquals(now, Settings.forwardingSince)
        }
    }

    @Test fun valueThatCouldNotBeSavedIsNotUsed() {
        Settings.keepSentDays = 3
        storage.breakSettings()
        assertThrows(IOException::class.java) { Settings.startForwarding(now) }
        assertThrows(IOException::class.java) { Settings.keepSentDays = 9 }
        storage.repairSettings()
        assertEquals(0L, Settings.forwardingSince)
        assertEquals(3, Settings.keepSentDays)
        Settings.startForwarding(now)
        assertEquals("the next try saves it", now, Settings.forwardingSince)
    }
}
