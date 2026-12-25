package io.github.t3st3st3r0n.smsrouter.receive

import android.content.ContentResolver
import android.database.Cursor
import android.provider.Telephony.Sms.Inbox
import io.github.t3st3st3r0n.smsrouter.core.Message
import io.github.t3st3st3r0n.smsrouter.core.Source
import io.github.t3st3st3r0n.smsrouter.data.MessageStore
import io.github.t3st3st3r0n.smsrouter.data.Settings
import java.util.UUID
import java.util.concurrent.TimeUnit

class InboxScanner(
    private val store: MessageStore,
    private val settings: Settings,
    private val lookup: Lookup,
    private val query: (Array<String>, String?, Array<String>?, String) -> Cursor?,
) {
    constructor(resolver: ContentResolver, store: MessageStore, settings: Settings, lookup: Lookup = Lookup(null)) :
        this(store, settings, lookup, { columns, where, args, order ->
            resolver.query(Inbox.CONTENT_URI, columns, where, args, order)
        })

    fun newestSent(): Long? {
        lookup.requireInboxPermission()
        // Apply the same sanity bound as MessageStore.newestSms. Some providers restrict SQL expressions.
        val cursor = checkNotNull(query(arrayOf("date_sent", "date"), "date_sent > 0", null, "date_sent DESC"))
        cursor.use {
            while (it.moveToNext()) {
                val sent = it.getLong(0)
                if (sent - TimeUnit.DAYS.toMillis(1) <= it.getLong(1)) return sent
            }
        }
        return null
    }

    @Synchronized
    fun scan(now: Long): Int {
        try {
            val previous = settings.lastInboxCheck
            store.correctTimes(now, newestSent())
            val start = settings.forwardingSince
            if (start == 0L) return 0
            // A future checkpoint has an unknown real date. Keep the 30-day recovery window.
            val last = if (previous > now) now - TimeUnit.DAYS.toMillis(30) else previous
            val since = maxOf(start, minOf(now - TimeUnit.DAYS.toMillis(3), last)).toString()
            val columns = arrayOf("address", "body", "date", "date_sent", "sub_id")
            val rows = ArrayList<Message>()
            val contacts = mutableMapOf<String, String?>()
            val sims = mutableMapOf<Int, io.github.t3st3st3r0n.smsrouter.core.Sim?>()
            query(columns, "(date >= ? OR date_sent >= ?)", arrayOf(since, since), "date ASC")?.use {
                while (it.moveToNext()) {
                    // An impossible carrier date alone cannot bring a pre-setup SMS into the window.
                    // During clock rollback, keep accepting carrier dates even if the phone is months behind.
                    if (it.getLong(2) < start && now >= maxOf(start, previous) &&
                        it.getLong(3) - TimeUnit.DAYS.toMillis(1) > now) continue
                    val sender = it.getString(0).orEmpty()
                    val sub = if (it.isNull(4)) -1 else it.getInt(4)
                    if (sender !in contacts) contacts[sender] = lookup.contact(sender)
                    if (sub !in sims) sims[sub] = lookup.sim(sub)
                    rows += Message(
                        UUID.randomUUID().toString(), Source.SMS, sender, contacts[sender],
                        it.getString(1).orEmpty(), sims[sub], it.getLong(3), it.getLong(2),
                    )
                }
            } ?: return 0
            lookup.requireInboxPermission()
            val added = store.acceptInbox(rows)
            settings.lastInboxCheck = maxOf(previous, now, settings.lastInboxCheck)
            return added
        } catch (_: SecurityException) {
            return 0
        }
    }
}
