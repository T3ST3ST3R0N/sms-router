package io.github.t3st3st3r0n.smsrouter.core

import java.nio.ByteBuffer
import java.security.MessageDigest

/** The two ways one SMS reaches the app, in either order. */
enum class Origin { BROADCAST, INBOX }

/** One SMS that was already handled, and the origins that have claimed it so far. Times are epoch milliseconds. */
data class Seen(val key: String, val sentAt: Long, val receivedAt: Long, val byBroadcast: Boolean, val byInbox: Boolean)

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
     * Returns the entry that is the same SMS, for the caller to mark as claimed by [origin], or null if the SMS is new.
     * All of [seen] must have the key of this SMS.
     */
    fun match(seen: List<Seen>, sentAt: Long, receivedAt: Long, origin: Origin): Seen? {
        val free = seen.filterNot { if (origin == Origin.BROADCAST) it.byBroadcast else it.byInbox }
        fun List<Seen>.exact() = firstOrNull { sentAt > 0 && it.sentAt == sentAt }
        free.exact()?.let { return it }
        // Some phones deliver one broadcast twice. Two inbox rows are always two messages.
        if (origin == Origin.BROADCAST) seen.exact()?.let { return it }

        fun distance(e: Seen) = minOf(apart(e.sentAt, sentAt), apart(e.receivedAt, receivedAt))
        return free.minByOrNull(::distance)?.takeIf { distance(it) <= WINDOW_MS }
    }

    /** An unknown time (0 or less) is not close to anything. */
    private fun apart(a: Long, b: Long): Long = if (a <= 0 || b <= 0) Long.MAX_VALUE else Math.abs(a - b)
}
