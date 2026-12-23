package app.familychat.android.media

import android.content.Context
import app.familychat.core.msg.OutgoingAttachment
import java.io.File
import java.util.UUID

/** A file made ready for sending: already in the app's own storage, with what the chat needs to know about it. */
class Prepared(val file: File, val meta: OutgoingAttachment)

class MediaTooLargeException : Exception("file is too large to send")
class MediaUnreadableException(cause: Throwable? = null) : Exception("file could not be read", cause)

/** Where the app keeps files. Everything is in the app's private storage; nothing lands in the shared gallery unasked. */
class MediaFiles(context: Context) {
    /** Received files, decrypted and verified. */
    val received = File(context.filesDir, "media/in")
    /** What this phone sent: the shrunk photo, the converted video, the recorded voice note, the document copy. */
    val outgoing = File(context.filesDir, "media/out")
    /** The photos and videos of statuses, one's own and the ones received: kept for the day they are shown. */
    val stories = File(context.filesDir, "media/stories")
    /** Scratch space of the transfer engine. */
    val transfer = File(context.cacheDir, "transfer")
    /** Large files on their way up or down, kept so that a transfer can go on where it stopped. */
    val resumable = File(context.cacheDir, "transfers")
    /** Camera pictures and conversions in progress. */
    val scratch = File(context.cacheDir, "capture")

    fun newOutgoing(extension: String): File = File(outgoing.apply { mkdirs() }, UUID.randomUUID().toString() + extension)
    fun newScratch(extension: String): File = File(scratch.apply { mkdirs() }, UUID.randomUUID().toString() + extension)

    /** True only for a file inside [received] or [outgoing]: nothing else is ever deleted or shared by path. */
    fun owns(path: String): Boolean {
        val canonical = try { File(path).canonicalPath } catch (e: java.io.IOException) { return false }
        return listOf(received, outgoing).any { canonical.startsWith(it.canonicalPath + File.separator) }
    }

    /** Deletes those of [paths] the app owns. */
    fun delete(paths: List<String>) {
        for (p in paths) if (owns(p)) File(p).delete()
    }

    /** Throws away what a camera, a review or a conversion left behind when the app was ended in the middle of it. */
    fun clearScratch() {
        scratch.listFiles()?.forEach { it.deleteRecursively() }
    }

    fun deleteAll() {
        for (dir in listOf(received, outgoing, stories, transfer, scratch)) dir.deleteRecursively()
    }
}
