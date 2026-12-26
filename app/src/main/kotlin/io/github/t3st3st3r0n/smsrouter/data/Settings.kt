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
     * and call [MessageStore.correctTimes] before using it.
     */
    var forwardingSince: Long
        get() = prefs.getLong("forwardingSince", 0)
        set(v) = save("forwardingSince", v)

    /** The last inbox check that succeeded. Never set it to an earlier time: the clock may be reset. */
    var lastInboxCheck: Long
        get() = prefs.getLong("lastInboxCheck", 0)
        set(v) = save("lastInboxCheck", v)

    var vendorChecked: Boolean
        get() = prefs.getBoolean("vendorChecked", false)
        set(v) = save("vendorChecked", v)

    /** The "always running" switch. */
    var keepAlive: Boolean
        get() = prefs.getBoolean("keepAlive", false)
        set(v) = save("keepAlive", v)

    var serviceRefused: Boolean
        get() = prefs.getBoolean("serviceRefused", false)
        set(v) = save("serviceRefused", v)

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

    var heartbeatAddress: String?
        get() = prefs.getString("heartbeatAddress", null)?.let {
            runCatching { Secrets().open(java.util.Base64.getDecoder().decode(it)) }.getOrNull()
        }
        set(v) = save("heartbeatAddress", v?.let { java.util.Base64.getEncoder().encodeToString(Secrets().seal(it)) })

    var cleanupFailed: Boolean
        get() = prefs.getBoolean("cleanupFailed", false)
        set(v) = save("cleanupFailed", v)

    /** What the user swiped away for the problem [name], or null. See Alerts. */
    internal fun dismissedAlert(name: String): String? = prefs.getString("dismissed$name", null)

    internal fun dismissAlert(name: String, alert: String?) {
        if (dismissedAlert(name) != alert) save("dismissed$name", alert)
    }

    var lastOpenedAt: Long
        get() = prefs.getLong("lastOpenedAt", 0)
        set(v) = save("lastOpenedAt", v)

    /** The newest version found by the last check for updates, or an empty text. */
    var updateSeen: String
        get() = prefs.getString("updateSeen", null).orEmpty()
        set(v) = save("updateSeen", v)

    /** When a damaged database was last put aside and replaced by an empty one, without rules and destinations. */
    var databaseDamagedAt: Long
        get() = prefs.getLong("databaseDamagedAt", 0)
        set(v) = save("databaseDamagedAt", v)

    /** Acknowledgment hides the warning without disabling the no-rules recovery guard. */
    var acknowledgedDamageAt: Long
        get() = prefs.getLong("acknowledgedDamageAt", 0)
        set(v) = save("acknowledgedDamageAt", v)

    /** How many damaged databases were deleted to make room for a newer one. */
    var replacedCopies: Int
        get() = prefs.getInt("replacedCopies", 0)
        set(v) = save("replacedCopies", v)

    /**
     * Call this before a rule is turned on. Only the first time counts. [newestSms] is explained at [isBehind], and
     * null if there is none.
     */
    fun startForwarding(now: Long, newestSms: Long?) {
        if (forwardingSince == 0L) {
            // With a clock that is behind, wait for correctTimes: this date would forward older messages later.
            forwardingSince = if (isBehind(now, newestSms)) Long.MAX_VALUE else now
        } else {
            correctTimes(now, newestSms)
        }
    }

    /**
     * Repairs times that were saved while the clock was ahead. Use [MessageStore.correctTimes], which knows
     * [newestSms]. Does nothing before the first rule, or if the clock may be behind instead. Without any SMS nobody
     * can tell, so this waits for one: missing an old message is better than forwarding those from before the setup.
     */
    fun correctTimes(now: Long, newestSms: Long?) {
        if (forwardingSince == 0L || newestSms == null || isBehind(now, newestSms)) return
        if (forwardingSince > now) forwardingSince = now
    }

    /**
     * True if the clock shows a date before this app existed, such as 1970 after a flat battery, or if [newestSms] was
     * sent more than a day later than [now]. The mobile network sets that time, not the phone.
     */
    internal fun isBehind(now: Long, newestSms: Long?) =
        now < DECEMBER_2026 || newestSms != null && newestSms > now + TimeUnit.DAYS.toMillis(1)

    private const val DECEMBER_2026 = 1_796_083_200_000

    private fun save(key: String, v: Any?) {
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
