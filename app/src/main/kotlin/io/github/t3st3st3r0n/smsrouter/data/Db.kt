package io.github.t3st3st3r0n.smsrouter.data

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteOpenHelper
import java.io.File
import java.io.IOException

/**
 * The database file. The app must share one instance, because all access goes through its lock: a damaged file can only
 * be replaced safely while nothing else uses it.
 *
 * Failures throw: [SQLiteException], or [IOException] if a damaged file could not be replaced. Then nothing was stored.
 *
 * Android would delete a damaged file. Here it is renamed, an empty database takes its place, and
 * [Settings.databaseDamagedAt] says so. At most three such copies stay. The first ones most likely hold the real data,
 * so a new copy only ever replaces the last one, and [Settings.replacedCopies] counts that.
 */
class Db(context: Context, private val name: String = "router.db") {
    private val file: File = context.getDatabasePath(name)

    /** Set by Android in the middle of a call, when the file is still in use. */
    private var damaged = false

    private val helper = object : SQLiteOpenHelper(context, name, null, VERSIONS.size, { damaged = true }) {
        init {
            setWriteAheadLoggingEnabled(true)
        }

        override fun onConfigure(db: SQLiteDatabase) {
            // A finished transaction survives a power cut.
            db.execSQL("PRAGMA synchronous = FULL")
            // Deleted text is overwritten. The transaction makes sure that this reaches the connection that writes.
            db.inTransaction { it.queryAll("PRAGMA secure_delete = ON") {} }
        }

        override fun onCreate(db: SQLiteDatabase) = onUpgrade(db, 0, VERSIONS.size)

        // Android runs this in a transaction. A newer database is refused, which is the default of onDowngrade.
        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) =
            VERSIONS.subList(oldVersion, newVersion).flatten().forEach(db::execSQL)
    }

    /** [work] must not call this object again. */
    @Synchronized
    fun <T> read(work: (SQLiteDatabase) -> T): T {
        val db = open()
        try {
            val result = work(db)
            // The result is about to be put aside with the file, so it must not look stored.
            if (damaged) throw SQLiteDatabaseCorruptException("The database is damaged")
            return result
        } finally {
            if (damaged) replaceDamagedFile()
        }
    }

    /** All of [work] is stored, or nothing if it throws. */
    fun <T> transaction(work: (SQLiteDatabase) -> T): T = read { it.inTransaction(work) }

    /**
     * Removes deleted text from the write-ahead log too, where older versions of a page can stay for a long time.
     * It is already gone from the database itself. If this fails, nothing is lost and the next call does it, so this
     * never throws: it runs after a transaction that was stored.
     */
    fun eraseOldPages() {
        try {
            read { db -> db.queryAll("PRAGMA wal_checkpoint(TRUNCATE)") {} }
        } catch (e: SQLiteException) {
            // See above. Damage was handled in read.
        } catch (e: IOException) {
            // A damaged file could not be replaced. The next call finds the damage again.
        }
    }

    /**
     * Deletes all damaged copies. They hold readable messages, but maybe the only ones, so only the user decides this.
     * Returns false if one could not be deleted.
     */
    @Synchronized
    fun deleteDamagedCopies(): Boolean {
        val copies = (1..MAX_COPIES).flatMap(::copyFiles)
        copies.forEach(File::delete)
        return copies.none(File::exists)
    }

    @Synchronized
    fun close() = helper.close()

    private fun open(): SQLiteDatabase = try {
        // Android tries twice, so the file can be fine after a first report of damage.
        helper.writableDatabase.also { damaged = false }
    } catch (e: SQLiteException) {
        // Android reports some damage only as the cause of another exception.
        if (generateSequence<Throwable>(e) { it.cause }.none { it is SQLiteDatabaseCorruptException }) throw e
        replaceDamagedFile()
        helper.writableDatabase.also { damaged = false }
    }

    private fun replaceDamagedFile() {
        try {
            helper.close()
        } catch (e: SQLiteException) {
            // The file is damaged, so this can fail too.
        }
        // First, because it must not happen unnoticed.
        Settings.databaseDamagedAt = System.currentTimeMillis()
        val copy = (1..MAX_COPIES).firstOrNull { n -> copyFiles(n).none(File::exists) } ?: MAX_COPIES.also { last ->
            Settings.replacedCopies++
            copyFiles(last).forEach(File::delete)
        }
        // The log goes first: SQLite would apply a log that stays behind to the new database.
        val files = listOf(File(file.path + WAL), file)
        for ((from, to) in files.zip(copyFiles(copy))) {
            if (from.exists() && !from.renameTo(to)) {
                throw IOException("The damaged database could not be renamed")
            }
        }
        File("${file.path}-shm").delete()
        damaged = false
    }

    /** The log and the database of copy [n]. */
    private fun copyFiles(n: Int) = listOf(File("${file.path}.damaged-$n$WAL"), File("${file.path}.damaged-$n"))

    private companion object {
        const val MAX_COPIES = 3
        const val WAL = "-wal"

        /**
         * The statements that lead to each version of the schema. Only ever add a version at the end, and never drop a
         * table that can hold messages.
         */
        val VERSIONS = listOf(
            listOf(
                "CREATE TABLE rules (id TEXT PRIMARY KEY NOT NULL, position INTEGER NOT NULL, json TEXT NOT NULL)",
                // sealed is the whole destination, encrypted.
                """CREATE TABLE destinations (id TEXT PRIMARY KEY NOT NULL, position INTEGER NOT NULL,
                    sealed BLOB NOT NULL, incomplete INTEGER NOT NULL)""",
                // A message stays until it is evaluated and no delivery needs it. body and title are UTF-16, see pack.
                """CREATE TABLE messages (id TEXT PRIMARY KEY NOT NULL, source TEXT NOT NULL, sender TEXT NOT NULL,
                    contact TEXT, body BLOB NOT NULL, sim_slot INTEGER, sim_label TEXT, sent_at INTEGER NOT NULL,
                    received_at INTEGER NOT NULL, app TEXT, title BLOB, evaluated INTEGER NOT NULL DEFAULT 0)""",
                // The inbox times are those of the inbox row that claimed the entry, or null.
                """CREATE TABLE seen (id INTEGER PRIMARY KEY, message_key TEXT NOT NULL, source TEXT NOT NULL,
                    sent_at INTEGER NOT NULL, received_at INTEGER NOT NULL, by_broadcast INTEGER NOT NULL,
                    inbox_sent_at INTEGER, inbox_received_at INTEGER)""",
                "CREATE INDEX seen_key ON seen (message_key, source)",
                // AUTOINCREMENT, so that the log can never point to a newer delivery with the same id.
                """CREATE TABLE deliveries (id INTEGER PRIMARY KEY AUTOINCREMENT, message_id TEXT NOT NULL,
                    rule_id TEXT NOT NULL, text_template TEXT NOT NULL, destination_id TEXT NOT NULL, zone TEXT NOT NULL,
                    state TEXT NOT NULL, attempts INTEGER NOT NULL DEFAULT 0, next_at INTEGER NOT NULL DEFAULT 0,
                    created_at INTEGER NOT NULL, waiting_since INTEGER NOT NULL, sent_at INTEGER, last_result TEXT,
                    UNIQUE (message_id, rule_id, destination_id))""",
                "CREATE INDEX deliveries_state ON deliveries (state, next_at)",
                """CREATE TABLE log (id INTEGER PRIMARY KEY, at INTEGER NOT NULL, kind TEXT NOT NULL,
                    sender TEXT NOT NULL, detail TEXT NOT NULL, delivery_id INTEGER)""",
                // The time of the last SMS and the last success, which stay when their rows are deleted.
                "CREATE TABLE latest (what TEXT PRIMARY KEY NOT NULL, at INTEGER NOT NULL)",
            ),
            listOf(
                """CREATE TABLE rule_retry (message_id TEXT NOT NULL, rule_id TEXT NOT NULL, zone TEXT NOT NULL,
                    attempts INTEGER NOT NULL, PRIMARY KEY (message_id, rule_id))""",
            ),
        )
    }
}

