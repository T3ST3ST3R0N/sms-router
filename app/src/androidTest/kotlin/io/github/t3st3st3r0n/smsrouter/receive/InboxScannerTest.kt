package io.github.t3st3st3r0n.smsrouter.receive

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import io.github.t3st3st3r0n.smsrouter.data.*
import io.github.t3st3st3r0n.smsrouter.data.TestStorage.Companion.DAY
import org.junit.*
import org.junit.Assert.*

class InboxScannerTest {
    @get:Rule val storage = TestStorage()
    private val june = 1_811_808_000_000L
    private val january = june - 150 * DAY
    private val inbox = SQLiteDatabase.create(null)
    private val store by lazy { MessageStore(storage.open()) }
    private var denied = false
    private val scanner by lazy {
        InboxScanner(store, Settings, Lookup(null)) { columns, where, args, order ->
            if (denied) throw SecurityException()
            inbox.query("sms", columns, where, args, null, null, order)
        }
    }

    @Before fun setup() {
        inbox.execSQL("CREATE TABLE sms(address TEXT, body TEXT, date INTEGER, date_sent INTEGER, sub_id INTEGER)")
        Settings.startForwarding(june, null)
    }

    @After fun close() = inbox.close()

    private fun row(date: Long, sent: Long = date) {
        inbox.insertOrThrow("sms", null, ContentValues().apply {
            put("address", "5550100")
            put("body", "sample ")
            put("date", date)
            put("date_sent", sent)
        })
    }

    @Test fun scanFindsMissedOnce() {
        row(june)
        row(june)
        assertEquals(2, scanner.scan(june))
        assertEquals(0, scanner.scan(june))
        assertEquals(2, store.unevaluated().map { it.id }.distinct().size)
    }

    @Test fun scanIgnoresBeforeForwardingSince() {
        row(june - 1)
        assertEquals(0, scanner.scan(june))
    }

    @Test fun smallCarrierSkewDoesNotExposePreSetupSms() {
        row(june - 10000, june + 10000)
        row(june, june - 10000)
        assertEquals(1, scanner.scan(june + 60000))
        assertEquals(june, store.unevaluated().single().receivedAt)
        Settings.lastInboxCheck = june + 5 * DAY
        assertEquals(0, scanner.scan(june + 2 * DAY))
    }

    @Test fun scanFindsRowThatAppearsLateWithOldDate() {
        scanner.scan(june + 2 * DAY)
        row(june)
        assertEquals(1, scanner.scan(june + 3 * DAY))
        assertEquals(0, scanner.scan(june + 10 * DAY))
        row(june + 11 * DAY)
        assertEquals(1, scanner.scan(june + 11 * DAY + 7 * DAY))
    }

    @Test fun scanWithoutPermissionReturnsZeroAndDoesNotMoveLastCheck() {
        denied = true
        assertEquals(0, scanner.scan(june))
        assertEquals(0L, Settings.lastInboxCheck)
    }

    @Test fun futureCheckpointLooksBackThirtyDaysWithoutRetreating() {
        Settings.lastInboxCheck = june + 100 * DAY
        row(june + DAY)
        assertEquals(1, scanner.scan(june + 30 * DAY))
        assertEquals(june + 100 * DAY, Settings.lastInboxCheck)
    }

    @Test fun firstRuleChecksInboxEvidenceBeforeChoosingStart() {
        Settings.forwardingSince = 0
        row(System.currentTimeMillis() + 150 * DAY)
        val config = ConfigStore(storage.open(), Secrets(), scanner::newestSent)
        config.saveRule(io.github.t3st3st3r0n.smsrouter.core.SampleConfig.sms.copy(enabled = true))
        assertEquals(Long.MAX_VALUE, Settings.forwardingSince)
    }

    @Test fun clockFallsBackAfterSetup() {
        Settings.lastInboxCheck = june
        row(june - DAY)
        row(january, june + DAY)
        assertEquals(1, scanner.scan(january))
        assertEquals(january, store.unevaluated().single().receivedAt)
        assertEquals(june, Settings.forwardingSince)
        assertEquals(june, Settings.lastInboxCheck)
    }

    @Test fun farFutureSentDateCannotDisableInboxRecovery() {
        val now = System.currentTimeMillis()
        row(now - DAY, now + 20000 * DAY)
        row(now - DAY)
        assertEquals(now - DAY, scanner.newestSent())
        Settings.forwardingSince = 0
        val config = ConfigStore(storage.open(), Secrets(), scanner::newestSent)
        config.saveRule(io.github.t3st3st3r0n.smsrouter.core.SampleConfig.sms.copy(enabled = true))
        assertTrue(Settings.forwardingSince in now until Long.MAX_VALUE)
        val after = Settings.forwardingSince + 1
        row(after)
        scanner.scan(after)
        assertTrue(store.unevaluated().any { it.receivedAt == after })
        assertEquals("a corrupt sent date must not expose a pre-setup message", 1, store.unevaluated().size)
    }
}
