package app.familychat.core.crypto

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AttachmentCipherTest {
    private val dir: File = Files.createTempDirectory("fc-att").toFile().apply { deleteOnExit() }

    private class Sealed(val key: ByteArray, val digest: ByteArray, val file: File, val plain: ByteArray)

    private fun seal(plain: ByteArray, key: ByteArray = AttachmentCipher.newKey()): Sealed {
        val f = File(dir, "blob-${Random.nextLong()}")
        val digest = f.outputStream().use { AttachmentCipher.encrypt(key, ByteArrayInputStream(plain), plain.size.toLong(), it) }
        return Sealed(key, digest, f, plain)
    }

    private fun open(s: Sealed, key: ByteArray = s.key, digest: ByteArray = s.digest, size: Long = s.plain.size.toLong(), file: File = s.file): ByteArray =
        ByteArrayOutputStream().also { AttachmentCipher.decrypt(key, digest, size, file, it) }.toByteArray()

    /** Asserts the file is refused and that not a single byte was released. */
    private fun assertRefused(s: Sealed, key: ByteArray = s.key, digest: ByteArray = s.digest, size: Long = s.plain.size.toLong(), file: File = s.file) {
        val out = ByteArrayOutputStream()
        assertFailsWith<AttachmentInvalidException> { AttachmentCipher.decrypt(key, digest, size, file, out) }
        assertEquals(0, out.size(), "bytes were released before the check failed")
    }

    @Test fun `files of every size come back byte for byte`() {
        for (n in listOf(0, 1, 15, 16, 17, 540, 541, 542, 70_000, 1024 * 1024 + 3)) {
            val s = seal(Random.nextBytes(n))
            assertContentEquals(s.plain, open(s), "size $n")
        }
    }

    @Test fun `keys are 64 random bytes`() {
        val a = AttachmentCipher.newKey(); val b = AttachmentCipher.newKey()
        assertEquals(64, a.size); assertFalse(a.contentEquals(b))
    }

    @Test fun `the stored size reveals only a size step, not the real size`() {
        assertEquals(seal(ByteArray(1)).file.length(), seal(ByteArray(500)).file.length())
        val big = seal(ByteArray(100_000)).file.length(); val bigger = seal(ByteArray(100_001)).file.length()
        assertEquals(big, bigger)
        assertEquals(541, AttachmentCipher.paddedSize(0)); assertEquals(541, AttachmentCipher.paddedSize(541))
        for (n in listOf(542L, 10_000L, 5_000_000L, 100L * 1024 * 1024)) {
            val p = AttachmentCipher.paddedSize(n)
            assertTrue(p >= n && p <= n * 106 / 100 + 1, "padded $n to $p")
        }
    }

    @Test fun `the same file encrypts differently every time`() {
        val plain = Random.nextBytes(2000); val key = AttachmentCipher.newKey()
        assertFalse(seal(plain, key).file.readBytes().contentEquals(seal(plain, key).file.readBytes()))
    }

    @Test fun `the encrypted file does not contain the content`() {
        val plain = "holiday photo of the whole family ".repeat(200).toByteArray()
        val stored = String(seal(plain).file.readBytes(), Charsets.ISO_8859_1)
        assertFalse(stored.contains("holiday"))
    }

    @Test fun `a single changed byte anywhere is refused`() {
        val s = seal(Random.nextBytes(5000))
        val original = s.file.readBytes()
        for (pos in listOf(0, 8, 16, 100, original.size / 2, original.size - 33, original.size - 32, original.size - 1)) {
            val bad = original.copyOf().also { it[pos] = (it[pos].toInt() xor 1).toByte() }
            val f = File(dir, "bad-$pos").apply { writeBytes(bad) }
            assertRefused(s, file = f)
            // Even if the attacker also supplies a matching digest (he cannot: it is inside the encrypted message), the HMAC still refuses.
            assertRefused(s, file = f, digest = java.security.MessageDigest.getInstance("SHA-256").digest(bad))
        }
    }

    @Test fun `a cut-off or extended file is refused`() {
        val s = seal(Random.nextBytes(5000))
        val bytes = s.file.readBytes()
        for (cut in listOf(bytes.copyOf(bytes.size - 1), bytes.copyOf(bytes.size - 16), bytes.copyOf(40), ByteArray(0), bytes + ByteArray(16))) {
            assertRefused(s, file = File(dir, "cut-${cut.size}").apply { writeBytes(cut) })
        }
    }

    @Test fun `the wrong key or the wrong digest is refused`() {
        val s = seal(Random.nextBytes(3000))
        assertRefused(s, key = AttachmentCipher.newKey())
        assertRefused(s, digest = ByteArray(32))
        assertRefused(s, key = s.key.copyOf(32))
    }

    @Test fun `a claimed size larger than the content is refused`() {
        val s = seal(Random.nextBytes(3000))
        assertRefused(s, size = AttachmentCipher.paddedSize(3000) + 1)
        assertRefused(s, size = -1)
    }

    @Test fun `encrypting fails when the source is shorter than announced`() {
        val out = ByteArrayOutputStream()
        assertFailsWith<java.io.IOException> { AttachmentCipher.encrypt(AttachmentCipher.newKey(), ByteArrayInputStream(ByteArray(10)), 20, out) }
    }
}
