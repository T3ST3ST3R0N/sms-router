package io.github.t3st3st3r0n.smsrouter.data

import android.content.Context
import android.content.SharedPreferences
import java.io.IOException

/**
 * Small values outside the database. Times are epoch milliseconds, and 0 means never.
 * Setting one returns after it is on disk, and throws [IOException] if it could not be saved.
 */
object Settings {
    private lateinit var prefs: SharedPreferences

    fun init(c: Context) {
        prefs = c.getSharedPreferences("settings", Context.MODE_PRIVATE)
    }

    /** When a rule was turned on for the first time. Older messages are never forwarded. */
    var forwardingSince: Long
        get() = prefs.getLong("forwardingSince", 0)
        set(v) = save { putLong("forwardingSince", v) }

    /** The last inbox check that succeeded. */
    var lastInboxCheck: Long
        get() = prefs.getLong("lastInboxCheck", 0)
        set(v) = save { putLong("lastInboxCheck", v) }

    /** The "always running" switch. */
    var keepAlive: Boolean
        get() = prefs.getBoolean("keepAlive", false)
        set(v) = save { putBoolean("keepAlive", v) }

    var keepSentDays: Int
        get() = prefs.getInt("keepSentDays", 7)
        set(v) = save { putInt("keepSentDays", v) }

    /** Warn after this many hours without an SMS. 0 means off. */
    var silenceHours: Int
        get() = prefs.getInt("silenceHours", 0)
        set(v) = save { putInt("silenceHours", v) }

    /** The time between two "I am alive" requests. 0 means off. */
    var heartbeatMinutes: Int
        get() = prefs.getInt("heartbeatMinutes", 0)
        set(v) = save { putInt("heartbeatMinutes", v) }

    /** The newest version found by the last check for updates, or an empty text. */
    var updateSeen: String
        get() = prefs.getString("updateSeen", null).orEmpty()
        set(v) = save { putString("updateSeen", v) }

    /** When a damaged database was last put aside and replaced by an empty one, without rules and destinations. */
    var databaseDamagedAt: Long
        get() = prefs.getLong("databaseDamagedAt", 0)
        set(v) = save { putLong("databaseDamagedAt", v) }

    var replacedCopies: Int
        get() = prefs.getInt("replacedCopies", 0)
        set(v) = save { putInt("replacedCopies", v) }

    fun startForwarding(now: Long) = Unit

    fun correctTimes(now: Long) = Unit

    private fun save(edit: SharedPreferences.Editor.() -> Unit) {
        if (!prefs.edit().apply(edit).commit()) throw IOException("Settings could not be saved")
    }
}
