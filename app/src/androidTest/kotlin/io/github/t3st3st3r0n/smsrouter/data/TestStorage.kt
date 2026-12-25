package io.github.t3st3st3r0n.smsrouter.data

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import io.github.t3st3st3r0n.smsrouter.core.Message
import io.github.t3st3st3r0n.smsrouter.core.Sim
import io.github.t3st3st3r0n.smsrouter.core.Source
import java.io.File
import java.security.KeyStore
import org.junit.rules.ExternalResource

/** Gives each test empty storage, and removes it afterwards. All message samples in these tests are invented. */
class TestStorage : ExternalResource() {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val opened = ArrayList<Db>()
    val file: File = context.getDatabasePath("test.db")

    override fun before() = clear()

    override fun after() {
        opened.forEach(Db::close)
        clear()
    }

    /** A new connection. An earlier one stays open, as after a killed process. */
    fun open() = Db(context, file.name).also(opened::add)

    /** The database and everything beside it. */
    fun files(): List<File> = file.parentFile!!.listFiles { f -> f.name.startsWith(file.name) }.orEmpty().sorted()

    fun copies(): List<File> = files().filter { ".damaged-" in it.name && !it.name.endsWith("-wal") }

    fun contains(bytes: ByteArray): Boolean = files().any { f ->
        // One character per byte, so that text search finds bytes.
        bytes.toString(Charsets.ISO_8859_1) in f.readBytes().toString(Charsets.ISO_8859_1)
    }

    /** In both encodings that SQLite and the app use. */
    fun contains(text: String) = contains(text.toByteArray()) || contains(text.toByteArray(Charsets.UTF_16BE))

    private fun clear() {
        files().forEach { it.delete() }
        context.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().clear().commit()
        deleteKeys()
    }

    companion object {
        const val T = 1_767_225_600_000
        const val MINUTE = 60_000L
        const val DAY = 86_400_000L

        fun androidKeys(): KeyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

        fun deleteKeys() {
            val keys = androidKeys()
            keys.aliases().toList().forEach(keys::deleteEntry)
        }

        private var count = 0

        fun sms(body: String, sentAt: Long = T, receivedAt: Long = sentAt, sender: String = "+15550100") =
            Message("m${++count}", Source.SMS, sender, "Invented Contact", body, Sim(0, "One"), sentAt, receivedAt)
    }
}
