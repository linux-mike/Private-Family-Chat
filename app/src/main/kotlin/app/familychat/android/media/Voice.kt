package app.familychat.android.media

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.os.PowerManager
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Build
import android.os.SystemClock
import app.familychat.core.media.Waveform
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
    /** The loudest moment of every [SAMPLE_MS] of the recording so far: what its bars are made of. */
    private val peaks = ArrayList<Int>()
    private var partPeaksFrom = 0
    private var sampler: java.util.Timer? = null

    /** How loud the recording was, reading by reading (one every [SAMPLE_MS]); empty if nothing is open. */
    @Synchronized fun levels(): IntArray = if (active) peaks.toIntArray() else IntArray(0)

    @Synchronized private fun sample() {
        val r = recorder ?: return
        peaks += try { r.maxAmplitude } catch (e: RuntimeException) { return }
    }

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
        val bars = Waveform.encode(Waveform.fromPeaks(peaks.toIntArray()))
        active = false; kept = null; keptMs = 0; peaks.clear()
        if (file == null || length < MIN_MS) { file?.delete(); return null }
        return Prepared(file, OutgoingAttachment(AttachmentKind.VOICE, "audio/mp4", null, null, null, length, waveform = bars))
    }

    /** Ends the recording and throws it away. */
    @Synchronized fun cancel() {
        if (!active) return
        close()
        kept?.delete()
        active = false; kept = null; keptMs = 0; peaks.clear()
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
            partPeaksFrom = peaks.size
            sampler = java.util.Timer("voice-levels", true).also { it.schedule(object : java.util.TimerTask() { override fun run() = sample() }, SAMPLE_MS, SAMPLE_MS) }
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
        sampler?.cancel(); sampler = null
        recorder = null; part = null
        // stop() throws if nothing was recorded yet; either way the recorder must be released.
        val saved = try { r.stop(); true } catch (e: RuntimeException) { false } finally { runCatching { r.release() } }
        // A part that is lost takes its readings with it, so that the bars fit what can be heard.
        fun forgetPart() { while (peaks.size > partPeaksFrom) peaks.removeAt(peaks.size - 1) }
        if (!saved || file.length() == 0L) { file.delete(); forgetPart(); return }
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
            forgetPart()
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
        /** How often the loudness is read while recording. */
        const val SAMPLE_MS = 50L
        const val BITRATE = 24_000
        const val SAMPLE_RATE = 22_050
        /** One AAC frame is 1024 samples. */
        private const val FRAME_US = 1024L * 1_000_000 / SAMPLE_RATE
    }
}

/**
 * Plays one voice message at a time, and goes on playing when the chat it belongs to is left. Use from the main thread.
 * [context]: for asking the phone for the loudspeaker, so that a call or another player makes it pause, and for
 * noticing that the phone is held to the ear: the message then goes on in the earpiece, with the screen off.
 */
class VoicePlayer(context: Context? = null, earSensor: Boolean = true) {
    /** The message that is playing: where it is, and whose voice it is (for the bar that shows outside its chat). */
    data class Track(val chatId: String, val messageId: String, val title: String)

    /** What is playing or paused: the file, whether it is playing, where it is, how fast. Null when nothing is loaded. */
    data class Now(val path: String, val playing: Boolean, val positionMs: Int, val durationMs: Int, val speed: Float = 1f, val track: Track? = null,
                   val atEar: Boolean = false)

    private val _now = MutableStateFlow<Now?>(null)
    val now: StateFlow<Now?> = _now
    private var player: MediaPlayer? = null
    /** Stays as chosen from one message to the next. */
    private var speed = 1f

    /** A message of a chat has begun to play (not: was continued after a pause). */
    var onStarted: (Track) -> Unit = {}
    /** A message of a chat has played to its end; the flag: it was at the ear then (what follows should begin there). */
    var onFinished: (Track, Boolean) -> Unit = { _, _ -> }

