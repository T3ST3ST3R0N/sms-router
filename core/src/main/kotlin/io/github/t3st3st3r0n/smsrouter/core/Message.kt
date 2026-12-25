package io.github.t3st3st3r0n.smsrouter.core

enum class Source { SMS, NOTIFICATION }

data class Sim(val slot: Int, val label: String?)

/** One received message. Times are milliseconds since 1970; [receivedAt] is the arrival time on this phone. */
data class Message(
    val id: String,
    val source: Source,
    val sender: String,
    val contact: String?,
    val body: String,
    val sim: Sim?,
    val sentAt: Long,
    val receivedAt: Long,
    val app: String? = null,
    val title: String? = null,
) {
    // Log and exception text can include this, so it shows nothing private.
    override fun toString() = "Message(id=$id, source=$source)"
}
