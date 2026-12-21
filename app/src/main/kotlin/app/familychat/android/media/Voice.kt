package app.familychat.android.media

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Build
import android.os.SystemClock
import app.familychat.core.msg.OutgoingAttachment
import app.familychat.protocol.AttachmentKind
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.nio.ByteBuffer

/**
 * Records one voice note at a time into the app's own storage: AAC in an .m4a file, small enough to send as it is.
 * A recording can be paused, listened to, and continued: each stretch between pauses is recorded as its own part,
 * and the parts are joined into one file.
 */
class VoiceRecorder(private val context: Context, private val files: MediaFiles) {
    private var active = false
    private var recorder: MediaRecorder? = null   // the part being recorded right now; null while paused
    private var part: File? = null
    private var partStartedAt = 0L
    private var kept: File? = null                // everything recorded before the running part, as one playable file
    private var keptMs = 0L

    /** A recording is open: running or paused. */
    val isRecording: Boolean @Synchronized get() = active
    val isPaused: Boolean @Synchronized get() = active && recorder == null

    /** How much has been recorded so far, in milliseconds (0 if nothing is open). The clock stands still while paused. */
    val elapsedMs: Long @Synchronized get() = if (!active) 0 else keptMs + (if (recorder != null) SystemClock.elapsedRealtime() - partStartedAt else 0)

    /** Starts recording. False if the microphone could not be used (no permission, or another app holds it). */
    @Synchronized fun start(): Boolean {
        if (active) return false
        active = open()
        return active
    }

    /**
     * Pauses. Returns the recording so far as a file that can be played, or null if there is nothing to listen to
     * (nothing open, or nothing was recorded yet).
     */
    @Synchronized fun pause(): File? {
        if (!active) return null
        close()
        return kept
    }

    /** Continues a paused recording. False if nothing is paused or the microphone could not be used. */
    @Synchronized fun resume(): Boolean = active && recorder == null && open()

    /** Ends the recording. Null (and nothing kept) if it was shorter than [MIN_MS] or could not be saved. */
    @Synchronized fun stop(): Prepared? {
        if (!active) return null
        close()
        val file = kept
        val length = keptMs
        active = false; kept = null; keptMs = 0
        if (file == null || length < MIN_MS) { file?.delete(); return null }
        return Prepared(file, OutgoingAttachment(AttachmentKind.VOICE, "audio/mp4", null, null, null, length))
    }

    /** Ends the recording and throws it away. */
    @Synchronized fun cancel() {
        if (!active) return
        close()
        kept?.delete()
        active = false; kept = null; keptMs = 0
    }

    private fun open(): Boolean {
        val file = files.newOutgoing(".m4a")
        @Suppress("DEPRECATION")
        val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(context) else MediaRecorder()
        return try {
            r.setAudioSource(MediaRecorder.AudioSource.MIC)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setAudioChannels(1)
            r.setAudioSamplingRate(SAMPLE_RATE)
            r.setAudioEncodingBitRate(BITRATE)
            r.setOutputFile(file.path)
            r.prepare()
            r.start()
            recorder = r; part = file; partStartedAt = SystemClock.elapsedRealtime()
            true
        } catch (e: Exception) {   // IOException, IllegalStateException, SecurityException, or a vendor's own RuntimeException
            runCatching { r.release() }
            file.delete()
            false
        }
    }

    /** Ends the running part, if any, and adds it to what is [kept]. */
    private fun close() {
        val r = recorder ?: return
        val file = part!!
        val ran = SystemClock.elapsedRealtime() - partStartedAt
        recorder = null; part = null
        // stop() throws if nothing was recorded yet; either way the recorder must be released.
        val saved = try { r.stop(); true } catch (e: RuntimeException) { false } finally { runCatching { r.release() } }
        if (!saved || file.length() == 0L) { file.delete(); return }
        val before = kept
        if (before == null) {
            kept = file; keptMs = lengthMs(file) ?: ran
            return
        }
        val whole = files.newOutgoing(".m4a")
        if (join(listOf(before, file), whole)) {
            before.delete(); file.delete()
            kept = whole; keptMs = lengthMs(whole) ?: (keptMs + ran)
        } else {
            whole.delete(); file.delete()   // the new part is lost; what was recorded before it stays
        }
    }

