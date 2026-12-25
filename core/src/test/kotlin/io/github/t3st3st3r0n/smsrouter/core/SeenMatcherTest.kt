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

    private fun inbox(seen: List<Seen>, sentAt: Long, receivedAt: Long) =
        SeenMatcher.matchInbox(seen, listOf(InboxRow(sentAt, receivedAt))).single()

    @Test fun nothingSeenIsNew() {
        assertNull(SeenMatcher.matchBroadcast(emptyList(), t, t))
        assertNull(inbox(emptyList(), t, t))
        assertEquals(emptyList<Seen?>(), SeenMatcher.matchInbox(listOf(seen(t, t, BROADCAST)), emptyList()))
    }

    @Test fun inboxCopyOfBroadcastIsMatched() {
        val e = seen(t, t + 3 * second, BROADCAST)
        assertEquals(e, inbox(listOf(e), t, t + 4 * second))
    }

    @Test fun broadcastAfterInboxIsMatched() {
        val e = seen(t, t + 3 * second, INBOX)
        assertEquals(e, SeenMatcher.matchBroadcast(listOf(e), t, t + 4 * second))
    }

    @Test fun timesUpToFiveMinutesApartMatch() {
        val e = seen(t, t, BROADCAST)
        for (d in listOf(-5 * minute, 5 * minute)) {
            assertEquals(e, inbox(listOf(e), t + d, t + d))
            assertNull(inbox(listOf(e), t + d + d / 300, t + d + d / 300))
        }
    }

    @Test fun tenMinutesApartIsNew() {
        val e = seen(t, t, BROADCAST)
        assertNull(inbox(listOf(e), t + 10 * minute, t + 10 * minute))
    }

    @Test fun oneCloseTimeIsEnough() {
        val e = seen(t, t, BROADCAST)
        assertEquals("sent", e, inbox(listOf(e), t + minute, t + 60 * minute))
        assertEquals("received", e, inbox(listOf(e), t + 60 * minute, t + minute))
    }

    @Test fun twoIdenticalSmsInInboxPairWithTwoEntries() {
        val claimed = seen(t, t, BROADCAST, INBOX)
        val free = seen(t + minute, t + minute, BROADCAST)
        assertEquals(free, inbox(listOf(claimed, free), t + minute, t + minute))
        val both = listOf(claimed, free.copy(byInbox = true))
        assertNull(inbox(both, t + minute, t + minute))
    }

    @Test fun inboxRowNeverTakesAnEntryClaimedByTheInbox() {
        val claimed = seen(t, t, BROADCAST, INBOX)
        val free = seen(t + minute, t + minute, BROADCAST)
        assertNull(inbox(listOf(claimed), t, t))
        assertEquals(free, inbox(listOf(claimed, free), t, t))
    }

    @Test fun rowWithoutABroadcastIsNewInAnyOrder() {
        val rowA = InboxRow(t, t)
        val rowB = InboxRow(t + 2 * minute, t + 2 * minute)
        val a = seen(rowA.sentAt, rowA.receivedAt, BROADCAST)
        val b = seen(rowB.sentAt, rowB.receivedAt, BROADCAST)
        assertEquals("only A arrived", listOf(a, null), SeenMatcher.matchInbox(listOf(a), listOf(rowA, rowB)))
        assertEquals("only A arrived", listOf(null, a), SeenMatcher.matchInbox(listOf(a), listOf(rowB, rowA)))
        assertEquals("only B arrived", listOf(null, b), SeenMatcher.matchInbox(listOf(b), listOf(rowA, rowB)))
        assertEquals("only B arrived", listOf(b, null), SeenMatcher.matchInbox(listOf(b), listOf(rowB, rowA)))
    }

    @Test fun equalEntriesCountSeparately() {
        val e = seen(t, t, BROADCAST)
        for (row in listOf(InboxRow(t, t), InboxRow(t + second, t + second))) {
            assertEquals(listOf(e, e), SeenMatcher.matchInbox(listOf(e, e), listOf(row, row)))
            assertEquals(listOf(e, e, null), SeenMatcher.matchInbox(listOf(e, e), listOf(row, row, row)))
        }
    }

    /** Checks every order of two rows and of the entries. [expected] is in the order of [rows]. */
    private fun assertInbox(expected: List<Seen?>, entries: List<Seen>, rows: List<InboxRow>) {
        for (e in listOf(entries, entries.reversed())) {
            assertEquals(expected, SeenMatcher.matchInbox(e, rows))
            assertEquals(expected.reversed(), SeenMatcher.matchInbox(e, rows.reversed()))
        }
    }

    @Test fun closestRowTakesTheEntryWhenNoSentTimeIsExact() {
        val a = seen(t, t, BROADCAST)
        val b = seen(t + 2 * minute, t + 2 * minute, BROADCAST)
        val rows = listOf(a, b).map { InboxRow(it.sentAt + second, it.receivedAt + second) }
        assertInbox(listOf(null, b), listOf(b), rows)
        assertInbox(listOf(a, null), listOf(a), rows)
    }

    @Test fun shiftedInboxTimesMatchBothBroadcasts() {
        val a = seen(t, t, BROADCAST)
        val b = seen(t + 5 * second, t + 5 * second, BROADCAST)
        // With a shift of 4 seconds, row A is closer to entry B than to its own.
        for (shift in listOf(-4 * second, second, 4 * second)) {
            val rows = listOf(a, b).map { InboxRow(it.sentAt + shift, it.receivedAt + shift) }
            assertEquals(setOf(a, b), SeenMatcher.matchInbox(listOf(a, b), rows).toSet())
        }
    }

    @Test fun olderRowThenOlderEntryWinsATie() {
        val early = t
        val middle = t + 2 * minute
        val late = t + 4 * minute
        val e = seen(middle, middle, BROADCAST)
        assertInbox(listOf(e, null), listOf(e), listOf(InboxRow(early, early), InboxRow(late, late)))
        val old = seen(early, early, BROADCAST)
        val young = seen(late, late, BROADCAST)
        assertInbox(listOf(old), listOf(old, young), listOf(InboxRow(middle, middle)))
    }

    @Test(timeout = 10_000) fun hundredsOfIdenticalRowsAreFast() {
        val entries = List(500) { seen(t, t, BROADCAST) }
        val rows = List(501) { InboxRow(t + second, t + second) }
        assertEquals(1, SeenMatcher.matchInbox(entries, rows).count { it == null })
    }

    @Test fun sameBroadcastTwiceWithSameSentTimeIsMatched() {
        val e = seen(t, t, BROADCAST)
        assertEquals(e, SeenMatcher.matchBroadcast(listOf(e), t, t + 60 * minute))
        val other = seen(t + second, t + second, INBOX)
        assertEquals("before a free entry", e, SeenMatcher.matchBroadcast(listOf(other, e), t, t + second))
    }

    @Test fun secondBroadcastWithAnotherSentTimeIsNew() {
        val e = seen(t, t, BROADCAST)
        assertNull(SeenMatcher.matchBroadcast(listOf(e), t + second, t))
    }

    @Test fun exactSentTimeWinsOverNearerReceivedTime() {
        val exact = seen(t, t + 4 * minute, BROADCAST)
        val near = seen(t + minute, t, BROADCAST)
        assertEquals(exact, inbox(listOf(near, exact), t, t))
    }

    @Test fun freeEntryWinsOverClaimedOneWithTheSameSentTime() {
        val claimed = seen(t, t, BROADCAST)
        val free = seen(t, t, INBOX)
        assertEquals(free, SeenMatcher.matchBroadcast(listOf(claimed, free), t, t))
    }

    @Test fun nearestFreeEntryWins() {
        val far = seen(t, t, BROADCAST)
        val near = seen(t + 3 * minute, t + 3 * minute, BROADCAST)
        assertEquals(near, inbox(listOf(far, near), t + 2 * minute, t + 2 * minute))
        assertEquals(near, inbox(listOf(near, far), t + 2 * minute, t + 2 * minute))
    }

    @Test fun unknownSentTimeIsNeverExact() {
        for (unknown in listOf(0L, -1L)) {
            assertNull(SeenMatcher.matchBroadcast(listOf(seen(unknown, t, BROADCAST)), unknown, t))
            val old = seen(unknown, t, INBOX)
            assertNull(SeenMatcher.matchBroadcast(listOf(old), unknown, t + 10 * minute))
            assertEquals("received time still counts", old, SeenMatcher.matchBroadcast(listOf(old), unknown, t + minute))
        }
        assertNull(inbox(listOf(seen(t, t, BROADCAST)), Long.MIN_VALUE, t + 10 * minute))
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