    private val audio = context?.getSystemService(AudioManager::class.java)
    private val speech = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    /** The kind of sound a call makes: the phone plays it in the earpiece. */
    private val intoEar = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT).setAudioAttributes(speech)
        .setOnAudioFocusChangeListener { change -> if (change < 0) pause() }.build()   // a call, or another app that plays

    // Held to the ear: the sensor beside the earpiece says so.
    private val sensors = context?.getSystemService(SensorManager::class.java)
    private val proximity = if (earSensor) sensors?.getDefaultSensor(Sensor.TYPE_PROXIMITY) else null
    private var sensorNear = false
    private var watching = false
    private val earWatcher = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            val near = event.values[0] < (proximity?.maximumRange ?: 0f).coerceAtMost(5f)
            if (near == sensorNear) return
            sensorNear = near
            setAtEar(near)
        }
        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }
    /** Turns the screen off while the phone is at the ear, so that the cheek presses nothing. */
    private val screenOff: PowerManager.WakeLock? = context?.getSystemService(PowerManager::class.java)
        ?.takeIf { it.isWakeLockLevelSupported(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK) }
        ?.newWakeLock(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK, "familychat:voice")?.apply { setReferenceCounted(false) }

    /**
     * Starts [path], or pauses/resumes it if it is the one already loaded. With [from] (0 to 1) it plays from that
     * place, loaded or not. [track] says which message it is; without one nobody is told anything (a recording that
     * is listened to before it is sent). [atEar]: the phone is at the ear already (the message before ended there), so
     * this one begins in the earpiece.
     */
    fun toggle(path: String, track: Track? = null, from: Float? = null, atEar: Boolean = false) {
        val current = _now.value
        val p = player
        if (p != null && current?.path == path) {
            try {
                if (from != null) {
                    p.seekTo((from.coerceIn(0f, 1f) * current.durationMs).toInt())
                    if (!p.isPlaying) begin(p)
                    _now.value = current.copy(playing = p.isPlaying, positionMs = (from.coerceIn(0f, 1f) * current.durationMs).toInt())
                } else {
                    if (p.isPlaying) { p.pause(); rest() } else begin(p)
                    _now.value = current.copy(playing = p.isPlaying, positionMs = p.currentPosition)
                }
            } catch (e: IllegalStateException) {
                stop()
            }
            watchEar()
            return
        }
        stop()
        val ear = atEar && track != null && !headphones()
        val fresh = open(path, if (ear) intoEar else speech) ?: return
        val length = fresh.duration.coerceAtLeast(0)
        val at = ((from ?: 0f).coerceIn(0f, 1f) * length).toInt()
        try {
            if (at > 0) fresh.seekTo(at)
            player = fresh
            begin(fresh)
            _now.value = Now(path, true, at, length, speed, track, ear)
        } catch (e: Exception) {   // the audio system refused
            runCatching { fresh.release() }
            player = null; _now.value = null
            rest()
            return
        }
        if (ear) runCatching { screenOff?.acquire(10 * 60 * 1000L) }
        watchEar()
        track?.let(onStarted)
    }

    /** [path] ready to play, as sound of the kind [kind]; null if the file cannot be read. */
    private fun open(path: String, kind: AudioAttributes): MediaPlayer? {
        val fresh = MediaPlayer()
        return try {
            fresh.setAudioAttributes(kind)
            fresh.setDataSource(path)
            fresh.setOnCompletionListener { if (player === fresh) finished() }
            fresh.setOnErrorListener { _, _, _ -> if (player === fresh) stop(); true }
            fresh.prepare()
            fresh
        } catch (e: Exception) {   // unreadable file, or the audio system refused
            runCatching { fresh.release() }
            null
        }
    }

    private fun begin(p: MediaPlayer) {
        audio?.requestAudioFocus(focus)
        p.start()
        // Only once it runs: setting a speed on a paused player would start it. Always: it may have been changed while paused.
        runCatching { if (p.playbackParams.speed != speed) p.playbackParams = p.playbackParams.setSpeed(speed) }
    }

    /** Nothing sounds for now: whatever made way for the message (music in another app) may go on. */
    private fun rest() { audio?.abandonAudioFocusRequest(focus) }

    /**
     * The phone was lifted to the ear ([near]) or taken away from it. A message of a chat that is playing goes on in
     * the earpiece, with the screen off; taken away, it goes on over the loudspeaker. Not with headphones: there the
     * sound is in the ear already.
     */
    fun setAtEar(near: Boolean) {
        val current = _now.value ?: return
        val old = player ?: return
        if (near == current.atEar) return
        if (near && (current.track == null || !current.playing || headphones())) return
        // The same message from the same place, as the other kind of sound: a player cannot change that while it runs.
        val at = try { old.currentPosition } catch (e: IllegalStateException) { current.positionMs }
        val fresh = open(current.path, if (near) intoEar else speech) ?: return   // then it stays as it is
        runCatching { old.stop() }; runCatching { old.release() }
        player = fresh
        try {
            fresh.seekTo(at)
            if (current.playing) begin(fresh)
            _now.value = current.copy(playing = fresh.isPlaying, positionMs = at, atEar = near)
        } catch (e: IllegalStateException) {
            stop(); return
        }
        if (near) runCatching { screenOff?.acquire(10 * 60 * 1000L) } else screenOn()
        watchEar()
    }

    private fun headphones(): Boolean = audio?.getDevices(AudioManager.GET_DEVICES_OUTPUTS).orEmpty().any {
        it.type in setOf(AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_HEARING_AID)
    }

    /** The sensor is only asked while it matters: a message of a chat is playing, or is at the ear (to notice when it is taken away). */
    private fun watchEar() {
        val current = _now.value
        val want = current?.track != null && (current.playing || current.atEar)
        if (want == watching || proximity == null) return
        watching = want
        // The sensor says where the phone is as soon as it is asked: what differs from what is assumed here is acted on.
        if (want) { sensorNear = current?.atEar == true; sensors?.registerListener(earWatcher, proximity, SensorManager.SENSOR_DELAY_NORMAL) } else sensors?.unregisterListener(earWatcher)
    }

    /** Pauses what is playing; it stays loaded, where it is. */
    fun pause() {
        val p = player ?: return
        val current = _now.value ?: return
        try {
            if (p.isPlaying) p.pause()
            rest()
            _now.value = current.copy(playing = false, positionMs = p.currentPosition)
        } catch (e: IllegalStateException) { stop() }
        watchEar()
    }

    /** The next of the three speeds: 1, 1.5, 2, and round again. */
    fun nextSpeed() {
        speed = when (speed) { 1f -> 1.5f; 1.5f -> 2f; else -> 1f }
        val p = player ?: return
        val current = _now.value ?: return
        runCatching { if (p.isPlaying) p.playbackParams = p.playbackParams.setSpeed(speed) }
        _now.value = current.copy(speed = speed)
    }

    /** Call regularly while something plays, to move the progress line. */
    fun tick() {
        val p = player ?: return
        val current = _now.value ?: return
        try { _now.value = current.copy(playing = p.isPlaying, positionMs = p.currentPosition) } catch (e: IllegalStateException) { stop() }
    }

    private fun finished() {
        val was = _now.value
        stop()
        was?.track?.let { onFinished(it, was.atEar) }
    }

    /** The screen may come on again, but only once the phone is away from the ear: not against the cheek between two messages. */
    private fun screenOn() { runCatching { if (screenOff?.isHeld == true) screenOff.release(PowerManager.RELEASE_FLAG_WAIT_FOR_NO_PROXIMITY) } }

    /** The chat [chatId] is emptied or deleted: a message of it that is loaded stops. */
    fun stopIn(chatId: String) { if (_now.value?.track?.chatId == chatId) stop() }

    fun stop() {
        player?.let { p -> runCatching { p.stop() }; runCatching { p.release() } }
        if (player != null) audio?.abandonAudioFocusRequest(focus)
        player = null
        _now.value = null
        screenOn()
        watchEar()
    }
}
