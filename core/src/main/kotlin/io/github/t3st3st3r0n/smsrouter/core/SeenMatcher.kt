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
        val free = seen.filterNot { it.byBroadcast }
        // Some phones deliver one broadcast twice, so a claimed entry counts too when the sent time is exact.
        return free.firstOrNull { isExact(it, sentAt) }
            ?: seen.firstOrNull { isExact(it, sentAt) }
            ?: free.minByOrNull { distance(it, sentAt, receivedAt) }?.takeIf { distance(it, sentAt, receivedAt) <= WINDOW_MS }
    }

    /**
     * Returns, for each of [rows] in the same order, the entry that is the same SMS, for the caller to mark as claimed,
     * or null if the SMS is new. All of [seen] must have the key of these rows.
     *
     * All rows of one scan with the same key must go in one call. Matched one by one, a row whose broadcast never came
     * could take the entry of another row and be lost. Here exact sent times are paired first, then the closest times.
     * If two pairs are equally close, the older row wins, then the older entry, so the order of the lists has no effect.
     */
    fun matchInbox(seen: List<Seen>, rows: List<InboxRow>): List<Seen?> {
        // Positions, not values, because equal entries are separate messages.
        val entriesByAge = seen.indices.filterNot { seen[it].byInbox }
            .sortedWith(compareBy({ seen[it].receivedAt }, { seen[it].sentAt }))
        val rowsByAge = rows.indices.sortedWith(compareBy({ rows[it].receivedAt }, { rows[it].sentAt }))
        val result = arrayOfNulls<Seen>(rows.size)
        val taken = BooleanArray(seen.size)

        fun pair(row: Int, entry: Int) {
            if (result[row] != null || taken[entry]) return
            result[row] = seen[entry]
            taken[entry] = true
        }

        for (r in rowsByAge) {
            entriesByAge.firstOrNull { !taken[it] && isExact(seen[it], rows[r].sentAt) }?.let { pair(r, it) }
        }

        class Near(val row: Int, val entry: Int, val distance: Long)
        val near = ArrayList<Near>()
        for (r in rowsByAge) {
            if (result[r] != null) continue
            for (e in entriesByAge) {
                if (taken[e]) continue
                val distance = distance(seen[e], rows[r].sentAt, rows[r].receivedAt)
                if (distance <= WINDOW_MS) near += Near(r, e, distance)
            }
        }
        // The sort is stable, so equal distances stay in order of age.
        near.sortBy { it.distance }
        for (n in near) pair(n.row, n.entry)
        return result.asList()
    }

    private fun distance(e: Seen, sentAt: Long, receivedAt: Long) =
        minOf(apart(e.sentAt, sentAt), apart(e.receivedAt, receivedAt))

    private fun isExact(e: Seen, sentAt: Long) = sentAt > 0 && e.sentAt == sentAt

    /** An unknown time (0 or less) is not close to anything. */
    private fun apart(a: Long, b: Long): Long = if (a <= 0 || b <= 0) Long.MAX_VALUE else Math.abs(a - b)
}
