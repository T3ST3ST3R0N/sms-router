package io.github.t3st3st3r0n.smsrouter.core

import java.nio.ByteBuffer
import java.security.MessageDigest

/** The two ways one SMS reaches the app, in either order. */
enum class Origin { BROADCAST, INBOX }

/** One SMS that was already handled, and the origins that have claimed it so far. Times are epoch milliseconds. */
data class Seen(val key: String, val sentAt: Long, val receivedAt: Long, val byBroadcast: Boolean, val byInbox: Boolean)

/** The times of one SMS in the phone's inbox. */
data class InboxRow(val sentAt: Long, val receivedAt: Long)

/**
 * Decides whether an SMS was seen before. Calling a new message "seen" loses it, while forwarding one twice
 * is harmless, so any doubt means "new".
 */
object SeenMatcher {
    /** Some phones store slightly different times in the inbox than the broadcast had. */
    private const val WINDOW_MS = 5 * 60 * 1000L

    /** The same number is written with or without a country code, so only its end counts. */
    private const val NUMBER_END = 8

    /** SHA-256, in hex, of the normalized sender and the exact body. */
    fun key(sender: String, body: String): String {
        val normalized = SenderText.normalize(sender)
        val name = if (SenderText.isNumber(normalized)) normalized.removePrefix("+").takeLast(NUMBER_END) else normalized.lowercase()
        val nameBytes = name.toByteArray()
        val hash = MessageDigest.getInstance("SHA-256")
        // The length in front keeps "AB" + "C" apart from "A" + "BC".
        hash.update(ByteBuffer.allocate(Int.SIZE_BYTES).putInt(nameBytes.size).array())
        hash.update(nameBytes)
        hash.update(body.toByteArray())
        return hash.digest().joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
    }

    /**
     * Returns the entry that is the same SMS as this broadcast, for the caller to mark as claimed, or null if the SMS
     * is new. All of [seen] must have the key of this SMS.
     */
    fun matchBroadcast(seen: List<Seen>, sentAt: Long, receivedAt: Long): Seen? {
        val free = seen.withIndex().filterNot { it.value.byBroadcast }
        // Some phones deliver one broadcast twice, so a claimed entry counts too when the sent time is exact.
        return free.firstOrNull { isExact(it.value, sentAt) }?.value
            ?: seen.firstOrNull { isExact(it, sentAt) }
            ?: nearest(free, sentAt, receivedAt)?.value
    }

    /**
     * Returns, for each of [rows] in the same order, the entry that is the same SMS, for the caller to mark as claimed,
     * or null if the SMS is new. All of [seen] must have the key of these rows.
     *
     * All rows of one scan with the same key must go in one call. Matched one by one, a row whose broadcast never came
     * could take the entry of a later row and be lost.
     */
    fun matchInbox(seen: List<Seen>, rows: List<InboxRow>): List<Seen?> {
        // The index keeps equal entries apart.
        val free = seen.withIndex().filterNot { it.value.byInbox }.toMutableList()
        val result = arrayOfNulls<Seen>(rows.size)
        val oldestFirst = rows.indices.sortedWith(compareBy({ rows[it].receivedAt }, { rows[it].sentAt }))

        fun pair(row: Int, entry: IndexedValue<Seen>?) {
            if (entry == null) return
            free.remove(entry)
            result[row] = entry.value
        }
        for (i in oldestFirst) pair(i, free.firstOrNull { isExact(it.value, rows[i].sentAt) })
        for (i in oldestFirst) if (result[i] == null) pair(i, nearest(free, rows[i].sentAt, rows[i].receivedAt))
        return result.asList()
    }

    private fun nearest(free: List<IndexedValue<Seen>>, sentAt: Long, receivedAt: Long): IndexedValue<Seen>? {
        fun distance(e: Seen) = minOf(apart(e.sentAt, sentAt), apart(e.receivedAt, receivedAt))
        return free.minByOrNull { distance(it.value) }?.takeIf { distance(it.value) <= WINDOW_MS }
    }

    private fun isExact(e: Seen, sentAt: Long) = sentAt > 0 && e.sentAt == sentAt

    /** An unknown time (0 or less) is not close to anything. */
    private fun apart(a: Long, b: Long): Long = if (a <= 0 || b <= 0) Long.MAX_VALUE else Math.abs(a - b)
}
