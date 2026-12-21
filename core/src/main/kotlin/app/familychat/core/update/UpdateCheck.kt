package app.familychat.core.update

import app.familychat.protocol.AppRelease
import java.io.File
import java.security.MessageDigest

/** Deciding whether the server offers a newer app, and whether a downloaded file is the one it described. */
object UpdateCheck {
    fun isNewer(release: AppRelease?, ownVersionCode: Int): Boolean = release != null && release.versionCode > ownVersionCode

    /**
     * True if [file] has exactly the size and checksum of [release]. This catches a broken or swapped download before
     * the person is asked to install it; that the file really is this app is checked by Android, which refuses any
     * update not signed with the key of the installed app.
     */
    fun verify(file: File, release: AppRelease): Boolean {
        if (!file.isFile || file.length() != release.size) return false
        val digest = MessageDigest.getInstance("SHA-256")
        return try {
            file.inputStream().use { input ->
                val buf = ByteArray(64 * 1024)
                while (true) { val n = input.read(buf); if (n < 0) break; digest.update(buf, 0, n) }
            }
            digest.digest().joinToString("") { "%02x".format(it) }.equals(release.sha256, ignoreCase = true)
        } catch (e: java.io.IOException) { false }
    }
}
