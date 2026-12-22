package app.familychat.android.media

import androidx.media3.effect.Crop
import app.familychat.core.media.PhotoEdit
import app.familychat.core.media.SendQuality
import app.familychat.core.media.VideoPlan
import app.familychat.core.media.readSide
import app.familychat.core.media.sentSize
import app.familychat.core.media.qualityThatFits
import app.familychat.core.media.videoPlan
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.effect.Presentation
import androidx.media3.transformer.AudioEncoderSettings
import androidx.media3.transformer.Composition
import androidx.media3.common.util.Clock
import androidx.media3.datasource.DataSourceBitmapLoader
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.transformer.DefaultAssetLoaderFactory
import androidx.media3.transformer.DefaultDecoderFactory
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import app.familychat.core.msg.OutgoingAttachment
import app.familychat.protocol.AttachmentKind
import app.familychat.protocol.MAX_ATTACHMENT_BYTES
import app.familychat.protocol.MAX_PREVIEW_BYTES
import app.familychat.protocol.b64
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.max
import kotlin.math.min

private fun Context.open(uri: Uri): InputStream = try {
    contentResolver.openInputStream(uri) ?: throw MediaUnreadableException()
} catch (e: IOException) {
    throw MediaUnreadableException(e)
} catch (e: SecurityException) {
    throw MediaUnreadableException(e)
}

/** Copies [uri] to [to], stopping with [MediaTooLargeException] once it exceeds [maxBytes]. */
private fun Context.copy(uri: Uri, to: File, maxBytes: Long) {
    open(uri).use { input ->
        to.outputStream().use { out ->
            val buf = ByteArray(64 * 1024)
            var total = 0L
            while (true) {
                val n = try { input.read(buf) } catch (e: IOException) { throw MediaUnreadableException(e) }
                if (n < 0) break
                total += n
                if (total > maxBytes) throw MediaTooLargeException()
                out.write(buf, 0, n)
            }
        }
    }
}

private fun Context.displayName(uri: Uri): String? {
    val fromProvider = try {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getString(0) else null
        }
    } catch (e: Exception) {
        null   // providers throw all sorts of things; the name is a nicety
    }
    return fromProvider ?: uri.lastPathSegment
}

private fun Context.mimeType(uri: Uri, name: String?): String? =
    contentResolver.getType(uri)
        ?: name?.substringAfterLast('.', "")?.lowercase()?.takeIf { it.isNotEmpty() }?.let { MimeTypeMap.getSingleton().getMimeTypeFromExtension(it) }

/** A very small JPEG to show until the real file is loaded; null if even the smallest attempt is over the limit. */
internal fun previewOf(bitmap: Bitmap): String? {
    val scale = PREVIEW_SIDE.toFloat() / max(bitmap.width, bitmap.height)
    val small = if (scale < 1f) {
        Bitmap.createScaledBitmap(bitmap, max(1, (bitmap.width * scale).toInt()), max(1, (bitmap.height * scale).toInt()), true)
    } else bitmap
    for (quality in intArrayOf(60, 40, 20)) {
        val bytes = ByteArrayOutputStream().also { small.compress(Bitmap.CompressFormat.JPEG, quality, it) }.toByteArray()
        if (bytes.size <= MAX_PREVIEW_BYTES) return bytes.b64()
    }
    return null
}
private const val PREVIEW_SIDE = 48

/**
 * The small picture that goes with the preview of a web address, from the picture file [bytes] a page names (any
 * size, from anywhere: it is only measured before it is opened small). Null if it is no picture this phone reads.
 */
