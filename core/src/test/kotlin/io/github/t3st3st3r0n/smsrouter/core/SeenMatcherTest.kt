package io.github.t3st3st3r0n.smsrouter.core

import io.github.t3st3st3r0n.smsrouter.core.Origin.BROADCAST
import io.github.t3st3st3r0n.smsrouter.core.Origin.INBOX
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SeenMatcherTest {
    private val t = 1_767_225_600_000
    private val second = 1000L
    private val minute = 60 * second

    private fun seen(sentAt: Long, receivedAt: Long, vararg by: Origin) =
        Seen("k", sentAt, receivedAt, byBroadcast = BROADCAST in by, byInbox = INBOX in by)

    @Test fun nothingSeenIsNew() = assertNull(SeenMatcher.match(emptyList(), t, t, BROADCAST))

    @Test fun inboxCopyOfBroadcastIsMatched() {
        val e = seen(t, t + 3 * second, BROADCAST)
        assertEquals(e, SeenMatcher.match(listOf(e), t, t + 4 * second, INBOX))
    }

    @Test fun broadcastAfterInboxIsMatched() {
        val e = seen(t, t + 3 * second, INBOX)
        assertEquals(e, SeenMatcher.match(listOf(e), t, t + 4 * second, BROADCAST))
    }

    @Test fun timesUpToFiveMinutesApartMatch() {
        val e = seen(t, t, BROADCAST)
        for (d in listOf(-5 * minute, 5 * minute)) {
            assertEquals(e, SeenMatcher.match(listOf(e), t + d, t + d, INBOX))
            assertNull(SeenMatcher.match(listOf(e), t + d + d / 300, t + d + d / 300, INBOX))
        }
    }

    @Test fun tenMinutesApartIsNew() {
        val e = seen(t, t, BROADCAST)
        assertNull(SeenMatcher.match(listOf(e), t + 10 * minute, t + 10 * minute, INBOX))
    }

    @Test fun oneCloseTimeIsEnough() {
        val e = seen(t, t, BROADCAST)
        assertEquals("sent", e, SeenMatcher.match(listOf(e), t + minute, t + 60 * minute, INBOX))
        assertEquals("received", e, SeenMatcher.match(listOf(e), t + 60 * minute, t + minute, INBOX))
    }

    @Test fun twoIdenticalSmsInInboxPairWithTwoEntries() {
        val claimed = seen(t, t, BROADCAST, INBOX)
        val free = seen(t + minute, t + minute, BROADCAST)
        assertEquals(free, SeenMatcher.match(listOf(claimed, free), t + minute, t + minute, INBOX))
        val both = listOf(claimed, free.copy(byInbox = true))
        assertNull(SeenMatcher.match(both, t + minute, t + minute, INBOX))
    }

    @Test fun inboxRowNeverTakesAnEntryClaimedByTheInbox() {
        val claimed = seen(t, t, BROADCAST, INBOX)
        val free = seen(t + minute, t + minute, BROADCAST)
        assertNull(SeenMatcher.match(listOf(claimed), t, t, INBOX))
        assertEquals(free, SeenMatcher.match(listOf(claimed, free), t, t, INBOX))
    }

    @Test fun sameBroadcastTwiceWithSameSentTimeIsMatched() {
        val e = seen(t, t, BROADCAST)
        assertEquals(e, SeenMatcher.match(listOf(e), t, t + 60 * minute, BROADCAST))
        val other = seen(t + second, t + second, INBOX)
        assertEquals("before a free entry", e, SeenMatcher.match(listOf(other, e), t, t + second, BROADCAST))
    }

    @Test fun secondBroadcastWithAnotherSentTimeIsNew() {
        val e = seen(t, t, BROADCAST)
        assertNull(SeenMatcher.match(listOf(e), t + second, t, BROADCAST))
    }

    @Test fun exactSentTimeWinsOverNearerReceivedTime() {
        val exact = seen(t, t + 4 * minute, BROADCAST)
        val near = seen(t + minute, t, BROADCAST)
        assertEquals(exact, SeenMatcher.match(listOf(near, exact), t, t, INBOX))
    }

    @Test fun freeEntryWinsOverClaimedOneWithTheSameSentTime() {
        val claimed = seen(t, t, BROADCAST)
        val free = seen(t, t, INBOX)
        assertEquals(free, SeenMatcher.match(listOf(claimed, free), t, t, BROADCAST))
    }

    @Test fun nearestFreeEntryWins() {
        val far = seen(t, t, BROADCAST)
        val near = seen(t + 3 * minute, t + 3 * minute, BROADCAST)
        assertEquals(near, SeenMatcher.match(listOf(far, near), t + 2 * minute, t + 2 * minute, INBOX))
        assertEquals(near, SeenMatcher.match(listOf(near, far), t + 2 * minute, t + 2 * minute, INBOX))
    }

    @Test fun unknownSentTimeIsNeverExact() {
        for (unknown in listOf(0L, -1L)) {
            assertNull(SeenMatcher.match(listOf(seen(unknown, t, BROADCAST)), unknown, t, BROADCAST))
            val old = seen(unknown, t, INBOX)
            assertNull(SeenMatcher.match(listOf(old), unknown, t + 10 * minute, BROADCAST))
            assertEquals("received time still counts", old, SeenMatcher.match(listOf(old), unknown, t + minute, BROADCAST))
        }
        assertNull(SeenMatcher.match(listOf(seen(t, t, BROADCAST)), Long.MIN_VALUE, t + 10 * minute, INBOX))
    }

    @Test fun keyIgnoresNumberFormat() {
        val key = SeenMatcher.key("+989120000000", "hello")
        for (s in listOf("09120000000", "+98 912-000 0000", "۰۹۱۲۰۰۰۰۰۰۰", "٠٩١٢٠٠٠٠٠٠٠")) {
            assertEquals(s, key, SeenMatcher.key(s, "hello"))
        }
        assertNotEquals(key, SeenMatcher.key("+989120000001", "hello"))
    }

    @Test fun keyIgnoresCaseAndOuterSpacesInNames() {
        assertEquals(SeenMatcher.key("MyBank", "hello"), SeenMatcher.key(" MYBANK ", "hello"))
        assertNotEquals(SeenMatcher.key("MyBank", "hello"), SeenMatcher.key("My Bank", "hello"))
        assertNotEquals("only numbers are shortened", SeenMatcher.key("A-12345678", "x"), SeenMatcher.key("B-12345678", "x"))
    }

    @Test fun keyKeepsTrailingSpaces() {
        assertNotEquals(SeenMatcher.key("BANK", "hello"), SeenMatcher.key("BANK", "hello "))
        assertNotEquals(SeenMatcher.key("BANK", "a\nb"), SeenMatcher.key("BANK", "a\r\nb"))
        assertNotEquals(SeenMatcher.key("BANK", "hello"), SeenMatcher.key("BANK", "Hello"))
    }

    @Test fun keySeparatesSenderAndBody() {
        assertNotEquals(SeenMatcher.key("AB", "C"), SeenMatcher.key("A", "BC"))
        assertNotEquals(SeenMatcher.key("A\nB", "C"), SeenMatcher.key("A", "B\nC"))
        assertNotEquals(SeenMatcher.key("A\u0000B", "C"), SeenMatcher.key("A", "B\u0000C"))
    }

    @Test fun keyIsHexSha256EvenWithALoneSurrogate() {
        for (body in listOf("", "سلام 😀", "cut emoji \uD83D")) {
            val key = SeenMatcher.key("BANK", body)
            assertEquals(key, SeenMatcher.key("BANK", body))
            assertEquals(true, Regex("[0-9a-f]{64}").matches(key))
        }
    }
}
