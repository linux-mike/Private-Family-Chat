package app.familychat.core.update

import app.familychat.protocol.AppRelease
import java.io.File
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class UpdateCheckTest {
    private val bytes = ByteArray(70_000) { (it * 31).toByte() }
    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }
    private fun file(b: ByteArray) = File.createTempFile("fc-update", ".apk").apply { deleteOnExit(); writeBytes(b) }
    private val release = AppRelease(6, "0.5.0", sha(bytes), bytes.size.toLong())

    @Test fun `only a higher version code is an update`() {
        assertTrue(UpdateCheck.isNewer(release, 5))
        assertFalse(UpdateCheck.isNewer(release, 6))
        assertFalse(UpdateCheck.isNewer(release, 7))
        assertFalse(UpdateCheck.isNewer(null, 5))
    }

    @Test fun `the file the server described is accepted`() = assertTrue(UpdateCheck.verify(file(bytes), release))

    @Test fun `a download that was cut short is refused`() = assertFalse(UpdateCheck.verify(file(bytes.copyOf(69_999)), release))

    @Test fun `a file of the right size with other content is refused`() =
        assertFalse(UpdateCheck.verify(file(bytes.copyOf().also { it[1234] = (it[1234] + 1).toByte() }), release))

    @Test fun `a longer file is refused`() = assertFalse(UpdateCheck.verify(file(bytes + 1), release))

    @Test fun `a file that is not there is refused`() = assertFalse(UpdateCheck.verify(File("/nonexistent/fc.apk"), release))

    @Test fun `the checksum is compared whatever its letter case`() =
        assertTrue(UpdateCheck.verify(file(bytes), release.copy(sha256 = release.sha256.uppercase())))
}