internal fun linkThumbnail(bytes: ByteArray): String? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (min(bounds.outWidth, bounds.outHeight) / (sample * 2) >= LINK_THUMB_SIDE) sample *= 2   // the short side: the middle square is what stays
    // A stripe (a few pixels one way, a million the other) is a small file and a huge picture: it would have to be
    // opened whole to cut its middle out. Such a page goes without a picture.
    if ((bounds.outWidth.toLong() / sample) * (bounds.outHeight.toLong() / sample) > LINK_THUMB_MAX_PIXELS) return null
    val opened = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
    // the middle square: that is how the picture is shown
    val side = min(opened.width, opened.height)
    val square = Bitmap.createBitmap(opened, (opened.width - side) / 2, (opened.height - side) / 2, side, side)
    val small = if (side > LINK_THUMB_SIDE) Bitmap.createScaledBitmap(square, LINK_THUMB_SIDE, LINK_THUMB_SIDE, true) else square
    for (quality in intArrayOf(70, 50, 30, 15)) {
        val out = ByteArrayOutputStream().also { small.compress(Bitmap.CompressFormat.JPEG, quality, it) }.toByteArray()
        if (out.size <= MAX_PREVIEW_BYTES) return out.b64()
    }
    return null
}
private const val LINK_THUMB_SIDE = 96
private const val LINK_THUMB_MAX_PIXELS = 2_000_000L

/** Runs [block]; whatever goes wrong, [out] does not stay behind, and the caller sees one of the two media exceptions. */
private inline fun <T> producing(out: File, block: () -> T): T = try {
    block()
} catch (e: Throwable) {
    out.delete()
    when (e) {
        is MediaTooLargeException, is MediaUnreadableException, is CancellationException -> throw e
        else -> throw MediaUnreadableException(e)   // includes OutOfMemoryError on an absurd picture
    }
}

/** Photos: shrunk and re-encoded, which also drops the position and camera data stored inside them. */
object ImagePrep {
    /** No picture is read larger than this, whatever is cut out of it: it has to fit into memory. */
    private const val READ_LIMIT = 4096
    private const val READ_PIXELS = 24_000_000L

    /** [quality]: how large it is sent. [edit]: what was done to it before sending (turned, cut, drawn on). */
    fun prepare(context: Context, uri: Uri, files: MediaFiles, quality: SendQuality = SendQuality.STANDARD, edit: PhotoEdit = PhotoEdit()): Prepared {
        val out = files.newOutgoing(".jpg")
        return producing(out) {
            // Large pictures: each step's memory is given back as soon as the next one has it, also when something fails.
            val held = mutableListOf<Bitmap>()
            try {
                val upright = readUpright(context, uri, quality.photoSide, edit).also { held += it }
                val edited = if (edit.changed) renderEdit(upright, edit).also { if (it !== upright) { held += it; held -= upright; upright.recycle() } } else upright
                val (w, h) = sentSize(edited.width, edited.height, quality.photoSide)
                val sent = if (w < edited.width || h < edited.height) Bitmap.createScaledBitmap(edited, w, h, true).also { if (it !== edited) { held += it; held -= edited; edited.recycle() } } else edited
                // Writing a fresh JPEG from pixels is what removes the hidden data: nothing of the original file is copied.
                out.outputStream().use { if (!sent.compress(Bitmap.CompressFormat.JPEG, quality.jpegQuality, it)) throw MediaUnreadableException() }
                Prepared(out, OutgoingAttachment(AttachmentKind.IMAGE, "image/jpeg", null, sent.width, sent.height, null, previewOf(sent)))
            } finally {
                held.forEach { it.recycle() }
            }
        }
    }

