package io.github.t3st3st3r0n.smsrouter.data

import android.security.keystore.KeyInfo
import io.github.t3st3st3r0n.smsrouter.data.TestStorage.Companion.androidKeys
import io.github.t3st3st3r0n.smsrouter.data.TestStorage.Companion.deleteKeys
import java.io.InputStream
import java.io.OutputStream
import java.security.Key
import java.security.KeyStore
import java.security.KeyStoreException
import java.security.KeyStoreSpi
import java.security.UnrecoverableKeyException
import java.security.cert.Certificate
import java.util.Collections
import java.util.Date
import java.util.Enumeration
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test

class SecretsTest {
    private val text = "fake-secret سلام"

    @Before @After fun clear() = deleteKeys()

    @Test fun opensWhatWasSealed() {
        for (s in listOf("", text, "x".repeat(100_000))) assertEquals(s, Secrets().open(Secrets().seal(s)))
        assertEquals("one key is enough", 1, androidKeys().size())
    }

    @Test fun sealedBytesHideTheTextAndDifferEachTime() {
        val a = Secrets().seal(text)
        assertFalse(a.contentEquals(Secrets().seal(text)))
        assertFalse("fake-secret" in a.toString(Charsets.ISO_8859_1))
    }

    @Test fun damagedBytesGiveNull() {
        val sealed = Secrets().seal(text)
        for (i in sealed.indices) {
            val damaged = sealed.copyOf().also { it[i] = (it[i] + 1).toByte() }
            assertNull("byte $i", Secrets().open(damaged))
        }
        for (size in listOf(0, 1, 9, 21, 30, sealed.size - 1)) assertNull("size $size", Secrets().open(sealed.copyOf(size)))
    }

    @Test fun lostKeyGivesNullAndANewKeyIsMade() {
        val old = Secrets().seal(text)
        deleteKeys()
        assertNull(Secrets().open(old))
        val new = Secrets().seal(text)
        assertNull("the new key is another one", Secrets().open(old))
        assertEquals(text, Secrets().open(new))
    }

    @Test fun keyThatFailsToLoadIsKeptAndWorksLater() {
        val old = Secrets().seal(text)
        val failing = androidKeys().aliases().toList()
        val broken = Secrets { fakeKeys(fails = { it in failing }) }
        assertNull(broken.open(old))
        val new = broken.seal(text)
        assertEquals(text, Secrets().open(old))
        assertEquals(text, Secrets().open(new))
    }

    @Test fun keyThatOnlySeemsToBeGoneIsKept() {
        val old = Secrets().seal(text)
        val hidden = androidKeys().aliases().toList()
        Secrets { fakeKeys(fails = { false }, hidden = hidden) }.seal(text)
        assertEquals(text, Secrets().open(old))
    }

    /** Otherwise saving would report success for something that can never be read. */
    @Test fun newKeyThatCannotBeLoadedIsNotUsed() {
        val broken = Secrets { fakeKeys(fails = { true }) }
        repeat(2) { assertThrows(SecretsException::class.java) { broken.seal(text) } }
        assertEquals("useless keys do not pile up", 0, androidKeys().size())

        val old = Secrets().seal(text)
        assertThrows(SecretsException::class.java) { broken.seal(text) }
        assertEquals("a key that may be in use stays", text, Secrets().open(old))
    }

    @Test fun failedSealThrowsWithoutTheText() {
        val old = Secrets().seal(text)
        val broken = Secrets { throw KeyStoreException("Invented failure") }
        val e = assertThrows(SecretsException::class.java) { broken.seal(text) }
        assertFalse("fake-secret" in e.stackTraceToString())
        assertNull(broken.open(old))
        assertEquals(text, Secrets().open(old))
    }

    @Test fun keyNeedsNoUserAuthentication() {
        Secrets().seal(text)
        val key = androidKeys().let { it.getKey(it.aliases().nextElement(), null) } as SecretKey
        val info = SecretKeyFactory.getInstance(key.algorithm, "AndroidKeyStore").getKeySpec(key, KeyInfo::class.java)
        assertFalse((info as KeyInfo).isUserAuthenticationRequired)
    }
}

/** The real key store, but keys for which [fails] is true cannot be loaded, and [hidden] ones seem to be gone. */
private fun fakeKeys(fails: (String) -> Boolean, hidden: List<String> = emptyList()): KeyStore =
    object : KeyStore(FakeKeys(androidKeys(), fails, hidden), null, "fake") {}.apply { load(null, null) }

private class FakeKeys(val real: KeyStore, val fails: (String) -> Boolean, val hidden: List<String>) : KeyStoreSpi() {
    override fun engineGetKey(alias: String, password: CharArray?): Key? = when {
        alias in hidden -> null
        fails(alias) -> throw UnrecoverableKeyException("Invented failure")
        else -> real.getKey(alias, null)
    }

    private fun names() = real.aliases().toList() - hidden.toSet()

    override fun engineAliases(): Enumeration<String> = Collections.enumeration(names())
    override fun engineContainsAlias(alias: String) = alias in names()
    override fun engineSize() = names().size
    override fun engineIsKeyEntry(alias: String) = alias in names()
    override fun engineIsCertificateEntry(alias: String) = false
    override fun engineGetCertificateChain(alias: String): Array<Certificate>? = null
    override fun engineGetCertificate(alias: String): Certificate? = null
    override fun engineGetCertificateAlias(cert: Certificate): String? = null
    override fun engineGetCreationDate(alias: String): Date? = null
    override fun engineLoad(stream: InputStream?, password: CharArray?) = Unit
    override fun engineStore(stream: OutputStream?, password: CharArray?) = Unit
    override fun engineDeleteEntry(alias: String): Unit = real.deleteEntry(alias)
    override fun engineSetKeyEntry(alias: String, key: Key, password: CharArray?, chain: Array<Certificate>?): Unit =
        throw KeyStoreException("Read only")
    override fun engineSetKeyEntry(alias: String, key: ByteArray, chain: Array<Certificate>?): Unit =
        throw KeyStoreException("Read only")
    override fun engineSetCertificateEntry(alias: String, cert: Certificate): Unit =
        throw KeyStoreException("Read only")
}
