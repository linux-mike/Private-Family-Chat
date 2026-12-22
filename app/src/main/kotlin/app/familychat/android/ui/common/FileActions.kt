package app.familychat.android.ui.common

import app.familychat.core.text.styled
import android.content.ActivityNotFoundException
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import androidx.core.content.FileProvider
import app.familychat.android.R
import app.familychat.core.msg.ChatMessage
import app.familychat.core.msg.MessageAttachment
import app.familychat.core.util.formatDuration
import app.familychat.protocol.AttachmentKind
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** A content address another app may read, once, for a file in the app's own media folders. */
private fun shareable(context: Context, file: File): Uri = FileProvider.getUriForFile(context, context.packageName + ".files", file)

/** Where the camera app writes a new photo for us. */
fun captureTarget(context: Context, file: File): Uri = shareable(context, file)

/** Opens the file in whatever app the phone has for it. False if there is none. */
fun openFile(context: Context, path: String, mime: String): Boolean = try {
    context.startActivity(
        Intent(Intent.ACTION_VIEW).setDataAndType(shareable(context, File(path)), mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
    )
    true
} catch (e: ActivityNotFoundException) {
    false
} catch (e: IllegalArgumentException) {
    false   // not one of our files
}

fun shareFile(context: Context, path: String, mime: String) {
    try {
        val send = Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, shareable(context, File(path)))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(Intent.createChooser(send, context.getString(R.string.share)))
    } catch (e: ActivityNotFoundException) {
    } catch (e: IllegalArgumentException) {
    }
}

private fun stamp() = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(Date())

/** A name for a saved copy: the sender's file name if there is one, else "FamilyChat_<date>" with a fitting ending. */
fun saveName(att: MessageAttachment): String = att.fileName ?: ("FamilyChat_" + stamp() + when (att.mime) {
    "image/jpeg" -> ".jpg"; "image/png" -> ".png"; "image/webp" -> ".webp"; "image/gif" -> ".gif"
    "video/mp4" -> ".mp4"; "video/webm" -> ".webm"; "audio/mp4" -> ".m4a"; "application/pdf" -> ".pdf"
    else -> ""
})

/** Copies a photo or video into the phone's gallery (Pictures or Movies, folder "Family Chat"). Call off the main thread. */
@RequiresApi(29)
fun saveToGallery(context: Context, path: String, att: MessageAttachment): Boolean {
    val video = att.kind == AttachmentKind.VIDEO
    val collection = if (video) MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
    else MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
    val values = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, saveName(att.copy(fileName = null)))
        put(MediaStore.MediaColumns.MIME_TYPE, att.mime)
        put(MediaStore.MediaColumns.RELATIVE_PATH, (if (video) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_PICTURES) + "/Family Chat")
        put(MediaStore.MediaColumns.IS_PENDING, 1)
    }
    val resolver = context.contentResolver
    val target = try { resolver.insert(collection, values) } catch (e: Exception) { null } ?: return false
    return try {
        resolver.openOutputStream(target)!!.use { out -> File(path).inputStream().use { it.copyTo(out) } }
        resolver.update(target, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        true
    } catch (e: Exception) {
        runCatching { resolver.delete(target, null, null) }
        false
    }
}

/** Copies the file to a place the user picked with the system's "save as" page. Call off the main thread. */
fun saveTo(context: Context, path: String, target: Uri): Boolean = try {
    context.contentResolver.openOutputStream(target)!!.use { out -> File(path).inputStream().use { it.copyTo(out) } }
    true
} catch (e: Exception) {
    false
}

val canSaveToGallery: Boolean get() = Build.VERSION.SDK_INT >= 29

/** What the chat list and a notification say about a message: its text, or what kind of file it carries. */
fun previewText(context: Context, m: ChatMessage): String {
    if (m.deleted) return context.getString(if (m.outgoing) R.string.deleted_by_you else R.string.deleted_message)
    // a poll, an event, a contact or a place is named by the first line of its words: its mark and its title
    if (m.share != null) return app.familychat.core.msg.firstLine(m.body)
    val att = m.attachment ?: return styled(m.body).text.replace('\n', ' ')
    val caption = styled(m.body).text.replace('\n', ' ').trim()
    return when (att.kind) {
        AttachmentKind.IMAGE -> "\uD83D\uDCF7 " + caption.ifEmpty { context.getString(R.string.kind_photo) }
        AttachmentKind.VIDEO -> "\uD83C\uDFA5 " + caption.ifEmpty { context.getString(R.string.kind_video) }
        AttachmentKind.VOICE -> "\uD83C\uDFA4 " + context.getString(R.string.kind_voice) + (att.durationMs?.let { " (${formatDuration(it)})" } ?: "")
        AttachmentKind.FILE -> "\uD83D\uDCC4 " + caption.ifEmpty { att.fileName ?: context.getString(R.string.kind_file) }
    }
}
