package app.familychat.android.ui.common

import android.graphics.Bitmap
import android.graphics.BitmapFactory

/**
 * Decodes a profile photo that came from the server, at roughly [maxPx] on its longer side (never more than twice that).
 * The server only limits a photo's size in bytes, so the pixel size is checked here before any memory is spent on it.
 */
fun decodeAvatar(bytes: ByteArray, maxPx: Int = 512): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / sample > maxPx * 2) sample *= 2
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
}

/** Reads the picked photo, crops the middle square and shrinks it to a JPEG of at most [side] pixels. */
fun squareJpeg(context: android.content.Context, uri: android.net.Uri, side: Int = 512, quality: Int = 85): ByteArray {
    val src: Bitmap = if (android.os.Build.VERSION.SDK_INT >= 28) {
        android.graphics.ImageDecoder.decodeBitmap(android.graphics.ImageDecoder.createSource(context.contentResolver, uri)) { d, info, _ ->
            d.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
            val longest = maxOf(info.size.width, info.size.height)
            if (longest > 2048) { val f = 2048f / longest; d.setTargetSize((info.size.width * f).toInt().coerceAtLeast(1), (info.size.height * f).toInt().coerceAtLeast(1)) }
        }
    } else {
        context.contentResolver.openInputStream(uri).use { android.graphics.BitmapFactory.decodeStream(it) } ?: error("not an image")
    }
    val edge = minOf(src.width, src.height)
    val square = Bitmap.createBitmap(src, (src.width - edge) / 2, (src.height - edge) / 2, edge, edge)
    val scaled = if (edge > side) Bitmap.createScaledBitmap(square, side, side, true) else square
    return java.io.ByteArrayOutputStream().also { scaled.compress(Bitmap.CompressFormat.JPEG, quality, it) }.toByteArray()
}
