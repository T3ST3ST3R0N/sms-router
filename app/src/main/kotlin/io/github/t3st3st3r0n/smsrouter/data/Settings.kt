package io.github.t3st3st3r0n.smsrouter.data

import android.content.Context
import android.content.SharedPreferences
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Small values outside the database. Times are epoch milliseconds, and 0 means never.
 * Setting one returns after it is on disk, and throws [IOException] if it could not be saved.
 */
object Settings {
    private lateinit var prefs: SharedPreferences

    fun init(c: Context) {
        prefs = c.getSharedPreferences("settings", Context.MODE_PRIVATE)
    }

    /**
     * When a rule was turned on for the first time. Older messages are never forwarded. Set it with [startForwarding],
     * and call [correctTimes] before using it.
     */
    var forwardingSince: Long
        get() = prefs.getLong("forwardingSince", 0)
        set(v) = save("forwardingSince", v)

    /** The last inbox check that succeeded. Never set it to an earlier time: the clock may be reset. */
    var lastInboxCheck: Long
        get() = prefs.getLong("lastInboxCheck", 0)
        set(v) = save("lastInboxCheck", v)

    /** The "always running" switch. */
    var keepAlive: Boolean
        get() = prefs.getBoolean("keepAlive", false)
        set(v) = save("keepAlive", v)

    var keepSentDays: Int
        get() = prefs.getInt("keepSentDays", 7)
        set(v) = save("keepSentDays", v)

    /** Warn after this many hours without an SMS. 0 means off. */
    var silenceHours: Int
        get() = prefs.getInt("silenceHours", 0)
        set(v) = save("silenceHours", v)

    /** The time between two "I am alive" requests. 0 means off. */
    var heartbeatMinutes: Int
        get() = prefs.getInt("heartbeatMinutes", 0)
        set(v) = save("heartbeatMinutes", v)

    /** The newest version found by the last check for updates, or an empty text. */
    var updateSeen: String
        get() = prefs.getString("updateSeen", null).orEmpty()
        set(v) = save("updateSeen", v)

    /** When a damaged database was last put aside and replaced by an empty one, without rules and destinations. */
    var databaseDamagedAt: Long
        get() = prefs.getLong("databaseDamagedAt", 0)
        set(v) = save("databaseDamagedAt", v)

    /** How many damaged databases were deleted to make room for a newer one. */
    var replacedCopies: Int
        get() = prefs.getInt("replacedCopies", 0)
        set(v) = save("replacedCopies", v)

    /** Call this before a rule is turned on. Only the first time counts. */
    fun startForwarding(now: Long, newestSms: Long?) {
        if (forwardingSince == 0L) {
            // With a reset clock, wait for correctTimes: a date long ago would forward the whole inbox later.
            forwardingSince = if (canBeRight(now)) now else Long.MAX_VALUE
        } else {
            correctTimes(now, newestSms)
        }
    }

    /**
     * Repairs times that were saved while the clock was ahead. Call this before each inbox check, or the check would
     * find nothing until that date. Does nothing before the first rule, or while the clock is reset to an old date.
     */
    fun correctTimes(now: Long, newestSms: Long?) {
        if (forwardingSince == 0L || !canBeRight(now)) return
        if (forwardingSince > now) forwardingSince = now
        // The real time of that check is unknown. Messages of the last 30 days are safe to check twice, see prune.
        if (lastInboxCheck > now) lastInboxCheck = now - TimeUnit.DAYS.toMillis(30)
    }

    /** False for the dates that phones show after a flat battery, such as 1970: this app is newer. */
    internal fun canBeRight(now: Long) = now >= DECEMBER_2026

    private const val DECEMBER_2026 = 1_796_083_200_000

    private fun save(key: String, v: Any) {
        val old = prefs.all[key]
        if (put(key, v).commit()) return
        // Android keeps the new value in memory, where it would look saved.
        put(key, old).apply()
        throw IOException("Settings could not be saved")
    }

    private fun put(key: String, v: Any?): SharedPreferences.Editor = prefs.edit().apply {
        when (v) {
            null -> remove(key)
            is Boolean -> putBoolean(key, v)
            is Int -> putInt(key, v)
            is Long -> putLong(key, v)
            else -> putString(key, v as String)
        }
    }
}
