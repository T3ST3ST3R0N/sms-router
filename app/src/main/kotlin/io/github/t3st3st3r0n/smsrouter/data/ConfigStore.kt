package io.github.t3st3st3r0n.smsrouter.data

import android.database.sqlite.SQLiteDatabase
import io.github.t3st3st3r0n.smsrouter.core.Config
import io.github.t3st3st3r0n.smsrouter.core.ConfigCodec
import io.github.t3st3st3r0n.smsrouter.core.Destination
import io.github.t3st3st3r0n.smsrouter.core.Rule
import io.github.t3st3st3r0n.smsrouter.core.SetupLinkException
import java.util.concurrent.ConcurrentHashMap

/**
 * Rules and destinations. Destinations are encrypted, all but their id. Check everything with ConfigCheck before saving.
 *
 * Saving throws [SecretsException] if a destination could not be encrypted. Then nothing was saved.
 */
class ConfigStore(private val db: Db, private val secrets: Secrets) {
    /** Destinations that a caller may not know about, because they could not be read at least once. */
    private val everLost: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** [destination] is null if it cannot be read, for now or for good. */
    private class Stored(val id: String, val destination: Destination?, val incomplete: Boolean)

    /** Leaves out the destinations of [lostDestinationIds]. Their rules stay, so messages wait for them. */
    fun load(): Config {
        // One transaction, so that rules and destinations belong together.
        val (stored, rules) = db.transaction { t ->
            stored(t) to t.queryAll("SELECT json FROM rules ORDER BY position, rowid") { ConfigCodec.ruleFromJson(it.getString(0)) }
        }
        val readable = stored.filter { it.destination != null }
        return Config(readable.map { it.destination!! }, rules, readable.filter { it.incomplete }.mapTo(LinkedHashSet()) { it.id })
    }

    /** Destinations that cannot be decrypted. The user can enter them again, or they may come back by themselves. */
    fun lostDestinationIds(): List<String> = db.read(::stored).filter { it.destination == null }.map { it.id }

    /** Adds [r] at the end, or updates it in place. */
    fun saveRule(r: Rule) {
        val json = ConfigCodec.ruleToJson(r)
        if (r.enabled) startForwarding()
        db.transaction { t ->
            if (t.change("UPDATE rules SET json = ? WHERE id = ?", json, r.id) == 0) {
                t.change("INSERT INTO rules (id, position, json) SELECT ?, IFNULL(MAX(position), 0) + 1, ? FROM rules", r.id, json)
            }
        }
    }

    /** Adds [d] at the end, or updates it in place. It counts as complete from now on. */
    fun saveDestination(d: Destination) {
        val sealed = seal(d)
        db.transaction { t ->
            if (t.change("UPDATE destinations SET sealed = ?, incomplete = 0 WHERE id = ?", sealed, d.id) == 0) {
                t.change(
                    """INSERT INTO destinations (id, position, sealed, incomplete)
                        SELECT ?, IFNULL(MAX(position), 0) + 1, ?, 0 FROM destinations""",
                    d.id, sealed,
                )
            }
        }
        everLost -= d.id
    }

    /** Its deliveries stay, because they have their own template. */
    fun deleteRule(id: String) {
        db.transaction { it.change("DELETE FROM rules WHERE id = ?", id) }
    }

    /** Also deletes the deliveries that wait for it. */
    fun deleteDestination(id: String) {
        db.transaction { deleteDestination(it, id) }
        db.eraseOldPages()
    }

    /** Rules that are not in [ids] come after the others. */
    fun reorderRules(ids: List<String>) = db.transaction { t ->
        val current = t.queryAll("SELECT id FROM rules ORDER BY position, rowid") { it.getString(0) }
        (ids + (current - ids.toSet())).forEachIndexed { i, id -> t.change("UPDATE rules SET position = ? WHERE id = ?", i, id) }
    }

    /**
     * Saves [c] in place of everything stored, or changes nothing if it throws. What [c] does not contain is deleted,
     * except destinations that could not be read since the app started: whoever made [c] may not have seen them.
     */
    fun replaceAll(c: Config) {
        val sealed = c.destinations.map { seal(it) }
        val rules = c.rules.map { it.id to ConfigCodec.ruleToJson(it) }
        if (c.rules.any { it.enabled }) startForwarding()
        val newIds = c.destinations.mapTo(HashSet()) { it.id }
        db.transaction { t ->
            for (old in stored(t)) if (old.id !in newIds && old.id !in everLost) deleteDestination(t, old.id)
            c.destinations.forEachIndexed { i, d ->
                t.change("DELETE FROM destinations WHERE id = ?", d.id)
                t.change(
                    "INSERT INTO destinations (id, position, sealed, incomplete) VALUES (?, ?, ?, ?)",
                    d.id, i, sealed[i], if (d.id in c.incompleteIds) 1 else 0,
                )
            }
            t.change("DELETE FROM rules")
            rules.forEachIndexed { i, (id, json) ->
                t.change("INSERT INTO rules (id, position, json) VALUES (?, ?, ?)", id, i, json)
            }
        }
        db.eraseOldPages()
    }

    private fun seal(d: Destination) = secrets.seal(ConfigCodec.destinationToJson(d))

    private fun stored(t: SQLiteDatabase): List<Stored> =
        t.queryAll("SELECT id, sealed, incomplete FROM destinations ORDER BY position, rowid") {
            val id = it.getString(0)
            val destination = try {
                secrets.open(it.getBlob(1))?.let(ConfigCodec::destinationFromJson)
            } catch (e: SetupLinkException) {
                null
            }
            if (destination == null) everLost += id
            Stored(id, destination, it.getInt(2) != 0)
        }

    private fun deleteDestination(t: SQLiteDatabase, id: String) {
        t.change("DELETE FROM destinations WHERE id = ?", id)
        MessageStore.deleteWaiting(t, id)
    }

    /** Before the rule is saved: a rule without this time would miss messages. */
    private fun startForwarding() {
        if (Settings.forwardingSince == 0L) Settings.forwardingSince = System.currentTimeMillis()
    }
}