    /** How large the picture is when it stands the right way up; null if it cannot be read. */
    fun uprightSize(context: Context, uri: Uri): Pair<Int, Int>? = try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.open(uri).use { BitmapFactory.decodeStream(it, null, bounds) }
        val orientation = context.open(uri).use { ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL) }
        val sideways = orientation in setOf(ExifInterface.ORIENTATION_ROTATE_90, ExifInterface.ORIENTATION_ROTATE_270, ExifInterface.ORIENTATION_TRANSPOSE, ExifInterface.ORIENTATION_TRANSVERSE)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) null
        else if (sideways) bounds.outHeight to bounds.outWidth else bounds.outWidth to bounds.outHeight
    } catch (e: IOException) {
        null
    } catch (e: MediaUnreadableException) {
        null
    }

    /**
     * The picture the right way up, its longer side about [side] — or finer, if [edit] cuts a part out of it, so
     * that the part is still sharp. Also what the editor shows.
     */
    fun readUpright(context: Context, uri: Uri, side: Int, edit: PhotoEdit = PhotoEdit()): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.open(uri).use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw MediaUnreadableException()
        val orientation = try {
            context.open(uri).use { ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL) }
        } catch (e: IOException) {
            ExifInterface.ORIENTATION_NORMAL
        }
        val matrix = Matrix()
        var sideways = false
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> { matrix.postRotate(90f); sideways = true }
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> { matrix.postRotate(270f); sideways = true }
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { matrix.postRotate(90f); matrix.postScale(-1f, 1f); sideways = true }
            ExifInterface.ORIENTATION_TRANSVERSE -> { matrix.postRotate(270f); matrix.postScale(-1f, 1f); sideways = true }
        }
        // the cut is a place on the picture as the person saw it: upright, and turned as they turned it
        val turnedSideways = sideways != (edit.turns % 2 != 0)
        val seenW = if (turnedSideways) bounds.outHeight else bounds.outWidth
        val seenH = if (turnedSideways) bounds.outWidth else bounds.outHeight
        val target = readSide(edit.crop, seenW, seenH, side, READ_LIMIT)
        // Decode at a reduced size straight away, so a 50-megapixel photo never sits in memory in full.
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= target) sample *= 2
        while (bounds.outWidth.toLong() / sample * (bounds.outHeight / sample) > READ_PIXELS) sample *= 2
        val decoded = context.open(uri).use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) }
            ?: throw MediaUnreadableException()
        val turned = if (matrix.isIdentity) decoded else Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
        if (turned !== decoded) decoded.recycle()
        val (w, h) = sentSize(turned.width, turned.height, target)
        val sized = if (w < turned.width || h < turned.height) Bitmap.createScaledBitmap(turned, w, h, true) else turned
        if (sized !== turned) turned.recycle()
        return sized
    }
}

/** The longer side of a round video note in pixels, and how heavy it is: about half a megabyte for each five seconds. */
const val NOTE_SIDE = 480
private const val NOTE_BITRATE = 800_000

/** The square in the middle of [b] ([b] itself if it is square). */
internal fun middleSquare(b: Bitmap): Bitmap {
    val side = min(b.width, b.height)
    return if (b.width == b.height) b else Bitmap.createBitmap(b, (b.width - side) / 2, (b.height - side) / 2, side, side)
}

/** Documents: copied unchanged. */
object FilePrep {
    fun prepare(context: Context, uri: Uri, files: MediaFiles, maxBytes: Long = MAX_ATTACHMENT_BYTES): Prepared {
        val out = files.newOutgoing("")
        return producing(out) {
            context.copy(uri, out, maxBytes)
            val name = context.displayName(uri)
            Prepared(out, OutgoingAttachment(AttachmentKind.FILE, context.mimeType(uri, name) ?: "application/octet-stream", name))
        }
    }
}

/** Videos: converted to the size and weight their quality allows (720p by default) unless they are already small. */
// Media3 marks most of its converter as "unstable" (its shape may change between versions); the version is pinned.
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
object VideoPrep {
    const val AUDIO_BITRATE = 96_000

    private class Info(val width: Int, val height: Int, val durationMs: Long, val bitrate: Int?, val preview: String?)

