package io.github.t3st3st3r0n.smsrouter.data

import android.database.sqlite.SQLiteDatabase
import io.github.t3st3st3r0n.smsrouter.core.Config
import io.github.t3st3st3r0n.smsrouter.core.ConfigCodec
import io.github.t3st3st3r0n.smsrouter.core.ConfigCheck
import io.github.t3st3st3r0n.smsrouter.core.ProblemKind
import io.github.t3st3st3r0n.smsrouter.core.Reason
import io.github.t3st3st3r0n.smsrouter.core.SetupLink
import io.github.t3st3st3r0n.smsrouter.core.Destination
import io.github.t3st3st3r0n.smsrouter.core.Rule
import io.github.t3st3st3r0n.smsrouter.core.SetupLinkException
import java.util.concurrent.ConcurrentHashMap

/**
 * Rules and destinations. Destinations are encrypted, all but their id. Check everything with ConfigCheck before saving.
 *
 * Saving throws [SecretsException] if a destination could not be encrypted. Then nothing was saved.
 */
class ConfigStore(private val db: Db, private val secrets: Secrets, private val inboxTime: () -> Long? = { null },
                  private val rulesChanged: ((List<Rule>) -> Unit)? = null) {
    private fun notifyRules() {
        // The configuration is already committed. A vendor component failure must not block SMS.
        runCatching { rulesChanged?.invoke(rules()) }
    }

    /** Destinations that a caller may not know about, because they could not be read at least once. */
    private val everLost: MutableSet<String> = ConcurrentHashMap.newKeySet()

    private class Stored(val id: String, val sealed: ByteArray, val incomplete: Boolean)

    /** Leaves out the destinations of [lostDestinationIds]. Their rules stay, so messages wait for them. */
    fun load(): Config = load(false)

    internal fun load(requireAll: Boolean): Config {
        // One transaction, so that rules and destinations belong together.
        val (stored, rules) = db.transaction { t ->
            stored(t) to t.queryAll("SELECT json FROM rules ORDER BY position, rowid") { it.getString(0) }
        }
        val opened = stored.map { it to open(it) }
        if (requireAll && opened.any { it.second == null }) throw SetupLinkException(Reason.INVALID)
        return Config(
            opened.mapNotNull { (_, destination) -> destination },
            rules.map(ConfigCodec::ruleFromJson),
            opened.filter { (row, destination) -> row.incomplete && destination != null }.mapTo(LinkedHashSet()) { (row, _) -> row.id },
        )
    }

    /** Destinations that cannot be decrypted. The user can enter them again, or they may come back by themselves. */
    fun lostDestinationIds(): List<String> = db.read(::stored).filter { open(it) == null }.map { it.id }

    internal fun hasIncomplete() = db.read { t ->
        t.queryAll("SELECT 1 FROM destinations WHERE incomplete = 1 LIMIT 1") { true }.isNotEmpty()
    }

    internal fun rules(): List<Rule> = db.read { t ->
        t.queryAll("SELECT json FROM rules ORDER BY position, rowid") { it.getString(0) }
    }.map(ConfigCodec::ruleFromJson)

    internal sealed interface Target {
        data object Finished : Target
        data object Deleted : Target
        data object Locked : Target
        class Ready(val destination: Destination) : Target
    }

    /** Read the current destination and waiting state together, even if an id was reused. */
    internal fun target(delivery: Delivery): Target {
        val row = db.read { t ->
            t.queryAll(
                """SELECT d.id, d.sealed, d.incomplete FROM deliveries q
                    LEFT JOIN destinations d ON d.id = q.destination_id
                    WHERE q.id = ? AND q.message_id = ? AND q.state = 'WAITING'""",
                delivery.id, delivery.message.id,
            ) { if (it.isNull(0)) null else Stored(it.getString(0), it.getBlob(1), it.getInt(2) != 0) }
        }
        if (row.isEmpty()) return Target.Finished
        val stored = row.single() ?: return Target.Deleted
        if (stored.incomplete) return Target.Locked
        return open(stored)?.let { Target.Ready(it) } ?: Target.Locked
    }

    /**
     * Append a decoded link without rewriting any existing ciphertext. New rules may only refer to
     * new destinations, so check the new items together and only the totals across both sets.
     */
    internal fun append(incoming: Config) {
        val added = SetupLink.merge(Config(emptyList(), emptyList()), incoming)
        if (ConfigCheck.config(added).isNotEmpty()) throw SetupLinkException(Reason.INVALID)

        fun checkTotals(t: SQLiteDatabase) {
            val count = t.queryAll("SELECT COUNT(*) FROM destinations") { it.getInt(0) }.single()
            val old = t.queryAll("SELECT json FROM rules") { ConfigCodec.ruleFromJson(it.getString(0)) }
            val limits = ConfigCheck.limits(count + added.destinations.size, old + added.rules)
            // Pattern length is per rule, already checked above for the incoming rules.
            if (limits.any { it.kind != ProblemKind.REGEX_TOO_LONG }) throw SetupLinkException(Reason.TOO_LARGE)
        }

        db.read(::checkTotals)
        val sealed = added.destinations.map { seal(it) }
        val rules = added.rules.map { it.id to ConfigCodec.ruleToJson(it) }
        if (added.rules.any { it.enabled }) startForwarding()
        db.transaction { t ->
            checkTotals(t)
            added.destinations.forEachIndexed { i, d ->
                t.change("""INSERT INTO destinations (id, position, sealed, incomplete)
                    SELECT ?, IFNULL(MAX(position), 0) + 1, ?, ? FROM destinations""",
                    d.id, sealed[i], if (d.id in added.incompleteIds) 1 else 0)
            }
            rules.forEach { (id, json) ->
                t.change("INSERT INTO rules (id, position, json) SELECT ?, IFNULL(MAX(position), 0) + 1, ? FROM rules", id, json)
            }
        }
        notifyRules()
    }

    /** Adds [r] at the end, or updates it in place. */
    fun saveRule(r: Rule) {
        val json = ConfigCodec.ruleToJson(r)
        if (r.enabled) startForwarding()
        db.transaction { t ->
            if (t.change("UPDATE rules SET json = ? WHERE id = ?", json, r.id) == 0) {
                t.change("INSERT INTO rules (id, position, json) SELECT ?, IFNULL(MAX(position), 0) + 1, ? FROM rules", r.id, json)
            }
        }
        notifyRules()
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
        notifyRules()
    }

    /** Keeps waiting deliveries as visible failures. */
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
        val missing = db.read(::stored).filter { it.id !in newIds && open(it) != null && it.id !in everLost }
        db.transaction { t ->
            missing.forEach { deleteDestination(t, it.id) }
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
        notifyRules()
        db.eraseOldPages()
    }

    private fun seal(d: Destination) = secrets.seal(ConfigCodec.destinationToJson(d))

    private fun stored(t: SQLiteDatabase): List<Stored> =
        t.queryAll("SELECT id, sealed, incomplete FROM destinations ORDER BY position, rowid") {
            Stored(it.getString(0), it.getBlob(1), it.getInt(2) != 0)
        }

    /** Null if it cannot be read, for now or for good. Can be slow, so never call this in a transaction. */
    private fun open(row: Stored): Destination? {
        val destination = try {
            secrets.open(row.sealed)?.let(ConfigCodec::destinationFromJson)
        } catch (e: SetupLinkException) {
            null
        }
        if (destination == null) everLost += row.id
        return destination
    }

    private fun deleteDestination(t: SQLiteDatabase, id: String) {
        t.change("DELETE FROM destinations WHERE id = ?", id)
        MessageStore.failWaiting(t, id)
    }

    /** Before the rule is saved: a rule without this time would miss messages. */
    private fun startForwarding() = Settings.startForwarding(
        System.currentTimeMillis(), listOfNotNull(inboxTime(), db.read { MessageStore.newestSms(it) }).maxOrNull(),
    )
}
