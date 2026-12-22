package app.familychat.android.media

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
    const val MAX_SIDE = 1600
    const val QUALITY = 80

    fun prepare(context: Context, uri: Uri, files: MediaFiles): Prepared {
        val out = files.newOutgoing(".jpg")
        return producing(out) {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.open(uri).use { BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw MediaUnreadableException()
            // Decode at a reduced size straight away, so a 50-megapixel photo never sits in memory in full.
            var sample = 1
            while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= MAX_SIDE) sample *= 2
            val decoded = context.open(uri).use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) }
                ?: throw MediaUnreadableException()
            val orientation = try {
                context.open(uri).use { ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL) }
            } catch (e: IOException) {
                ExifInterface.ORIENTATION_NORMAL
            }
            val matrix = Matrix()
            when (orientation) {
                ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
                ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
                ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
                ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
                ExifInterface.ORIENTATION_TRANSPOSE -> { matrix.postRotate(90f); matrix.postScale(-1f, 1f) }
                ExifInterface.ORIENTATION_TRANSVERSE -> { matrix.postRotate(270f); matrix.postScale(-1f, 1f) }
            }
            val scale = min(1f, MAX_SIDE.toFloat() / max(decoded.width, decoded.height))
            if (scale < 1f) matrix.postScale(scale, scale)
            val upright = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
            // Writing a fresh JPEG from pixels is what removes the hidden data: nothing of the original file is copied.
            out.outputStream().use { if (!upright.compress(Bitmap.CompressFormat.JPEG, QUALITY, it)) throw MediaUnreadableException() }
            val meta = OutgoingAttachment(AttachmentKind.IMAGE, "image/jpeg", null, upright.width, upright.height, null, previewOf(upright))
            if (upright !== decoded) decoded.recycle()
            Prepared(out, meta)
        }
    }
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

/** Videos: converted to 720p at a modest bitrate unless they are already small. */
// Media3 marks most of its converter as "unstable" (its shape may change between versions); the version is pinned.
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
object VideoPrep {
    const val SHORT_SIDE = 720
    const val VIDEO_BITRATE = 1_500_000
    const val AUDIO_BITRATE = 96_000
    /** A video at or under this is sent as it is (if it is not larger than 720p either). */
    private const val SMALL_ENOUGH_BITRATE = 2_500_000

    private class Info(val width: Int, val height: Int, val durationMs: Long, val bitrate: Int?, val preview: String?)

    /** [withFrame] also decodes a frame for the preview; that uses the phone's video decoder, so never while converting. */
    private fun probe(withFrame: Boolean, open: MediaMetadataRetriever.() -> Unit): Info {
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
                frame?.let { previewOf(it) },
            )
        } finally {
            try { r.release() } catch (e: Exception) { }
        }
    }

    suspend fun prepare(context: Context, uri: Uri, files: MediaFiles, maxBytes: Long = MAX_ATTACHMENT_BYTES): Prepared {
        val out = files.newOutgoing(".mp4")
        return producing(out) {
            val source = withContext(Dispatchers.IO) { probe(withFrame = false) { setDataSource(context, uri) } }
            val shrink = min(source.width, source.height) > SHORT_SIDE
            val heavy = source.bitrate == null || source.bitrate > SMALL_ENOUGH_BITRATE
            var converted = false
            if (shrink || heavy) {
                val scratch = files.newScratch(".mp4")
                try {
                    // First with the phone's fast video chips; if those choke on this file, once more with the slower
                    // built-in software decoder; only then give up and send the video as it is.
                    for (softwareDecoder in listOf(false, true)) {
                        try {
                            convert(context, uri, scratch, shrink, softwareDecoder)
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

    /** Media3's converter has to be driven from a thread with a message loop; the main thread is one. */
    private suspend fun convert(context: Context, uri: Uri, target: File, shrink: Boolean, softwareDecoder: Boolean) = withContext(Dispatchers.Main) {
        suspendCancellableCoroutine { cont ->
            val encoders = DefaultEncoderFactory.Builder(context.applicationContext)
                .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(VIDEO_BITRATE).build())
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
            val video: List<Effect> = if (shrink) listOf(Presentation.createForShortSide(SHORT_SIDE)) else emptyList()
            transformer.start(EditedMediaItem.Builder(MediaItem.fromUri(uri)).setEffects(Effects(emptyList(), video)).build(), target.path)
            cont.invokeOnCancellation { Handler(Looper.getMainLooper()).post { transformer.cancel() } }
        }
    }
}