    /** [withFrame] also decodes a frame for the preview; that uses the phone's video decoder, so never while converting. */
    private fun probe(withFrame: Boolean, squarePreview: Boolean = false, open: MediaMetadataRetriever.() -> Unit): Info {
        val r = MediaMetadataRetriever()
        try {
            try { r.open() } catch (e: RuntimeException) { throw MediaUnreadableException(e) }
            fun n(key: Int): Long? = r.extractMetadata(key)?.toLongOrNull()
            val w = n(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH); val h = n(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
            if (w == null || h == null || w <= 0 || h <= 0) throw MediaUnreadableException()
            val sideways = (n(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION) ?: 0L) % 180L != 0L
            val frame = if (withFrame) try { r.getFrameAtTime(0) } catch (e: RuntimeException) { null } else null
            return Info(
                (if (sideways) h else w).toInt(), (if (sideways) w else h).toInt(),
                n(MediaMetadataRetriever.METADATA_KEY_DURATION) ?: 0L, n(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toInt(),
                frame?.let { f -> previewOf(if (squarePreview) middleSquare(f) else f) },
            )
        } finally {
            try { r.release() } catch (e: Exception) { }
        }
    }

    /** A video as it is shown before sending: a picture from its start, its size (upright) and its length. */
    class Look(val frame: Bitmap?, val width: Int, val height: Int, val durationMs: Long)

    /** Reads what is shown of a video before sending; the picture's longer side is at most [side]. Uses the phone's video decoder. */
    fun look(context: Context, uri: Uri, side: Int): Look {
        val r = MediaMetadataRetriever()
        try {
            try { r.setDataSource(context, uri) } catch (e: RuntimeException) { throw MediaUnreadableException(e) }
            fun n(key: Int): Long? = r.extractMetadata(key)?.toLongOrNull()
            val w = n(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH); val h = n(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
            if (w == null || h == null || w <= 0 || h <= 0) throw MediaUnreadableException()
            val sideways = (n(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION) ?: 0L) % 180L != 0L
            val frame = try { r.getFrameAtTime(0) } catch (e: RuntimeException) { null }
            val small = frame?.let { f ->
                val (sw, sh) = sentSize(f.width, f.height, side)
                if (sw < f.width || sh < f.height) Bitmap.createScaledBitmap(f, sw, sh, true).also { if (it !== f) f.recycle() } else f
            }
            return Look(small, (if (sideways) h else w).toInt(), (if (sideways) w else h).toInt(), n(MediaMetadataRetriever.METADATA_KEY_DURATION) ?: 0L)
        } finally {
            try { r.release() } catch (e: Exception) { }
        }
    }

    suspend fun prepare(context: Context, uri: Uri, files: MediaFiles, maxBytes: Long = MAX_ATTACHMENT_BYTES, quality: SendQuality = SendQuality.STANDARD): Prepared {
        val out = files.newOutgoing(".mp4")
        return producing(out) {
            val source = withContext(Dispatchers.IO) { probe(withFrame = false) { setDataSource(context, uri) } }
            val plan = videoPlan(source.width, source.height, source.bitrate, qualityThatFits(quality, source.durationMs, maxBytes))
            var converted = false
            if (plan.convert) {
                val scratch = files.newScratch(".mp4")
                try {
                    // First with the phone's fast video chips; if those choke on this file, once more with the slower
                    // built-in software decoder; only then give up and send the video as it is.
                    for (softwareDecoder in listOf(false, true)) {
                        try {
                            convert(context, uri, scratch, plan.shortSide?.let { listOf(Presentation.createForShortSide(it)) } ?: emptyList(), plan.bitrate, softwareDecoder)
                            converted = true
                            break
                        } catch (e: ExportException) {
                            scratch.delete()
                            android.util.Log.w("familychat", "video conversion failed (${e.errorCodeName}, software decoder: $softwareDecoder)", e)
                        }
                    }
                    if (converted) {
                        if (scratch.length() > maxBytes) throw MediaTooLargeException()
                        withContext(Dispatchers.IO) { if (!scratch.renameTo(out)) scratch.copyTo(out, overwrite = true) }
                    }
                } finally {
                    scratch.delete()
                }
            }
            if (!converted) withContext(Dispatchers.IO) { context.copy(uri, out, maxBytes) }
            // Measure what is actually sent, and take the preview picture from it.
            val result = withContext(Dispatchers.IO) { probe(withFrame = true) { setDataSource(out.path) } }
            val mime = if (converted) "video/mp4" else context.mimeType(uri, context.displayName(uri))?.takeIf { it.startsWith("video/") } ?: "video/mp4"
            Prepared(out, OutgoingAttachment(AttachmentKind.VIDEO, mime, null, result.width, result.height, result.durationMs, result.preview))
        }
    }

    /**
     * A round video note: the square middle of what was recorded, [NOTE_SIDE] pixels at most, at a small bitrate. If
     * the phone cannot convert it, it goes as it was recorded — whoever shows it cuts the circle out of its middle.
     */
    suspend fun prepareNote(context: Context, uri: Uri, files: MediaFiles, maxBytes: Long = MAX_ATTACHMENT_BYTES): Prepared {
        val out = files.newOutgoing(".mp4")
        return producing(out) {
            val source = withContext(Dispatchers.IO) { probe(withFrame = false) { setDataSource(context, uri) } }
            val w = source.width; val h = source.height
            val side = (min(min(w, h), NOTE_SIDE) / 2) * 2
            // The cut is given as parts of the upright picture, from -1 (left, bottom) to 1 (right, top).
            val across = if (w > h) h.toFloat() / w else 1f
            val down = if (h > w) w.toFloat() / h else 1f
            val square: List<Effect> = listOf(Crop(-across, across, -down, down), Presentation.createForWidthAndHeight(side, side, Presentation.LAYOUT_SCALE_TO_FIT))
            val scratch = files.newScratch(".mp4")
            var converted = false
            try {
                for (softwareDecoder in listOf(false, true)) {
                    try {
                        convert(context, uri, scratch, square, NOTE_BITRATE, softwareDecoder)
                        converted = true
                        break
                    } catch (e: ExportException) {
                        scratch.delete()
                        android.util.Log.w("familychat", "video note conversion failed (${e.errorCodeName}, software decoder: $softwareDecoder)", e)
                    }
                }
                if (converted) withContext(Dispatchers.IO) { if (!scratch.renameTo(out)) scratch.copyTo(out, overwrite = true) }
            } finally {
                scratch.delete()
            }
            if (!converted) withContext(Dispatchers.IO) { context.copy(uri, out, maxBytes) }
            if (out.length() > maxBytes) throw MediaTooLargeException()
            val result = withContext(Dispatchers.IO) { probe(withFrame = true, squarePreview = true) { setDataSource(out.path) } }
            Prepared(out, OutgoingAttachment(AttachmentKind.VIDEO, "video/mp4", null, result.width, result.height, result.durationMs, result.preview, round = true))
        }
    }

    /** Media3's converter has to be driven from a thread with a message loop; the main thread is one. */
    private suspend fun convert(context: Context, uri: Uri, target: File, video: List<Effect>, bitrate: Int, softwareDecoder: Boolean) = withContext(Dispatchers.Main) {
        suspendCancellableCoroutine { cont ->
            val encoders = DefaultEncoderFactory.Builder(context.applicationContext)
                .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(bitrate).build())
                .setRequestedAudioEncoderSettings(AudioEncoderSettings.Builder().setBitrate(AUDIO_BITRATE).build())
                .build()
            val transformer = Transformer.Builder(context.applicationContext)
                .setVideoMimeType(MimeTypes.VIDEO_H264).setAudioMimeType(MimeTypes.AUDIO_AAC)
                .setEncoderFactory(encoders)
                .apply {
                    if (softwareDecoder) {
                        val decoders = DefaultDecoderFactory.Builder(context.applicationContext).setMediaCodecSelector(MediaCodecSelector.PREFER_SOFTWARE).build()
                        setAssetLoaderFactory(DefaultAssetLoaderFactory(context.applicationContext, decoders, Clock.DEFAULT, null, DataSourceBitmapLoader.Builder(context.applicationContext).build()))
                    }
                }
                .addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) { if (cont.isActive) cont.resume(Unit) }
                    override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                        if (cont.isActive) cont.resumeWithException(exportException)
                    }
                })
                .build()
            transformer.start(EditedMediaItem.Builder(MediaItem.fromUri(uri)).setEffects(Effects(emptyList(), video)).build(), target.path)
            cont.invokeOnCancellation { Handler(Looper.getMainLooper()).post { transformer.cancel() } }
        }
    }
}
