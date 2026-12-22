package app.familychat.android

import app.familychat.android.media.NOTE_SIDE
import app.familychat.android.media.decodePreview
import app.familychat.android.ui.media.ReviewItem
import app.familychat.android.ui.media.loadShown
import app.familychat.android.media.renderEdit
import app.familychat.core.media.Crop
import app.familychat.core.media.Label
import app.familychat.core.media.PhotoEdit
import app.familychat.core.media.Pt
import app.familychat.core.media.SendQuality
import app.familychat.core.media.Stroke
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

    /** Left half red, right half blue. */
    private fun twoHalves(width: Int, height: Int): Bitmap =
        Bitmap.createBitmap(IntArray(width * height) { i -> if (i % width < width / 2) Color.RED else Color.BLUE }, width, height, Bitmap.Config.ARGB_8888)
    private fun Bitmap.redAt(x: Int, y: Int) = Color.red(getPixel(x, y)) > 200 && Color.blue(getPixel(x, y)) < 60
    private fun Bitmap.blueAt(x: Int, y: Int) = Color.blue(getPixel(x, y)) > 200 && Color.red(getPixel(x, y)) < 60

    @Test
    fun aTurnedPictureIsSentTurned() {
        val out = renderEdit(twoHalves(200, 100), PhotoEdit(turns = 1))
        assertEquals(100 to 200, out.width to out.height)
        assertTrue(out.redAt(50, 40), "what was on the left is at the top after a turn to the right"); assertTrue(out.blueAt(50, 160))
        val twice = renderEdit(twoHalves(200, 100), PhotoEdit(turns = 2))
        assertEquals(200 to 100, twice.width to twice.height); assertTrue(twice.blueAt(40, 50)); assertTrue(twice.redAt(160, 50))
    }

    @Test
    fun onlyWhatTheCutKeepsIsSent() {
        val out = renderEdit(twoHalves(200, 100), PhotoEdit(crop = Crop(0.5f, 0f, 1f, 0.5f)))
        assertEquals(100 to 50, out.width to out.height)
        assertTrue(out.blueAt(5, 5) && out.blueAt(95, 45))
        // turned first, then cut: the cut is a place on the turned picture
        val both = renderEdit(twoHalves(200, 100), PhotoEdit(turns = 1, crop = Crop(0f, 0f, 1f, 0.5f)))
        assertEquals(100 to 100, both.width to both.height); assertTrue(both.redAt(50, 50))
    }

    @Test
    fun whatIsDrawnAndWrittenIsOnThePictureThatIsSent() {
        val line = Stroke(listOf(Pt(0.1f, 0.5f), Pt(0.9f, 0.5f)), Color.GREEN, 0.1f)
        val out = renderEdit(twoHalves(200, 100), PhotoEdit(marks = listOf(line)))
        fun Bitmap.greenAt(x: Int, y: Int) = Color.green(getPixel(x, y)) > 200 && Color.red(getPixel(x, y)) < 60 && Color.blue(getPixel(x, y)) < 60
        assertTrue(out.greenAt(60, 50) && out.greenAt(140, 50), "the line runs through the middle")
        assertTrue(out.redAt(60, 20) && out.blueAt(140, 80), "and nowhere else")
        val word = Label("WWW", Pt(0.25f, 0.5f), Color.WHITE, 0.3f)
        val written = renderEdit(twoHalves(200, 100), PhotoEdit(marks = listOf(word)))
        var white = 0
        for (y in 0 until 100) for (x in 0 until 100) if (Color.green(written.getPixel(x, y)) > 200) white++
        assertTrue(white > 150, "the words are on the left half, where they were put: $white")
        var right = 0
        for (y in 0 until 100) for (x in 110 until 200) if (Color.green(written.getPixel(x, y)) > 200) right++
        assertEquals(0, right, "and not on the right")
    }

    @Test
    fun inHdAPhotoIsSentLarger() {
        val src = picture(4000, 3000, quality = 80)
        val standard = ImagePrep.prepare(ctx(), Uri.fromFile(src), files)
        val hd = ImagePrep.prepare(ctx(), Uri.fromFile(src), files, SendQuality.HD)
        assertEquals(1600 to 1200, size(standard.file)); assertEquals(3200 to 2400, size(hd.file))
        assertEquals(3200, hd.meta.width); assertEquals(2400, hd.meta.height)
        assertTrue(hd.file.length() > standard.file.length() * 2)
    }

    @Test
    fun aCutPhotoIsStillSentSharp() {
        // the left half of a wide photo is a tall one: its longer side is sent in full, not half of it
        val p = ImagePrep.prepare(ctx(), Uri.fromFile(picture(4000, 3000, quality = 80)), files, edit = PhotoEdit(crop = Crop(0f, 0f, 0.5f, 1f)))
        val (w, h) = size(p.file)
        assertEquals(1600, h); assertTrue(w in 1060..1072, "$w")
        assertEquals(w, p.meta.width); assertEquals(h, p.meta.height)
    }

    @Test
    fun whatIsPickedIsShownSmallButKnownInFullSize() = runBlocking {
        val src = picture(2400, 1800)
        ExifInterface(src.path).apply { setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString()); saveAttributes() }
        val photo = assertNotNull(loadShown(ctx(), ReviewItem(Uri.fromFile(src), video = false), 320))
        // shown upright and small; the size is that of the original, as it will stand
        assertEquals(240 to 320, assertNotNull(photo.picture).let { it.width to it.height })
        assertEquals(1800 to 2400, photo.width to photo.height); assertEquals(null, photo.durationMs)

        val video = assertNotNull(loadShown(ctx(), ReviewItem(Uri.fromFile(asset("sample-1080p.mp4")), video = true), 320))
        assertEquals(1920 to 1080, video.width to video.height); assertTrue(video.durationMs!! in 1700..2400)
        assertEquals(320 to 180, assertNotNull(video.picture).let { it.width to it.height })

        assertEquals(null, loadShown(ctx(), ReviewItem(Uri.fromFile(File(ctx().cacheDir, "does-not-exist.jpg")), video = false), 320))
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

    /** The picture at the start of a video. */
    private fun firstFrame(f: File): Bitmap = MediaMetadataRetriever().run {
        try { setDataSource(f.path); assertNotNull(getFrameAtTime(0)) } finally { release() }
    }
    private fun Bitmap.isRedAt(x: Int, y: Int) = getPixel(x, y).let { Color.red(it) > 150 && Color.blue(it) < 90 && Color.green(it) < 90 }

    @Test
    fun aVideoNoteIsTheSquareMiddleOfWhatTheCameraSaw() = runBlocking {
        // both test videos are blue with a red band exactly where the square middle is; one is stored sideways, as phones store upright videos
        for (name in listOf("sample-band.mp4", "sample-band-sideways.mp4")) {
            val p = VideoPrep.prepareNote(ctx(), Uri.fromFile(asset(name)), files)
            val out = info(p.file)
            assertEquals(360 to 360, out.width to out.height, name)
            assertTrue(out.durationMs in 1700..2400, "$name: duration ${out.durationMs}")
            assertEquals(true, p.meta.round, name); assertEquals(AttachmentKind.VIDEO, p.meta.kind); assertEquals("video/mp4", p.meta.mime)
            assertEquals(360, p.meta.width); assertEquals(360, p.meta.height)
            val frame = firstFrame(p.file)
            for ((x, y) in listOf(8 to 8, 351 to 8, 8 to 351, 351 to 351, 180 to 180)) assertTrue(frame.isRedAt(x, y), "$name: not the middle at $x,$y")
            val preview = assertNotNull(decodePreview(assertNotNull(p.meta.preview)), name)
            assertEquals(preview.width, preview.height, "$name: the small picture is square too")
        }
    }

    @Test
    fun aLargeVideoNoteIsMadeSmall() = runBlocking {
        val src = asset("sample-1080p.mp4")
        val p = VideoPrep.prepareNote(ctx(), Uri.fromFile(src), files)
        assertEquals(NOTE_SIDE to NOTE_SIDE, info(p.file).let { it.width to it.height })
        assertTrue(p.file.length() < src.length() / 2, "converted ${src.length()} only to ${p.file.length()}")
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
