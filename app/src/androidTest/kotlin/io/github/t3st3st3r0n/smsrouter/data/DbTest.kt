package io.github.t3st3st3r0n.smsrouter.data

import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteFullException
import io.github.t3st3st3r0n.smsrouter.data.TestStorage.Companion.DAY
import io.github.t3st3st3r0n.smsrouter.data.TestStorage.Companion.sms
import java.io.File
import java.io.RandomAccessFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class DbTest {
    @get:Rule val storage = TestStorage()

    private fun Db.pragma(name: String) = transaction { DatabaseUtils.stringForQuery(it, "PRAGMA $name", null) }

    /** Fills the database with messages, closes it and overwrites pages. The first page is number 1. */
    private fun damage(firstPage: (Db) -> Int, count: Int = Int.MAX_VALUE) {
        val db = storage.open()
        repeat(50) { MessageStore(db).acceptBroadcast(sms("text $it ".repeat(50))) }
        val pageSize = db.pragma("page_size").toLong()
        val start = (firstPage(db) - 1) * pageSize
        db.close()
        RandomAccessFile(storage.file, "rw").use {
            it.seek(start)
            it.write(ByteArray(minOf(count * pageSize, it.length() - start).toInt()) { 0x55 })
        }
        assertEquals(0L, Settings.databaseDamagedAt)
    }

    @Test fun commitsSurviveAPowerCut() {
        val db = storage.open()
        MessageStore(db).acceptBroadcast(sms("a"))
        assertEquals("wal", db.pragma("journal_mode"))
        assertEquals("FULL", "2", db.pragma("synchronous"))
        assertEquals("1", db.pragma("secure_delete"))
    }

    @Test fun failedTransactionChangesNothing() {
        val db = storage.open()
        assertThrows(IllegalStateException::class.java) {
            db.transaction { t ->
                t.execSQL("INSERT INTO rules (id, position, json) VALUES ('r1', 0, '{}')")
                error("Invented failure")
            }
        }
        assertEquals(0L, db.read { DatabaseUtils.queryNumEntries(it, "rules") })
    }

    @Test fun fullDiskThrowsAndTheMessageIsStillNew() {
        val db = storage.open()
        val store = MessageStore(db)
        store.acceptBroadcast(sms("a"))
        val pages = db.pragma("page_count").toLong()
        val large = sms("b".repeat(100_000))
        db.pragma("max_page_count=$pages")
        assertThrows(SQLiteFullException::class.java) { store.acceptBroadcast(large) }
        assertThrows(SQLiteFullException::class.java) { store.acceptInbox(listOf(large)) }
        db.pragma("max_page_count=${pages + 10_000}")
        assertTrue(store.acceptBroadcast(large))
        assertEquals(2, store.unevaluated().size)
    }

    @Test fun fileThatIsNoDatabaseIsKeptAside() {
        damage({ 1 })
        assertNewDatabaseWorksAtOnce()
        assertEquals(0x55, storage.copies().single().readBytes()[0].toInt())
    }

    @Test fun fileWithOnlyTheFirstPageLeftIsKeptAside() {
        damage({ 2 })
        assertNewDatabaseWorksAtOnce()
        assertEquals(1, storage.copies().size)
    }

    private fun assertNewDatabaseWorksAtOnce() {
        val store = MessageStore(storage.open())
        assertTrue(store.acceptBroadcast(sms("new")))
        assertEquals(listOf("new"), store.unevaluated().map { it.body })
        assertTrue(Settings.databaseDamagedAt > 0)
    }

    @Test fun damageFoundLaterThrowsOnceAndIsKeptAside() {
        damage({ db ->
            db.read { DatabaseUtils.longForQuery(it, "SELECT rootpage FROM sqlite_master WHERE name = 'messages'", null) }.toInt()
        }, count = 1)

        val store = MessageStore(storage.open())
        assertThrows(SQLiteDatabaseCorruptException::class.java) { store.unevaluated() }
        assertTrue(Settings.databaseDamagedAt > 0)
        assertEquals(1, storage.copies().size)
        assertTrue(store.acceptBroadcast(sms("new")))
        assertEquals(listOf("new"), MessageStore(storage.open()).unevaluated().map { it.body })
    }

    /** The first one most likely holds the real data, and the later ones are nearly empty. */
    @Test fun firstDamagedCopyIsNeverReplaced() {
        for (i in 1..5) {
            storage.file.writeBytes(ByteArray(4096) { i.toByte() })
            storage.open().apply { eraseOldPages() }.close()
            assertEquals(maxOf(0, i - 3), Settings.replacedCopies)
        }
        assertEquals(listOf(1, 2, 5), storage.copies().map { it.readBytes()[0].toInt() })
    }

    @Test fun onlyTheUserDeletesDamagedCopies() {
        storage.file.writeBytes(ByteArray(4096) { 1 })
        val db = storage.open()
        val store = MessageStore(db)
        store.acceptBroadcast(sms("a"))
        File("${storage.copies().single().path}-wal").writeText("x")
        store.prune(System.currentTimeMillis() + 1000 * DAY, 7)
        assertEquals(1, storage.copies().size)

        assertTrue(db.deleteDamagedCopies())
        assertEquals(emptyList<File>(), storage.files().filter { "damaged" in it.name })
        assertEquals("the database in use stays", 1, store.unevaluated().size)
    }

    /** It runs after a commit, so throwing would say that nothing was stored. */
    @Test fun cleaningNeverThrows() {
        storage.file.writeBytes(ByteArray(4096) { 1 })
        val db = storage.open()
        storage.breakSettings()
        db.eraseOldPages()
        assertEquals("not without a record", emptyList<File>(), storage.copies())
        storage.repairSettings()
        assertTrue(MessageStore(db).acceptBroadcast(sms("a")))
        assertEquals(1, storage.copies().size)
        assertTrue(Settings.databaseDamagedAt > 0)
    }

    @Test fun versionOneUpgradeKeepsStoredSms() {
        val db = storage.open()
        val message = sms("sample pending")
        MessageStore(db).acceptBroadcast(message)
        db.transaction {
            it.execSQL("DROP TABLE IF EXISTS rule_retry")
            it.version = 1
        }
        db.close()
        val upgraded = MessageStore(storage.open())
        assertEquals(listOf(message), upgraded.unevaluated())
        assertTrue(upgraded.ruleRetries().isEmpty())
        assertEquals(0L, Settings.databaseDamagedAt)
    }

    @Test fun newerDatabaseIsRefusedAndStays() {
        val db = storage.open()
        MessageStore(db).acceptBroadcast(sms("a"))
        db.transaction { it.version = 99 }
        db.close()
        assertThrows(SQLiteException::class.java) { MessageStore(storage.open()).unevaluated() }
        SQLiteDatabase.openDatabase(storage.file.path, null, SQLiteDatabase.OPEN_READWRITE).use {
            assertEquals(1L, DatabaseUtils.queryNumEntries(it, "messages"))
            assertNotEquals(0, it.version)
        }
        assertEquals(emptyList<File>(), storage.copies())
    }
}
