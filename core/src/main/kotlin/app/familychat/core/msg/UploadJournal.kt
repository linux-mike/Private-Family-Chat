package app.familychat.core.msg

import app.familychat.core.crypto.AttachmentCipher
import app.familychat.protocol.b64
import app.familychat.protocol.unb64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.File
import java.util.UUID

/**
 * What the phone keeps of a large file while it goes up: the encrypted copy, its key, and the upload the server
 * knows it by. With it a connection that drops, or the app being closed, costs one piece instead of the whole file.
 * Everything lives in [dir], under names made from the message's id alone.
 */
class UploadJournal(private val dir: File) {
    class Entry(val sealed: File, val key: ByteArray, val digest: ByteArray, val plainSize: Long, val uploadId: String?)

    private data class Note(val key: String, val digest: String, val size: Long, val modified: Long, val uploadId: String? = null) {
        fun toJson(): String = buildJsonObject {
            put("key", key); put("digest", digest); put("size", size); put("modified", modified)
            if (uploadId != null) put("uploadId", uploadId)
        }.toString()
    }

    private fun noteOf(text: String): Note? {
        val o = Json.parseToJsonElement(text).jsonObject
        fun str(k: String) = o[k]?.jsonPrimitive?.takeIf { it.isString }?.content
        return Note(str("key") ?: return null, str("digest") ?: return null, o["size"]?.jsonPrimitive?.longOrNull ?: return null,
            o["modified"]?.jsonPrimitive?.longOrNull ?: return null, str("uploadId"))
    }

    private fun name(messageId: String) = "up-" + UUID.nameUUIDFromBytes(messageId.toByteArray())
    /** Where the encrypted copy of this message's file belongs. Write it elsewhere first and move it here when complete. */
    fun sealedFile(messageId: String) = File(dir, name(messageId) + ".sealed")
    private fun noteFile(messageId: String) = File(dir, name(messageId) + ".json")

    private fun read(messageId: String): Note? = try {
        noteFile(messageId).takeIf { it.isFile }?.let { noteOf(it.readText()) }
    } catch (e: Exception) { null }

    private fun write(messageId: String, note: Note) {
        dir.mkdirs()
        val part = File(dir, name(messageId) + ".json.part")
        part.writeText(note.toJson())
        if (!part.renameTo(noteFile(messageId))) { noteFile(messageId).delete(); part.renameTo(noteFile(messageId)) }
    }

    /** What was kept for this message, if it still fits [source] as it is now; otherwise nothing is kept any longer. */
    fun find(messageId: String, source: File): Entry? {
        val note = read(messageId)
        val sealed = sealedFile(messageId)
        val fits = note != null && sealed.isFile && source.length() == note.size && source.lastModified() == note.modified &&
            sealed.length() == AttachmentCipher.encryptedSize(note.size)
        if (!fits) { drop(messageId); return null }
        return try { Entry(sealed, note!!.key.unb64(), note.digest.unb64(), note.size, note.uploadId) } catch (e: IllegalArgumentException) { drop(messageId); null }
    }

    /** Notes the encrypted copy already lying at [sealedFile]. */
    fun put(messageId: String, key: ByteArray, digest: ByteArray, source: File): Entry {
        write(messageId, Note(key.b64(), digest.b64(), source.length(), source.lastModified()))
        return Entry(sealedFile(messageId), key, digest, source.length(), null)
    }

    fun uploadId(messageId: String): String? = read(messageId)?.uploadId

    /** Remembers the server's name for the upload, or forgets it. Does nothing if nothing is kept for the message. */
    fun setUploadId(messageId: String, uploadId: String?) { read(messageId)?.let { write(messageId, it.copy(uploadId = uploadId)) } }

    fun drop(messageId: String) {
        sealedFile(messageId).delete(); noteFile(messageId).delete()
        File(dir, name(messageId) + ".json.part").delete(); File(dir, name(messageId) + ".sealed.part").delete()
    }

    /** Removes what belongs to messages other than [messageIds] and has not been touched for [olderThanMs]. */
    fun keepOnly(messageIds: Collection<String>, olderThanMs: Long = 10 * 60_000L, now: Long = System.currentTimeMillis()) {
        val keep = messageIds.map { name(it) }.toSet()
        dir.listFiles()?.filter { it.name.startsWith("up-") && it.name.substringBefore('.') !in keep && it.lastModified() < now - olderThanMs }?.forEach { it.delete() }
    }
}
