package app.familychat.android

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.familychat.android.ui.common.decodeAvatar
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(AndroidJUnit4::class)
class AvatarDecodeTest {
    /** A valid grey PNG of the given size. Being one flat colour it compresses to a few kilobytes, whatever its dimensions. */
    private fun flatPng(width: Int, height: Int): ByteArray {
        fun chunk(out: DataOutputStream, type: String, data: ByteArray) {
            out.writeInt(data.size)
            val body = type.toByteArray(Charsets.US_ASCII) + data
            out.write(body)
            out.writeInt(CRC32().apply { update(body) }.value.toInt())
        }
        val header = ByteArrayOutputStream().also { DataOutputStream(it).apply { writeInt(width); writeInt(height); write(byteArrayOf(8, 0, 0, 0, 0)) } }.toByteArray()
        val pixels = ByteArrayOutputStream().also { raw ->
            DeflaterOutputStream(raw).use { z -> val row = ByteArray(width + 1); repeat(height) { z.write(row) } }
        }.toByteArray()
        return ByteArrayOutputStream().also { bytes ->
            DataOutputStream(bytes).apply {
                write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
                chunk(this, "IHDR", header); chunk(this, "IDAT", pixels); chunk(this, "IEND", ByteArray(0))
            }
        }.toByteArray()
    }

    @Test fun aNormalPhotoIsDecoded() {
        val bmp = assertNotNull(decodeAvatar(flatPng(512, 512)))
        assertTrue(bmp.width == 512 && bmp.height == 512)
    }

    // Any member can upload a photo; the server only checks its size in bytes. 8000 x 8000 pixels would need 256 MB to show.
    @Test fun aSmallFileWithHugeDimensionsIsScaledDownInsteadOfExhaustingMemory() {
        val png = flatPng(8000, 8000)
        assertTrue(png.size < 1_000_000, "test setup: must fit the server's 1 MB limit, was ${png.size}")
        val bmp = assertNotNull(decodeAvatar(png, maxPx = 512))
        assertTrue(maxOf(bmp.width, bmp.height) <= 1024, "decoded at ${bmp.width} x ${bmp.height}")
    }

    @Test fun garbageIsNotAPhoto() {
        assertNull(decodeAvatar(ByteArray(2000) { it.toByte() }))
    }
}
