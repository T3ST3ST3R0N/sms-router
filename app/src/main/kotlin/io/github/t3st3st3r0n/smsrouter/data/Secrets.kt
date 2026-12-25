package io.github.t3st3st3r0n.smsrouter.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.security.SecureRandom
import java.security.UnrecoverableKeyException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Nothing was encrypted, so nothing may be saved. */
class SecretsException(cause: Throwable) : Exception("The Android Keystore could not encrypt", cause)

/**
 * Encrypts with AES-GCM and a key that never leaves the Android Keystore. The key works while the phone is locked.
 *
 * On some phones a key fails to load, for a moment or for good. So a key is never replaced or deleted: if none works,
 * [seal] adds another one. The sealed bytes name their key, and can be opened again as soon as that key works. Only a
 * new key that does not work is deleted at once, because nothing uses it.
 *
 * Sealed bytes: format version (1), key id (8), nonce (12), then the encrypted text with its 16 byte tag.
 */
class Secrets(private val openKeyStore: () -> KeyStore = ::androidKeyStore) {
    /** Throws [SecretsException] if Android cannot encrypt. */
    fun seal(plain: String): ByteArray = synchronized(LOCK) {
        try {
            val keys = openKeyStore()
            val ids = keys.aliases().toList().filter { it.startsWith(ALIAS) }.map { it.removePrefix(ALIAS) }.sorted()
            ids.firstNotNullOfOrNull { id -> runCatching { encrypt(id, load(keys, id), plain) }.getOrNull() }
                ?: sealWithNewKey(keys, plain)
        } catch (e: Exception) {
            throw SecretsException(e)
        }
    }

    private fun sealWithNewKey(keys: KeyStore, plain: String): ByteArray {
        val id = newId()
        try {
            return encrypt(id, newKey(id), plain)
        } catch (e: Exception) {
            runCatching { keys.deleteEntry(ALIAS + id) }
            throw e
        }
    }

    /** Returns null for any failure. It may be temporary, so never delete [sealed] because of it. */
    fun open(sealed: ByteArray): String? = try {
        require(sealed.size > HEADER_BYTES && sealed[0] == VERSION)
        val id = sealed.copyOfRange(1, 1 + ID_BYTES).toHex()
        val cipher = Cipher.getInstance(CIPHER)
        cipher.init(
            Cipher.DECRYPT_MODE, load(openKeyStore(), id), GCMParameterSpec(TAG_BITS, sealed, 1 + ID_BYTES, NONCE_BYTES),
        )
        cipher.doFinal(sealed, HEADER_BYTES, sealed.size - HEADER_BYTES).toString(Charsets.UTF_8)
    } catch (e: Exception) {
        null
    }

    private fun encrypt(id: String, key: SecretKey, plain: String): ByteArray {
        val cipher = Cipher.getInstance(CIPHER)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val nonce = cipher.iv
        check(nonce.size == NONCE_BYTES)
        val sealed = byteArrayOf(VERSION) + id.hexToBytes() + nonce + cipher.doFinal(plain.toByteArray())
        // Some phones make keys that cannot be loaded.
        check(open(sealed) == plain) { "The key does not work" }
        return sealed
    }

    private fun load(keys: KeyStore, id: String): SecretKey =
        keys.getKey(ALIAS + id, null) as SecretKey? ?: throw UnrecoverableKeyException("No such key")

    private fun newId() = ByteArray(ID_BYTES).also(SecureRandom()::nextBytes).toHex()

    private fun newKey(id: String): SecretKey {
        val purposes = KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        val spec = KeyGenParameterSpec.Builder(ALIAS + id, purposes)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER).apply { init(spec) }.generateKey()
    }

    private fun ByteArray.toHex() = joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }

    private fun String.hexToBytes() = chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private companion object {
        /** One at a time, so that two calls do not both make a first key. */
        val LOCK = Any()
        const val PROVIDER = "AndroidKeyStore"
        const val ALIAS = "destinations-"
        const val CIPHER = "AES/GCM/NoPadding"
        const val VERSION: Byte = 1
        const val ID_BYTES = 8
        const val NONCE_BYTES = 12
        const val HEADER_BYTES = 1 + ID_BYTES + NONCE_BYTES
        const val TAG_BITS = 128

        fun androidKeyStore(): KeyStore = KeyStore.getInstance(PROVIDER).apply { load(null) }
    }
}
