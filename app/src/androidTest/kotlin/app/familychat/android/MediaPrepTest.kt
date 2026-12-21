package app.familychat.android

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.ExifInterface
import android.media.MediaMetadataRetriever
import android.net.Uri
import app.familychat.android.media.FilePrep
import app.familychat.android.media.ImagePrep
import app.familychat.android.media.MediaFiles
import app.familychat.android.media.MediaTooLargeException
import app.familychat.android.media.MediaUnreadableException
import app.familychat.android.media.VideoPrep
import app.familychat.protocol.AttachmentKind
import app.familychat.protocol.MAX_PREVIEW_BYTES
import app.familychat.protocol.unb64
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import java.io.File
import java.util.UUID
import kotlin.random.Random
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MediaPrepTest {
    private val files = MediaFiles(ctx())
    private val made = ArrayList<File>()
    private fun source(name: String): File = File(ctx().cacheDir, "src-${UUID.randomUUID()}-$name").also { made += it }
    private fun outgoing(): List<File> = files.outgoing.listFiles().orEmpty().toList()
    private val before = outgoing().toSet()

    @After fun tearDown() {
        made.forEach { it.delete() }
        (outgoing() - before).forEach { it.delete() }
    }

    /** A picture full of fine detail, like a real photo: it does not compress to nothing. */
    private fun picture(width: Int, height: Int, quality: Int = 95): File {
        val rnd = Random(7)
        val pixels = IntArray(width * height) { i ->
            val x = i % width; val y = i / width
            val base = (x * 255 / width); val wobble = rnd.nextInt(-40, 41)
            Color.rgb((base + wobble).coerceIn(0, 255), ((y * 255 / height) + wobble).coerceIn(0, 255), (128 + wobble).coerceIn(0, 255))
        }
        val bmp = Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
        return source("photo.jpg").also { f -> f.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, quality, it) }; bmp.recycle() }
    }

    private fun size(f: File): Pair<Int, Int> =
        BitmapFactory.Options().apply { inJustDecodeBounds = true }.also { BitmapFactory.decodeFile(f.path, it) }.let { it.outWidth to it.outHeight }

    @Test
    fun aLargePhotoIsShrunkAndLosesItsHiddenData() {
        val src = picture(2400, 1800)
        ExifInterface(src.path).apply {
            setAttribute(ExifInterface.TAG_GPS_LATITUDE, "52/1,31/1,12/1"); setAttribute(ExifInterface.TAG_GPS_LATITUDE_REF, "N")
            setAttribute(ExifInterface.TAG_GPS_LONGITUDE, "13/1,24/1,36/1"); setAttribute(ExifInterface.TAG_GPS_LONGITUDE_REF, "E")
            setAttribute(ExifInterface.TAG_MAKE, "SecretCam"); setAttribute(ExifInterface.TAG_DATETIME, "2026:12:21 10:00:00")
            saveAttributes()
        }
        assertNotNull(ExifInterface(src.path).getAttribute(ExifInterface.TAG_GPS_LATITUDE), "the test photo must carry a position")

        val p = ImagePrep.prepare(ctx(), Uri.fromFile(src), files)

        assertEquals(1600 to 1200, size(p.file))
        assertTrue(p.file.length() < src.length() / 3, "shrunk ${src.length()} only to ${p.file.length()}")
        assertTrue(files.owns(p.file.path)); assertTrue(p.file.name.endsWith(".jpg"))
        val exif = ExifInterface(p.file.path)
        assertNull(exif.getAttribute(ExifInterface.TAG_GPS_LATITUDE)); assertNull(exif.getAttribute(ExifInterface.TAG_MAKE))
        assertNull(exif.getAttribute(ExifInterface.TAG_DATETIME))
        assertTrue(String(p.file.readBytes(), Charsets.ISO_8859_1).let { "SecretCam" !in it })
        assertEquals(AttachmentKind.IMAGE, p.meta.kind); assertEquals("image/jpeg", p.meta.mime)
        assertEquals(1600, p.meta.width); assertEquals(1200, p.meta.height)
        val preview = assertNotNull(p.meta.preview).unb64()
        assertTrue(preview.size in 100..MAX_PREVIEW_BYTES, "preview is ${preview.size} bytes")
        val shown = assertNotNull(BitmapFactory.decodeByteArray(preview, 0, preview.size))
        assertTrue(shown.width > shown.height)
    }

    @Test
    fun aPhotoTakenSidewaysComesOutUpright() {
        val src = picture(600, 300)
        ExifInterface(src.path).apply { setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString()); saveAttributes() }
        val p = ImagePrep.prepare(ctx(), Uri.fromFile(src), files)
        assertEquals(300 to 600, size(p.file))
        assertEquals(300, p.meta.width); assertEquals(600, p.meta.height)
    }

    @Test
    fun aSmallPhotoIsNotBlownUp() {
        val p = ImagePrep.prepare(ctx(), Uri.fromFile(picture(800, 600)), files)
        assertEquals(800 to 600, size(p.file))
    }

    @Test
    fun somethingThatIsNotAPictureIsRefusedAndLeavesNothingBehind() {
        val src = source("fake.jpg").apply { writeText("this is not a picture") }
        assertFailsWith<MediaUnreadableException> { ImagePrep.prepare(ctx(), Uri.fromFile(src), files) }
        assertFailsWith<MediaUnreadableException> { ImagePrep.prepare(ctx(), Uri.fromFile(File(ctx().cacheDir, "does-not-exist.jpg")), files) }
        assertEquals(before, outgoing().toSet())
    }

    @Test
    fun aDocumentIsCopiedUnchangedWithItsNameAndType() {
        val bytes = Random.nextBytes(70_000)
        val src = source("Invoice 2026.pdf").apply { writeBytes(bytes) }
        val p = FilePrep.prepare(ctx(), Uri.fromFile(src), files)
        assertContentEquals(bytes, p.file.readBytes())
        assertTrue(files.owns(p.file.path))
        assertEquals(AttachmentKind.FILE, p.meta.kind); assertEquals("application/pdf", p.meta.mime)
        assertTrue(p.meta.fileName!!.endsWith("Invoice 2026.pdf"))
        assertNull(p.meta.preview)
    }

    @Test
    fun aDocumentOverTheLimitIsRefusedAndLeavesNothingBehind() {
        val src = source("big.bin").apply { writeBytes(ByteArray(5001)) }
        assertFailsWith<MediaTooLargeException> { FilePrep.prepare(ctx(), Uri.fromFile(src), files, maxBytes = 5000) }
        assertEquals(before, outgoing().toSet())
        FilePrep.prepare(ctx(), Uri.fromFile(source("ok.bin").apply { writeBytes(ByteArray(5000)) }), files, maxBytes = 5000)
    }

    private fun asset(name: String): File = source(name).also { f -> ctxTest().assets.open(name).use { input -> f.outputStream().use { input.copyTo(it) } } }
    private fun ctxTest() = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().context

    private class VideoInfo(val width: Int, val height: Int, val durationMs: Long)
    private fun info(f: File): VideoInfo = MediaMetadataRetriever().run {
        try {
            setDataSource(f.path)
            fun n(key: Int) = extractMetadata(key)!!.toLong()
            VideoInfo(n(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH).toInt(), n(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT).toInt(),
                n(MediaMetadataRetriever.METADATA_KEY_DURATION))
        } finally { release() }
    }

    @Test
    fun aLargeVideoIsConvertedTo720pAndGetsMuchSmaller() = runBlocking {
        val src = asset("sample-1080p.mp4")
        val p = VideoPrep.prepare(ctx(), Uri.fromFile(src), files)
        val out = info(p.file)
        assertEquals(720, minOf(out.width, out.height)); assertEquals(1280, maxOf(out.width, out.height))
        assertTrue(out.durationMs in 1700..2400, "duration ${out.durationMs}")
        assertTrue(p.file.length() < src.length() / 2, "converted ${src.length()} only to ${p.file.length()}")
        assertTrue(files.owns(p.file.path)); assertTrue(p.file.name.endsWith(".mp4"))
        assertEquals(AttachmentKind.VIDEO, p.meta.kind); assertEquals("video/mp4", p.meta.mime)
        assertEquals(1280, p.meta.width); assertEquals(720, p.meta.height)
        assertTrue(p.meta.durationMs!! in 1700..2400)
        assertTrue(assertNotNull(p.meta.preview).unb64().size in 100..MAX_PREVIEW_BYTES)
        assertTrue(files.scratch.listFiles().orEmpty().none { it.name.endsWith(".mp4") }, "conversion left scratch files")
    }

    @Test
    fun aVideoThatIsAlreadySmallIsSentAsItIs() = runBlocking {
        val src = asset("sample-small.mp4")
        val p = VideoPrep.prepare(ctx(), Uri.fromFile(src), files)
        assertContentEquals(src.readBytes(), p.file.readBytes())
        assertEquals(320, p.meta.width); assertEquals(240, p.meta.height)
        assertEquals(AttachmentKind.VIDEO, p.meta.kind)
    }

    @Test
    fun aVideoOverTheLimitIsRefused() = runBlocking {
        val src = asset("sample-small.mp4")
        assertFailsWith<MediaTooLargeException> { VideoPrep.prepare(ctx(), Uri.fromFile(src), files, maxBytes = 1000) }
        assertEquals(before, outgoing().toSet())
    }

    @Test
    fun onlyFilesInsideTheMediaFoldersAreOwnedAndDeleted() {
        val mine = files.newOutgoing(".bin").apply { writeText("x") }
        val foreign = source("foreign.bin").apply { writeText("x") }
        assertTrue(files.owns(mine.path))
        assertTrue(!files.owns(foreign.path))
        assertTrue(!files.owns(File(files.outgoing, "../../databases/familychat.db").path), "a path that climbs out is not ours")
        files.delete(listOf(mine.path, foreign.path, "/nonexistent/file"))
        assertTrue(!mine.exists()); assertTrue(foreign.exists())
    }
}
