package app.familychat.core.crypto

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.pow

/** The encrypted file is damaged, was tampered with, or does not belong to this key. Nothing of it may be used. */
class AttachmentInvalidException(message: String) : Exception(message)

/**
 * Encrypts files for sending, in the format Signal uses for attachments, built only from the platform's own primitives:
 * IV (16 bytes) ‖ AES-256-CBC(file ‖ zero padding) ‖ HMAC-SHA-256(IV ‖ ciphertext) (32 bytes).
 * The key is 64 random bytes per file: the AES key, then the HMAC key.
 */
object AttachmentCipher {
    private const val KEY_BYTES = 64
    private const val IV_BYTES = 16
    private const val MAC_BYTES = 32
    private const val BLOCK = 16
    private const val MIN_PADDED = 541L
    private const val BUFFER = 64 * 1024
    private val random = SecureRandom()

    fun newKey(): ByteArray = ByteArray(KEY_BYTES).also { random.nextBytes(it) }

    /** Files are padded up to size steps about 5 % apart, so the stored size says little about the real one. */
    fun paddedSize(plainSize: Long): Long {
        if (plainSize <= MIN_PADDED) return MIN_PADDED
        var exponent = ceil(ln(plainSize.toDouble()) / ln(1.05))
        var padded = floor(1.05.pow(exponent)).toLong()
        while (padded < plainSize) padded = floor(1.05.pow(++exponent)).toLong()   // guards against rounding at the step edges
        return padded
    }

    /** Length of the encrypted file for a given original size: IV, padded content rounded up by the cipher, HMAC. */
    fun encryptedSize(plainSize: Long): Long = IV_BYTES + (paddedSize(plainSize) / BLOCK + 1) * BLOCK + MAC_BYTES

    /** Plain loop instead of InputStream.readNBytes, which older Android versions do not have. */
    private fun readFully(input: InputStream, into: ByteArray) {
        var got = 0
        while (got < into.size) {
            val n = input.read(into, got, into.size - got)
            if (n < 0) throw AttachmentInvalidException("file ended early")
            got += n
        }
    }

    /** Reads exactly [plainSize] bytes of [input], writes the encrypted file to [out] and returns its SHA-256. */
    fun encrypt(key: ByteArray, input: InputStream, plainSize: Long, out: OutputStream): ByteArray {
        require(key.size == KEY_BYTES) { "key must be $KEY_BYTES bytes" }
        require(plainSize >= 0) { "size must not be negative" }
        val iv = ByteArray(IV_BYTES).also { random.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding").apply { init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, 0, 32, "AES"), IvParameterSpec(iv)) }
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, 32, 32, "HmacSHA256")) }
        val sha = MessageDigest.getInstance("SHA-256")
        fun emit(bytes: ByteArray?) {
            if (bytes == null || bytes.isEmpty()) return
            out.write(bytes); mac.update(bytes); sha.update(bytes)
        }
        emit(iv)
        val buf = ByteArray(BUFFER)
        var left = plainSize
        while (left > 0) {
            val n = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
            if (n < 0) throw IOException("the source ended ${left} bytes early")
            emit(cipher.update(buf, 0, n))
            left -= n
        }
        buf.fill(0)
        var padding = paddedSize(plainSize) - plainSize
        while (padding > 0) {
            val n = minOf(buf.size.toLong(), padding).toInt()
            emit(cipher.update(buf, 0, n))
            padding -= n
        }
        emit(cipher.doFinal())
        val tag = mac.doFinal()
        out.write(tag); sha.update(tag)
        return sha.digest()
    }

    /**
     * Checks [encrypted] against [expectedDigest] and its own HMAC, and only then writes the first [plainSize] bytes of
     * the content to [out]. On any mismatch throws [AttachmentInvalidException] and has written nothing.
     */
    fun decrypt(key: ByteArray, expectedDigest: ByteArray, plainSize: Long, encrypted: File, out: OutputStream) {
        if (key.size != KEY_BYTES) throw AttachmentInvalidException("wrong key length")
        if (plainSize < 0) throw AttachmentInvalidException("negative size")
        val length = encrypted.length()
        if (length != encryptedSize(plainSize)) throw AttachmentInvalidException("file length does not match the announced size")
        val bodyLength = length - MAC_BYTES

        // First pass: the whole file must be the one the sender described, and must carry a valid HMAC.
        val sha = MessageDigest.getInstance("SHA-256")
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, 32, 32, "HmacSHA256")) }
        val tag = ByteArray(MAC_BYTES)
        val buf = ByteArray(BUFFER)
        encrypted.inputStream().use { input ->
            var left = bodyLength
            while (left > 0) {
                val n = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                if (n < 0) throw AttachmentInvalidException("file ended early")
                sha.update(buf, 0, n); mac.update(buf, 0, n)
                left -= n
            }
            readFully(input, tag)
            if (input.read() >= 0) throw AttachmentInvalidException("file changed while reading")
        }
        sha.update(tag)
        val digestOk = MessageDigest.isEqual(sha.digest(), expectedDigest)
        val macOk = MessageDigest.isEqual(mac.doFinal(), tag)
        if (!digestOk || !macOk) throw AttachmentInvalidException("file does not match its checksum")

        // Second pass: decrypt, releasing only the announced number of bytes (the rest is padding).
        try {
            encrypted.inputStream().use { input ->
                val iv = ByteArray(IV_BYTES)
                readFully(input, iv)
                val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding").apply { init(Cipher.DECRYPT_MODE, SecretKeySpec(key, 0, 32, "AES"), IvParameterSpec(iv)) }
                var toRelease = plainSize
                fun release(bytes: ByteArray?) {
                    if (bytes == null || toRelease <= 0) return
                    val n = minOf(bytes.size.toLong(), toRelease).toInt()
                    out.write(bytes, 0, n); toRelease -= n
                }
                var left = bodyLength - IV_BYTES
                while (left > 0) {
                    val n = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                    if (n < 0) throw AttachmentInvalidException("file ended early")
                    release(cipher.update(buf, 0, n))
                    left -= n
                }
                release(cipher.doFinal())
                if (toRelease > 0) throw AttachmentInvalidException("content shorter than announced")
            }
        } catch (e: GeneralSecurityException) {
            throw AttachmentInvalidException("file could not be decrypted")
        }
    }
}
