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
import android.media.AudioDeviceCallback
import android.os.Handler
import android.os.Looper

/** A way the sound of a call can go. */
enum class RouteKind { EARPIECE, SPEAKER, WIRED, BLUETOOTH }

/** One such way on this phone right now; [id] is Android's number for the device, [name] what a Bluetooth device calls itself. */
data class AudioRoute(val kind: RouteKind, val id: Int, val name: String = "")

/** The ways to talk among Android's sound [devices] (id, type, name): each kind once, in the order they are offered. */
internal fun audioRoutes(devices: List<Triple<Int, Int, String>>): List<AudioRoute> {
    val out = ArrayList<AudioRoute>()
    for ((id, type, name) in devices) {
        val kind = when (type) {
            AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> RouteKind.EARPIECE
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> RouteKind.SPEAKER
            AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_USB_HEADSET -> RouteKind.WIRED
            // Bluetooth that only plays music (A2DP) has no microphone side: it is no way to talk.
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_HEARING_AID -> RouteKind.BLUETOOTH
            else -> null
        } ?: continue
        if (out.none { it.kind == kind }) out += AudioRoute(kind, id, if (kind == RouteKind.BLUETOOTH) name else "")
    }
    return out.sortedBy { it.kind.ordinal }
}

/**
 * Where the sound goes when nobody chose: to a headset if there is one (Bluetooth before cable); else, for a call
 * with the camera on ([loud]), to the loudspeaker; else to the ear.
 */
internal fun defaultRoute(routes: List<AudioRoute>, loud: Boolean): AudioRoute? {
    fun of(kind: RouteKind) = routes.firstOrNull { it.kind == kind }
    return of(RouteKind.BLUETOOTH) ?: of(RouteKind.WIRED) ?: (if (loud) of(RouteKind.SPEAKER) else null) ?: of(RouteKind.EARPIECE) ?: of(RouteKind.SPEAKER)
}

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
    /** The ways the sound can go during this call, and the one it goes now. With more than two there is a choice to offer. */
    val routes = MutableStateFlow<List<AudioRoute>>(emptyList())
    val route = MutableStateFlow<AudioRoute?>(null)
    /** The call has the camera on, or a screen is shown in it: nobody holds it to the ear. */
    var loud = false
        private set
    /** The tone of a second caller is sounding. */
    /** The tone that tells of a call that waits is sounding. */
    var knocking = false; private set
    private val plugged = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) = refresh()
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) = refresh()
    }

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
        loud = video
        route(null)
        runCatching { audio.registerAudioDeviceCallback(plugged, Handler(Looper.getMainLooper())) }
    }

    /** The loudspeaker button: on, or back to where the sound goes by itself. */
    fun setSpeaker(on: Boolean) { if (inCall) route(if (on) RouteKind.SPEAKER else null, quiet = !on) }

    /** One of [routes] was picked. */
    fun choose(r: AudioRoute) { if (inCall) route(r.kind) }

    /** The camera went on: sound that is at the ear moves to the loudspeaker. A headset keeps it. */
    fun loud() { loud = true; if (inCall && route.value?.kind == RouteKind.EARPIECE) route(null) }

    /** A headset was plugged in, connected or taken off. */
    fun refresh() {
        if (!inCall) return
        val before = routes.value
        val now = available()
        val fresh = now.firstOrNull { n -> (n.kind == RouteKind.BLUETOOTH || n.kind == RouteKind.WIRED) && before.none { it.kind == n.kind } }
        when {
            fresh != null -> route(fresh.kind)                                  // whoever puts a headset on means to use it
            now.none { it.kind == route.value?.kind } -> route(null)            // what the sound went to is gone
            else -> routes.value = now
        }
    }

    private fun available(): List<AudioRoute> = runCatching {
        val devices = if (Build.VERSION.SDK_INT >= 31) audio.availableCommunicationDevices else audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList()
        audioRoutes(devices.map { Triple(it.id, it.type, it.productName?.toString().orEmpty()) })
    }.getOrDefault(emptyList())

    /** Sends the sound to [pick], or — null, or it is not there — to where it goes by itself. [quiet]: not to the loudspeaker by itself. */
    private fun route(pick: RouteKind?, quiet: Boolean = false) {
        val list = available()
        val target = pick?.let { kind -> list.firstOrNull { it.kind == kind } } ?: defaultRoute(list, loud && !quiet)
        if (Build.VERSION.SDK_INT >= 31) {
            val device = target?.let { t -> audio.availableCommunicationDevices.firstOrNull { it.id == t.id } }
            if (device != null) runCatching { audio.setCommunicationDevice(device) } else audio.clearCommunicationDevice()
        } else @Suppress("DEPRECATION") run {
            val bluetooth = target?.kind == RouteKind.BLUETOOTH
            runCatching {
                if (bluetooth) { audio.startBluetoothSco(); audio.isBluetoothScoOn = true }
                else if (audio.isBluetoothScoOn) { audio.isBluetoothScoOn = false; audio.stopBluetoothSco() }
            }
            audio.isSpeakerphoneOn = target?.kind == RouteKind.SPEAKER
        }
        routes.value = list
        route.value = target
        speaker.value = target?.kind == RouteKind.SPEAKER
        headset.value = target?.kind == RouteKind.WIRED || target?.kind == RouteKind.BLUETOOTH
        // At the ear the screen goes dark, so that a cheek presses nothing.
        if (target?.kind == RouteKind.EARPIECE) runCatching { atEar?.acquire(4 * 60 * 60 * 1000L) } else releaseEar()
    }

    /** Someone else calls during the call: the soft tone that says so, until [stopKnock]. */
    fun knock() { if (inCall) { tone(ToneGenerator.TONE_SUP_CALL_WAITING, -1); knocking = true } }
    fun stopKnock() { if (knocking) { knocking = false; stopTone() } }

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
        knocking = false; loud = false
        runCatching { audio.unregisterAudioDeviceCallback(plugged) }
        if (Build.VERSION.SDK_INT >= 31) audio.clearCommunicationDevice()
        else @Suppress("DEPRECATION") run { runCatching { if (audio.isBluetoothScoOn) { audio.isBluetoothScoOn = false; audio.stopBluetoothSco() } }; audio.isSpeakerphoneOn = false }
        routes.value = emptyList(); route.value = null
        focus?.let { audio.abandonAudioFocusRequest(it) }; focus = null
        audio.mode = savedMode
        speaker.value = false; headset.value = false
    }
}
