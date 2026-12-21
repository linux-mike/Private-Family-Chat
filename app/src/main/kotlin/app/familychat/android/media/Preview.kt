package app.familychat.android.media

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import app.familychat.protocol.unb64

/** The longest side a travelling preview may have. The app itself makes them 48 pixels. */
const val MAX_PREVIEW_SIDE = 256

/**
 * Decodes the tiny preview picture that travels inside a message. It comes from another phone: trust nothing.
 * A few bytes can claim to be a picture thousands of pixels wide, which would take the app down every time the
 * chat is opened — so the size is read first, and anything that is not small is not decoded at all.
 */
fun decodePreview(base64: String): Bitmap? = try {
    val bytes = base64.unb64()
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth !in 1..MAX_PREVIEW_SIDE || bounds.outHeight !in 1..MAX_PREVIEW_SIDE) null
    else BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
} catch (e: Throwable) {
    null   // not base64, not a picture, or the decoder itself gave up (out of memory included): there is simply no preview
}
