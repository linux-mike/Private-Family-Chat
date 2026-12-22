package app.familychat.android.call

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.Ringtone
import android.media.RingtoneManager
import android.media.ToneGenerator
import android.os.Build
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * What a call sounds like around the talking itself: ringing, the tone the caller hears while it rings, the busy
 * tone; and where the sound comes out — the earpiece (with the screen going dark at the ear), the loudspeaker, or a
 * headset when one is connected. Used from the main thread only.
 */
class CallAudio(private val context: Context) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val power = context.getSystemService(PowerManager::class.java)
    private val vibrator = context.getSystemService(Vibrator::class.java)

    val speaker = MutableStateFlow(false)
    /** A headset (cable or Bluetooth) is taking the sound; the loudspeaker button then switches away from it. */
    val headset = MutableStateFlow(false)

    private var ringtone: Ringtone? = null
    private var tone: ToneGenerator? = null
    private var focus: AudioFocusRequest? = null
    /** While it rings: whatever plays (a voice message, music) makes way, also when the phone is set not to ring. */
    private var ringFocus: AudioFocusRequest? = null
    private var inCall = false
    private var savedMode = AudioManager.MODE_NORMAL
    private val atEar: PowerManager.WakeLock? =
        if (power.isWakeLockLevelSupported(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK)) power.newWakeLock(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK, "familychat:call").apply { setReferenceCounted(false) } else null

    /** Someone is calling: ring as the phone is set to ring (loud, vibrating only, or not at all). */
    fun ring() {
        if (ringtone != null) return
        if (ringFocus == null) ringFocus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
            .build().also { audio.requestAudioFocus(it) }
        val mode = audio.ringerMode
        if (mode == AudioManager.RINGER_MODE_SILENT) return
        if (mode == AudioManager.RINGER_MODE_NORMAL) {
            ringtone = runCatching {
                RingtoneManager.getRingtone(context, RingtoneManager.getActualDefaultRingtoneUri(context, RingtoneManager.TYPE_RINGTONE))?.apply {
                    audioAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
                    if (Build.VERSION.SDK_INT >= 28) isLooping = true
                    play()
                }
            }.getOrNull()
        }
        runCatching {
            vibrator?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 800, 1200), 0),
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE).build())
        }
    }

    fun stopRinging() {
        ringFocus?.let { audio.abandonAudioFocusRequest(it) }; ringFocus = null
        runCatching { ringtone?.stop() }; ringtone = null
        runCatching { vibrator?.cancel() }
    }

    /** The talking part begins (or, for the caller, the waiting for it): take the sound for the call. */
    fun begin(video: Boolean) {
        if (inCall) return
        inCall = true
        savedMode = audio.mode
        audio.mode = AudioManager.MODE_IN_COMMUNICATION
        focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .build().also { audio.requestAudioFocus(it) }
        route(wantSpeaker = video)
    }

    /** The loudspeaker button. */
    fun setSpeaker(on: Boolean) { if (inCall) route(on) }

    /** A headset was plugged in, taken off, or the camera went on: choose again where the sound goes. */
    fun refresh() { if (inCall) route(speaker.value) }

    private fun route(wantSpeaker: Boolean) {
        var onHeadset = false
        if (Build.VERSION.SDK_INT >= 31) {
            val devices = audio.availableCommunicationDevices
            val head = devices.firstOrNull { it.type in HEADSETS }
            val target = when {
                wantSpeaker -> devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                head != null -> head
                else -> devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE }
            }
            onHeadset = !wantSpeaker && head != null
            if (target != null) runCatching { audio.setCommunicationDevice(target) } else audio.clearCommunicationDevice()
        } else {
            @Suppress("DEPRECATION") val wired = audio.isWiredHeadsetOn
            onHeadset = !wantSpeaker && wired
            @Suppress("DEPRECATION") run { audio.isSpeakerphoneOn = wantSpeaker }
        }
        speaker.value = wantSpeaker
        headset.value = onHeadset
        // At the ear the screen goes dark, so that a cheek presses nothing.
        if (!wantSpeaker && !onHeadset) runCatching { atEar?.acquire(4 * 60 * 60 * 1000L) } else releaseEar()
    }

    private fun releaseEar() { runCatching { if (atEar?.isHeld == true) atEar.release() } }

    /** What the caller hears while the other phone rings. */
    fun ringback() = tone(ToneGenerator.TONE_SUP_RINGTONE, -1)
    fun busy() = tone(ToneGenerator.TONE_SUP_BUSY, 3000)
    fun ended() = tone(ToneGenerator.TONE_PROP_PROMPT, 300)
    fun stopTone() { runCatching { tone?.stopTone(); tone?.release() }; tone = null }

    private fun tone(type: Int, ms: Int) {
        stopTone()
        tone = runCatching { ToneGenerator(AudioManager.STREAM_VOICE_CALL, 70).also { it.startTone(type, ms) } }.getOrNull()
    }

    /** The call is over: give everything back. Tones that are still sounding (busy, the end beep) finish by themselves. */
    fun end() {
        stopRinging()
        releaseEar()
        if (!inCall) return
        inCall = false
        if (Build.VERSION.SDK_INT >= 31) audio.clearCommunicationDevice() else @Suppress("DEPRECATION") run { audio.isSpeakerphoneOn = false }
        focus?.let { audio.abandonAudioFocusRequest(it) }; focus = null
        audio.mode = savedMode
        speaker.value = false; headset.value = false
    }

    private companion object {
        val HEADSETS = setOf(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_USB_HEADSET)
    }
}