    private fun lengthMs(file: File): Long? = MediaMetadataRetriever().run {
        try { setDataSource(file.path); extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() }
        catch (e: RuntimeException) { null }
        finally { runCatching { release() } }
    }

    /** Writes the sound of [parts], one after the other, into [out]. All parts come from this recorder, so they share one format. */
    private fun join(parts: List<File>, out: File): Boolean {
        var muxer: MediaMuxer? = null
        var started = false
        return try {
            muxer = MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val buffer = ByteBuffer.allocate(256 * 1024)
            val info = MediaCodec.BufferInfo()
            var track = -1
            var offsetUs = 0L
            for (file in parts) {
                val extractor = MediaExtractor()
                try {
                    extractor.setDataSource(file.path)
                    val audio = (0 until extractor.trackCount).first { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
                    extractor.selectTrack(audio)
                    if (track < 0) { track = muxer.addTrack(extractor.getTrackFormat(audio)); muxer.start(); started = true }
                    var last = offsetUs
                    while (true) {
                        val size = extractor.readSampleData(buffer, 0)
                        if (size < 0) break
                        last = offsetUs + extractor.sampleTime
                        info.set(0, size, last, if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                        muxer.writeSampleData(track, buffer, info)
                        extractor.advance()
                    }
                    offsetUs = last + FRAME_US   // the next part begins one sound frame after this one's last
                } finally {
                    extractor.release()
                }
            }
            muxer.stop()
            started = false
            true
        } catch (e: Exception) {   // unreadable part, or the phone's muxer refused
            false
        } finally {
            runCatching { if (started) muxer?.stop() }
            runCatching { muxer?.release() }
        }
    }

    companion object {
        const val MIN_MS = 1000L
        const val BITRATE = 24_000
        const val SAMPLE_RATE = 22_050
        /** One AAC frame is 1024 samples. */
        private const val FRAME_US = 1024L * 1_000_000 / SAMPLE_RATE
    }
}

/** Plays one voice note at a time. Use from the main thread. */
class VoicePlayer {
    /** What is playing or paused: the file, whether it is playing, and where it is. Null when nothing is loaded. */
    data class Now(val path: String, val playing: Boolean, val positionMs: Int, val durationMs: Int)

    private val _now = MutableStateFlow<Now?>(null)
    val now: StateFlow<Now?> = _now
    private var player: MediaPlayer? = null

    /** Starts [path], or pauses/resumes it if it is the one already loaded. */
    fun toggle(path: String) {
        val current = _now.value
        val p = player
        if (p != null && current?.path == path) {
            try {
                if (p.isPlaying) p.pause() else p.start()
                _now.value = current.copy(playing = p.isPlaying, positionMs = p.currentPosition)
            } catch (e: IllegalStateException) {
                stop()
            }
            return
        }
        stop()
        val fresh = MediaPlayer()
        try {
            fresh.setDataSource(path)
            fresh.setOnCompletionListener { stop() }
            fresh.setOnErrorListener { _, _, _ -> stop(); true }
            fresh.prepare()
            fresh.start()
            player = fresh
            _now.value = Now(path, true, 0, fresh.duration.coerceAtLeast(0))
        } catch (e: Exception) {   // unreadable file, or the audio system refused
            runCatching { fresh.release() }
        }
    }

    /** Call regularly while something plays, to move the progress line. */
    fun tick() {
        val p = player ?: return
        val current = _now.value ?: return
        try { _now.value = current.copy(playing = p.isPlaying, positionMs = p.currentPosition) } catch (e: IllegalStateException) { stop() }
    }

    fun stop() {
        player?.let { p -> runCatching { p.stop() }; runCatching { p.release() } }
        player = null
        _now.value = null
    }
}
