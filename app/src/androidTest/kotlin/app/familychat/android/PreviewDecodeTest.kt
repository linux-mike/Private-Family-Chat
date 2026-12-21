package app.familychat.android

import android.graphics.Bitmap
import android.graphics.Color
import app.familychat.android.media.decodePreview
import app.familychat.protocol.MAX_PREVIEW_BYTES
import app.familychat.protocol.b64
import org.junit.Test
import java.io.ByteArrayOutputStream
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The preview inside a message is made by the sender's phone — or by someone who wants to break ours. */
class PreviewDecodeTest {
    private fun picture(w: Int, h: Int, format: Bitmap.CompressFormat, config: Bitmap.Config = Bitmap.Config.RGB_565): ByteArray {
        val bmp = Bitmap.createBitmap(w, h, config).apply { eraseColor(Color.rgb(40, 90, 200)) }
        return ByteArrayOutputStream().also { bmp.compress(format, 60, it); bmp.recycle() }.toByteArray()
    }

    @Test fun anOrdinaryPreviewIsShown() {
        val bmp = assertNotNull(decodePreview(picture(48, 36, Bitmap.CompressFormat.JPEG).b64()))
        assertEquals(48, bmp.width); assertEquals(36, bmp.height)
        assertNotNull(decodePreview(picture(256, 256, Bitmap.CompressFormat.JPEG).b64()), "the largest size still allowed")
    }

    @Test fun aFewBytesThatClaimToBeAHugePictureAreNotDecoded() {
        // A single-colour 4000 x 4000 picture packs into a handful of bytes — well inside what a message may carry —
        // and would unpack to 64 MB of memory, for every such message on the screen.
        val bomb = picture(4000, 4000, Bitmap.CompressFormat.WEBP_LOSSLESS)
        assertTrue(bomb.size <= MAX_PREVIEW_BYTES, "the trick picture is ${bomb.size} bytes: it must fit in a message for this test to mean anything")
        assertNull(decodePreview(bomb.b64()))
        assertNull(decodePreview(picture(257, 20, Bitmap.CompressFormat.PNG).b64()), "one side over the limit is enough")
        assertNull(decodePreview(picture(20, 257, Bitmap.CompressFormat.PNG).b64()))
    }

    @Test fun rubbishIsSimplyNotAPicture() {
        assertNull(decodePreview(""))
        assertNull(decodePreview("not base64 at all !!"))
        assertNull(decodePreview(ByteArray(900) { 7 }.b64()))
        val cut = picture(48, 36, Bitmap.CompressFormat.JPEG).copyOf(40)
        decodePreview(cut.b64())   // half a picture: shown or not, but never a crash
    }
}
