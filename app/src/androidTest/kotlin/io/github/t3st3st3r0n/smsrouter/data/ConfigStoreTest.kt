package io.github.t3st3st3r0n.smsrouter.data

import android.database.sqlite.SQLiteConstraintException
import io.github.t3st3st3r0n.smsrouter.core.Config
import io.github.t3st3st3r0n.smsrouter.core.Outcome
import io.github.t3st3st3r0n.smsrouter.core.RuleResult
import io.github.t3st3st3r0n.smsrouter.core.SampleConfig
import io.github.t3st3st3r0n.smsrouter.data.TestStorage.Companion.sms
import java.security.KeyStoreException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ConfigStoreTest {
    @get:org.junit.Rule val storage = TestStorage()

    private val sample = SampleConfig.config
    private val empty = Config(emptyList(), emptyList())
    private val noKeys = Secrets { throw KeyStoreException("Invented failure") }

    private var count = 0

    private fun open(secrets: Secrets = Secrets()) = ConfigStore(storage.open(), secrets)

    /** One waiting delivery for each destination of [ruleId]. */
    private fun addDeliveries(ruleId: String = "r1") {
        val store = MessageStore(storage.open())
        val m = sms("body for $ruleId, number ${count++}")
        store.acceptBroadcast(m)
        store.finishEvaluation(m.id, listOf(RuleResult(sample.rules.first { it.id == ruleId }, Outcome.MATCHED, emptyList())))
    }

    private fun waiting() = MessageStore(storage.open()).due(System.currentTimeMillis())

    @Test fun startsEmpty() {
        assertEquals(empty, open().load())
        assertEquals(emptyList<String>(), open().lostDestinationIds())
    }

    @Test fun configSurvivesReopen() {
        val c = sample.copy(incompleteIds = setOf("d2", "d4"))
        open().replaceAll(c)
        assertEquals(c, open().load())
    }

    @Test fun savingAddsAtTheEndAndUpdatesInPlace() {
        val store = open()
        sample.destinations.forEach(store::saveDestination)
        sample.rules.forEach(store::saveRule)
        assertEquals(sample, open().load())
        store.saveRule(sample.rules[0].copy(name = "New"))
        store.saveDestination(sample.destinations[1].copy(name = "New"))
        assertEquals(listOf("New", sample.rules[1].name), open().load().rules.map { it.name })
        assertEquals(listOf("d1", "d2", "d3", "d4"), open().load().destinations.map { it.id })
        assertEquals("New", open().load().destinations[1].name)
    }

    @Test fun savedDestinationIsNoLongerIncomplete() {
        val store = open()
        store.replaceAll(sample.copy(incompleteIds = setOf("d1", "d2")))
        store.saveDestination(SampleConfig.hook)
        assertEquals(setOf("d2"), open().load().incompleteIds)
    }

    @Test fun reorderRules() {
        val store = open()
        val rules = listOf("a", "b", "c", "d").map { sample.rules[0].copy(id = it) }
        rules.forEach(store::saveRule)
        store.reorderRules(listOf("d", "gone", "b"))
        assertEquals("rules that are not listed stay behind", listOf("d", "b", "a", "c"), open().load().rules.map { it.id })
    }

    @Test fun deletingARuleKeepsItsDeliveries() {
        open().replaceAll(sample)
        addDeliveries()
        open().deleteRule("r1")
        assertEquals(listOf("r2"), open().load().rules.map { it.id })
        assertEquals(listOf("d1", "d2"), waiting().map { it.destinationId })
    }

    @Test fun deletingADestinationFailsItsWaitingDeliveries() {
        open().replaceAll(sample)
        addDeliveries("r1")
        addDeliveries("r2")
        val failed = waiting().first { it.destinationId == "d1" }
        MessageStore(storage.open()).markFailed(failed.id, "400")
        addDeliveries("r1")

        open().deleteDestination("d1")
        assertEquals(listOf("d2", "d3", "d4"), open().load().destinations.map { it.id })
        assertEquals(setOf("d2", "d3"), waiting().map { it.destinationId }.toSet())
        assertEquals("previous and newly failed ones stay", 2, MessageStore(storage.open()).counts().failed)

        assertTrue(storage.contains("body for r2"))
        open().deleteDestination("d3")
        assertTrue("the failed delivery still needs its text", storage.contains("body for r2"))
        assertTrue(storage.contains("body for r1"))
    }

    @Test fun replaceAllDeletesWhatIsMissing() {
        open().replaceAll(sample)
        addDeliveries("r2")
        val c = Config(listOf(SampleConfig.form), listOf(SampleConfig.sms.copy(destinationIds = listOf("d2"))))
        open().replaceAll(c)
        assertEquals(c, open().load())
        assertEquals(emptyList<Delivery>(), waiting())
    }

    @Test fun failedReplaceAllChangesNothing() {
        open().replaceAll(sample)
        val twice = Config(listOf(SampleConfig.form), listOf(SampleConfig.sms, SampleConfig.sms))
        assertThrows(SQLiteConstraintException::class.java) { open().replaceAll(twice) }
        assertEquals(sample, open().load())
    }

    @Test fun addressAndTokenAreNotReadableInDatabaseFile() {
        val db = storage.open()
        ConfigStore(db, Secrets()).replaceAll(sample)
        ConfigStore(db, Secrets()).saveDestination(SampleConfig.hook)
        fun check() {
            for (s in listOf("fake-secret", "example.com", "example.org", "192.0.2.1", "X-Key", "proxy.example", SampleConfig.hook.name)) {
                assertFalse(s, storage.contains(s))
            }
            assertTrue("rules are readable, so the search works", storage.contains("com.example.app"))
        }
        check()
        db.close()
        check()
    }

    @Test fun nothingIsSavedWithoutEncryption() {
        open().replaceAll(sample)
        val store = open(noKeys)
        assertThrows(SecretsException::class.java) { store.saveDestination(SampleConfig.hook.copy(name = "New")) }
        assertThrows(SecretsException::class.java) { store.replaceAll(Config(listOf(SampleConfig.form), emptyList())) }
        assertEquals(sample, open().load())
    }

    @Test fun lostKeyKeepsDeliveries() {
        open().replaceAll(sample)
        addDeliveries()
        TestStorage.deleteKeys()

        assertEquals(listOf("d1", "d2", "d3", "d4"), open().lostDestinationIds())
        assertEquals(Config(emptyList(), sample.rules), open().load())
        assertEquals(listOf("d1", "d2"), waiting().map { it.destinationId })
        assertTrue(waiting().all { it.state == State.WAITING })

        open().saveDestination(SampleConfig.hook)
        assertEquals(listOf("d2", "d3", "d4"), open().lostDestinationIds())
        assertEquals(listOf(SampleConfig.hook), open().load().destinations)
    }

    @Test fun destinationsComeBackAfterATemporaryFailure() {
        open().replaceAll(sample)
        assertEquals(4, open(noKeys).lostDestinationIds().size)
        assertEquals(emptyList<Any>(), open(noKeys).load().destinations)
        assertEquals(sample, open().load())
    }

    @Test fun importKeepsDestinationsThatCannotBeOpened() {
        open().replaceAll(sample.copy(incompleteIds = setOf("d1")))
        addDeliveries()
        TestStorage.deleteKeys()
        val store = open()
        store.replaceAll(store.load().let { it.copy(destinations = it.destinations + SampleConfig.open.copy(id = "new")) })
        assertEquals(listOf("d1", "d2", "d3", "d4"), open().lostDestinationIds())
        assertEquals(listOf("new"), open().load().destinations.map { it.id })
        assertEquals(2, waiting().size)
    }

    /** The key fails while the configuration is read, and works again when the import is saved. */
    @Test fun importKeepsDestinationsThatWereMissingWhenItWasMade() {
        open().replaceAll(sample)
        var works = false
        val store = open(Secrets { if (works) TestStorage.androidKeys() else throw KeyStoreException("Invented failure") })
        val shown = store.load()
        works = true
        store.replaceAll(shown)
        assertEquals(sample, open().load())
    }

    @Test fun firstEnabledRuleStartsForwarding() {
        val store = open()
        val off = sample.rules[0].copy(enabled = false)
        store.saveRule(off)
        store.replaceAll(Config(emptyList(), listOf(off)))
        assertEquals(0L, Settings.forwardingSince)

        val before = System.currentTimeMillis()
        store.saveRule(off.copy(enabled = true))
        val since = Settings.forwardingSince
        assertTrue(since in before..System.currentTimeMillis())

        Settings.forwardingSince = 5
        store.saveRule(off)
        store.saveRule(off.copy(enabled = true))
        assertEquals("only the first time", 5L, Settings.forwardingSince)
    }

    @Test fun savingARuleCorrectsAStartInTheFuture() {
        MessageStore(storage.open()).acceptBroadcast(sms("shows the right time"))
        val before = System.currentTimeMillis()
        Settings.forwardingSince = before + TestStorage.DAY
        open().saveRule(sample.rules[1])
        assertTrue(Settings.forwardingSince in before..System.currentTimeMillis())
    }

    @Test fun firstRuleWaitsWhileTheClockIsBehind() {
        val june = System.currentTimeMillis() + 150 * TestStorage.DAY
        MessageStore(storage.open()).acceptBroadcast(sms("sent in June", june))
        open().saveRule(sample.rules[1])
        assertTrue("the inbox may hold older messages up to June", Settings.forwardingSince > june)
    }

    /** The Keystore can be slow, and an SMS must not wait for it. */
    @Test fun databaseIsFreeWhileTheKeystoreWorks() {
        open().replaceAll(sample)
        val db = storage.open()
        val thread = Executors.newSingleThreadExecutor()
        var calls = 0
        val store = ConfigStore(db, Secrets {
            calls++
            thread.submit { MessageStore(db).counts() }.get(5, TimeUnit.SECONDS)
            TestStorage.androidKeys()
        })
        assertEquals(sample, store.load())
        assertEquals(emptyList<String>(), store.lostDestinationIds())
        store.saveDestination(SampleConfig.hook)
        store.replaceAll(Config(listOf(SampleConfig.form), emptyList()))
        assertEquals(listOf(SampleConfig.form), open().load().destinations)
        assertTrue(calls > 0)
        thread.shutdown()
    }

    @Test fun importWithAnEnabledRuleStartsForwarding() {
        open().replaceAll(sample)
        assertTrue(Settings.forwardingSince > 0)
    }
}
