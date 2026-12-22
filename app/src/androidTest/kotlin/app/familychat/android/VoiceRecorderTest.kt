package app.familychat.android

import android.Manifest
import android.media.MediaMetadataRetriever
import androidx.test.platform.app.InstrumentationRegistry
import app.familychat.android.media.MediaFiles
import app.familychat.android.media.VoiceRecorder
import app.familychat.protocol.AttachmentKind
import org.junit.After
import org.junit.Before
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class VoiceRecorderTest {
    private val files = MediaFiles(ctx())
    private val before = files.outgoing.listFiles().orEmpty().toSet()
    private val recorder = VoiceRecorder(ctx(), files)
    private fun added() = files.outgoing.listFiles().orEmpty().toSet() - before

    @Before fun allowMicrophone() {
        InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(ctx().packageName, Manifest.permission.RECORD_AUDIO)
    }

    @After fun tearDown() {
        recorder.cancel()
        added().forEach { it.delete() }
    }

    @Test
    fun aRecordingBecomesASmallVoiceNote() {
        assertFalse(recorder.isRecording)
        assertTrue(recorder.start(), "the microphone could not be opened")
        assertTrue(recorder.isRecording)
        assertFalse(recorder.start(), "a second recording must not start while one runs")
        Thread.sleep(2200)
        val p = assertNotNull(recorder.stop())
        assertFalse(recorder.isRecording)
        assertEquals(AttachmentKind.VOICE, p.meta.kind); assertEquals("audio/mp4", p.meta.mime)
        assertTrue(p.meta.durationMs!! in 1500..3500, "duration ${p.meta.durationMs}")
        assertTrue(files.owns(p.file.path)); assertTrue(p.file.name.endsWith(".m4a"))
        assertTrue(p.file.length() in 500..30_000, "2 seconds took ${p.file.length()} bytes")
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(p.file.path)
            assertEquals("yes", r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO))
        } finally { r.release() }
        assertEquals(setOf(p.file), added())
        // The shape of the sound goes with it: a fixed row of bars.
        val bars = assertNotNull(app.familychat.core.media.Waveform.decode(p.meta.waveform))
        assertEquals(app.familychat.core.media.Waveform.BARS, bars.size)
    }

    @Test
    fun whileRecordingTheLoudnessCanBeWatched() {
        assertTrue(recorder.levels().isEmpty())
        assertTrue(recorder.start())
        Thread.sleep(700)
        val early = recorder.levels().size
        assertTrue(early in 5..25, "about one reading every 50 ms: $early")
        Thread.sleep(500)
        assertTrue(recorder.levels().size > early)
        recorder.cancel()
        assertTrue(recorder.levels().isEmpty(), "thrown away with the recording")
    }

    @Test
    fun aTapThatIsTooShortKeepsNothing() {
        assertTrue(recorder.start())
        Thread.sleep(200)
        assertNull(recorder.stop())
        assertTrue(added().isEmpty())
    }

    @Test
    fun aCancelledRecordingKeepsNothing() {
        assertTrue(recorder.start())
        Thread.sleep(1300)
        recorder.cancel()
        assertFalse(recorder.isRecording)
        assertTrue(added().isEmpty())
        assertNull(recorder.stop(), "stopping when nothing is recording is harmless")
        assertTrue(recorder.start(), "and the microphone is free again")
    }

    private fun lengthMs(file: java.io.File): Long = MediaMetadataRetriever().run {
        try { setDataSource(file.path); extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toLong() } finally { release() }
    }

    @Test
    fun aPausedRecordingCanBeHeardAndThenContinued() {
        assertTrue(recorder.start())
        Thread.sleep(1500)
        val draft = assertNotNull(recorder.pause(), "pausing hands back what was recorded so far, to listen to")
        assertTrue(recorder.isRecording, "paused is still an open recording"); assertTrue(recorder.isPaused)
        assertTrue(lengthMs(draft) in 900..2300, "the draft is ${lengthMs(draft)} ms")
        val shown = recorder.elapsedMs
        Thread.sleep(700)
        assertTrue(recorder.elapsedMs - shown < 100, "the clock stands still while paused")

        assertTrue(recorder.resume()); assertFalse(recorder.isPaused)
        Thread.sleep(1500)
        val p = assertNotNull(recorder.stop())
        assertTrue(p.meta.durationMs!! in 2200..4200, "both parts together: ${p.meta.durationMs} ms")
        assertTrue(lengthMs(p.file) in 2200..4200, "the file itself holds both parts: ${lengthMs(p.file)} ms")
        assertEquals(setOf(p.file), added(), "the parts and the draft are tidied away")
    }

    @Test
    fun aPausedRecordingCanBeSentAsItIs() {
        assertTrue(recorder.start())
        Thread.sleep(1500)
        assertNotNull(recorder.pause())
        val p = assertNotNull(recorder.stop())
        assertFalse(recorder.isRecording); assertFalse(recorder.isPaused)
        assertTrue(p.meta.durationMs!! in 900..2300)
        assertEquals(setOf(p.file), added())
    }

    @Test
    fun cancellingAPausedRecordingKeepsNothing() {
        assertTrue(recorder.start())
        Thread.sleep(1200)
        assertNotNull(recorder.pause())
        assertTrue(recorder.resume())
        Thread.sleep(600)
        recorder.cancel()
        assertFalse(recorder.isRecording)
        assertTrue(added().isEmpty(), "left behind: ${added()}")
        assertFalse(recorder.resume(), "nothing to continue")
        assertNull(recorder.pause())
    }
}
