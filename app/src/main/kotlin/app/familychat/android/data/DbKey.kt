package app.familychat.android.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.io.FileNotFoundException
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * The passphrase of the encrypted database.
 *
 * 32 random bytes that never touch the disk in clear: they are encrypted with an AES-256-GCM key
 * that lives in the Android Keystore (alias [KEYSTORE_ALIAS], generated on the device, not
 * exportable) and the ciphertext is kept in the app-private file `files/db.key`
 * (layout: 12-byte nonce, then ciphertext + 16-byte tag).
 *
 * Only platform primitives are used. The Keystore key needs no user authentication because the
 * connection service must open the database in the background.
 */
object DbKey {
    const val KEYSTORE_ALIAS = "familychat_db_key"
    const val FILE_NAME = "db.key"

    private const val KEY_BYTES = 32
    private const val NONCE_BYTES = 12
    private const val TAG_BITS = 128
    private const val TRANSFORMATION = "AES/GCM/NoPadding"

    /**
     * Returns the database passphrase, creating it on first use. Always the same 32 bytes for one
     * installation. Thread-safe. Does file and Keystore work: do not call on the main thread.
     *
     * @throws java.security.GeneralSecurityException if `db.key` exists but cannot be decrypted
     *   (its Keystore key is gone or the file was damaged). The database is then unreadable; the
     *   key is deliberately *not* replaced silently.
     */
    @Synchronized
    fun getOrCreate(context: Context): ByteArray {
        val file = AtomicFile(File(context.filesDir, FILE_NAME))
        val stored = try {
            file.readFully()
        } catch (_: FileNotFoundException) {
            null
        }
        if (stored != null) return decrypt(stored)

        val key = ByteArray(KEY_BYTES).also { SecureRandom().nextBytes(it) }
        val wrapped = encrypt(key)
        val out = file.startWrite()
        try {
            out.write(wrapped)
            file.finishWrite(out) // fsync + atomic rename
        } catch (e: Exception) {
            file.failWrite(out)
            throw e
        }
        return key
    }

    private fun wrappingKey(): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keyStore.getKey(KEYSTORE_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(KEYSTORE_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build(),
        )
        return generator.generateKey()
    }

    private fun encrypt(plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, wrappingKey()) // the Keystore picks a fresh random nonce
        val nonce = cipher.iv
        check(nonce.size == NONCE_BYTES) { "unexpected GCM nonce length ${nonce.size}" }
        return nonce + cipher.doFinal(plain)
    }

    private fun decrypt(stored: ByteArray): ByteArray {
        if (stored.size <= NONCE_BYTES) throw java.security.GeneralSecurityException("db.key is truncated")
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, wrappingKey(), GCMParameterSpec(TAG_BITS, stored, 0, NONCE_BYTES))
        val key = cipher.doFinal(stored, NONCE_BYTES, stored.size - NONCE_BYTES)
        if (key.size != KEY_BYTES) throw java.security.GeneralSecurityException("db.key has the wrong length")
        return key
    }
}