internal fun <T> SQLiteDatabase.inTransaction(work: (SQLiteDatabase) -> T): T {
    beginTransaction()
    val result = try {
        work(this).also { setTransactionSuccessful() }
    } catch (e: Throwable) {
        // SQLite may have undone it already, for example on a full disk. Then this fails and would hide the reason.
        runCatching { endTransaction() }.onFailure(e::addSuppressed)
        throw e
    }
    endTransaction()
    return result
}

/** Runs one INSERT, UPDATE or DELETE and returns the number of changed rows. */
internal fun SQLiteDatabase.change(sql: String, vararg args: Any?): Int = compileStatement(sql).use { statement ->
    args.forEachIndexed { i, arg ->
        when (arg) {
            null -> statement.bindNull(i + 1)
            is ByteArray -> statement.bindBlob(i + 1, arg)
            is Number -> statement.bindLong(i + 1, arg.toLong())
            else -> statement.bindString(i + 1, arg as String)
        }
    }
    statement.executeUpdateDelete()
}

/** Reads all rows. SQLite compares [args] as text, except with columns that hold integers. */
internal fun <T> SQLiteDatabase.queryAll(sql: String, vararg args: Any, row: (Cursor) -> T): List<T> =
    rawQuery(sql, Array(args.size) { args[it].toString() }).use { c -> List(c.count) { c.moveToNext(); row(c) } }
