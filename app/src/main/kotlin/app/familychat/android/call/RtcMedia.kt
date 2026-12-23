package app.familychat.android.call

import java.io.IOException
import android.os.SystemClock
import android.content.Context
import android.util.Log
import app.familychat.core.call.CallMedia
import app.familychat.core.call.MediaEvent
import app.familychat.protocol.IceCandidateWire
import app.familychat.protocol.TurnServers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.Camera2Enumerator
import org.webrtc.CameraVideoCapturer
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpSender
import org.webrtc.RtpTransceiver
import org.webrtc.ScreenCapturerAndroid
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoSource
import org.webrtc.VideoTrack
import org.webrtc.audio.JavaAudioDeviceModule
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

private const val TAG = "RtcMedia"
/** Ways to reach this phone are collected for this long and then sent together. */
private const val CANDIDATE_BATCH_MS = 150L
/** How often the picture of a screen on which nothing moves is sent again. */
private const val STILL_SCREEN_MS = 1_000L
/** How long a relay pass is used again before a new one is fetched (it is good for six hours). */
private const val PASS_REUSE_MS = 3_600_000L

/**
 * The relay addresses a group's call uses: those over UDP only. Over TCP every connection would take a second place
 * on the relay, and a full call would not fit.
 */
/**
 * How big and how fast this phone's camera picture is in a group's call with [connections] others: it is sent once
 * per person, so it gets smaller as the call grows. Width, height, pictures a second.
 */
internal fun groupCapture(connections: Int): Triple<Int, Int, Int> = when {
    connections <= 1 -> Triple(1280, 720, 30)   // two people: as sharp as a call between two
    connections >= 4 -> Triple(480, 270, 15)
    else -> Triple(640, 360, 24)
}

/**
 * How big and how fast this phone's screen is sent, for a screen of [width] x [height] and [connections] others in
 * the call: small enough to travel, big enough to read what is written on it. Width, height, pictures a second.
 */
internal fun screenCapture(width: Int, height: Int, connections: Int): Triple<Int, Int, Int> {
    val short = if (connections >= 4) 540 else 720
    val scale = minOf(1f, short.toFloat() / minOf(width, height).coerceAtLeast(1))
    fun even(v: Float) = ((v + 0.5f).toInt() / 2 * 2).coerceAtLeast(2)
    return Triple(even(width * scale), even(height * scale), if (connections >= 4) 10 else 15)
}

internal fun groupRelayUrls(urls: List<String>): List<String> = urls.filterNot { "transport=tcp" in it.lowercase() }

/**
 * Sound and picture of a call, made with WebRTC: one direct, encrypted connection to the other phone — in a group's
 * call one to each of the others. The keys of a connection are agreed between its two phones; their fingerprints
 * travel in the (end-to-end encrypted) call messages, so nobody in between — not the relay either — can listen in.
 *
 * Sound and picture are always both arranged; the camera only runs while it is switched on, so turning it on later
 * needs nothing new arranged. Everything WebRTC is done on one thread of its own.
 */
class RtcMedia(
    private val context: Context,
    /** Where calls can be relayed, with a pass; null if that could not be found out. */
    private val turn: suspend () -> TurnServers?,
    /** The owner chose to let every call go through the relay, so that the other side never sees this phone's address. */
    private val alwaysRelay: () -> Boolean,
) : CallMedia {
    private val _events = MutableSharedFlow<MediaEvent>(extraBufferCapacity = 256)
    override val events: SharedFlow<MediaEvent> = _events

    private val thread = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "fc-rtc").apply { isDaemon = true } }
    private val onThread = thread.asCoroutineDispatcher()

    /** For drawing pictures: shared by the camera, the coders and the views on screen. */
    val egl: EglBase by lazy { EglBase.create() }
    private var factory: PeerConnectionFactory? = null

    /** This phone's camera picture while the camera is on, and the other phone's picture once it arrives. */
    val localVideo = MutableStateFlow<VideoTrack?>(null)
    val remoteVideo = MutableStateFlow<VideoTrack?>(null)
    /** In a group's call: the picture of each of the others, by member id. */
    val remoteVideos = MutableStateFlow<Map<String, VideoTrack>>(emptyMap())
    val frontCamera = MutableStateFlow(true)
    val muted = MutableStateFlow(false)
    /** The connection dropped and WebRTC is trying to get it back. */
    val reconnecting = MutableStateFlow(false)

    private class Leg(val callId: String, val peerUserId: String, val pc: PeerConnection) {
        var videoSender: RtpSender? = null
        var remoteSet = false
        val waiting = ArrayList<IceCandidate>()
        val outbox = ArrayList<IceCandidateWire>()
        var flush: ScheduledFuture<*>? = null
    }
    private class Local(val audioSource: AudioSource, val audio: AudioTrack, val videoSource: VideoSource, val video: VideoTrack) {
        var capturer: CameraVideoCapturer? = null
        var helper: SurfaceTextureHelper? = null
        var capturing = false
        /** What the camera was last started with. */
        var format: Triple<Int, Int, Int>? = null
        /** This phone's screen, while it is shown in place of the camera picture. */
        var screen: Screen? = null
    }
    private class Screen(val capturer: ScreenCapturerAndroid, val helper: SurfaceTextureHelper, val source: VideoSource, val track: VideoTrack, var format: Triple<Int, Int, Int>) {
        /** Sends the picture again while nothing on the screen moves. */
        var again: java.util.concurrent.ScheduledFuture<*>? = null
    }
    /** The connections of the call, by the member id of the other phone. */
    private val legs = LinkedHashMap<String, Leg>()
    /** The call they and the microphone belong to, and whether it is a group's. */
    private var current: String? = null
    @Volatile private var group = false
    /** Whose connection dropped and is being won back. */
    private val shaky = HashSet<String>()
    private var local: Local? = null

    private fun factory(): PeerConnectionFactory = factory ?: run {
        PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(context.applicationContext).createInitializationOptions())
        val audio = JavaAudioDeviceModule.builder(context.applicationContext)
            .setUseHardwareAcousticEchoCanceler(true).setUseHardwareNoiseSuppressor(true).createAudioDeviceModule()
        PeerConnectionFactory.builder()
            .setAudioDeviceModule(audio)
            .setVideoEncoderFactory(DefaultVideoEncoderFactory(egl.eglBaseContext, true, true))
            .setVideoDecoderFactory(DefaultVideoDecoderFactory(egl.eglBaseContext))
            .createPeerConnectionFactory()
            .also { audio.release(); factory = it }
    }

    override suspend fun createOffer(callId: String, peerUserId: String, video: Boolean): String {
        val servers = serversFor()
        return withContext(onThread) {
            val l = open(callId, peerUserId, servers, video)
            val offer = l.pc.create { createOffer(it, MediaConstraints()) }
            l.pc.set { setLocalDescription(it, offer) }
            offer.description
        }
    }

    override suspend fun acceptOffer(callId: String, peerUserId: String, sdp: String, video: Boolean): String {
        val servers = serversFor()
        return withContext(onThread) {
            val l = open(callId, peerUserId, servers, video)
            l.pc.set { setRemoteDescription(it, SessionDescription(SessionDescription.Type.OFFER, sdp)) }
            remoteIsSet(l)
            val answer = l.pc.create { createAnswer(it, MediaConstraints()) }
            l.pc.set { setLocalDescription(it, answer) }
            answer.description
        }
    }

    override suspend fun acceptAnswer(callId: String, peerUserId: String, sdp: String) = withContext(onThread) {
        val l = legs[peerUserId]?.takeIf { it.callId == callId } ?: return@withContext
        l.pc.set { setRemoteDescription(it, SessionDescription(SessionDescription.Type.ANSWER, sdp)) }
        remoteIsSet(l)
    }

    override fun addCandidates(callId: String, peerUserId: String, candidates: List<IceCandidateWire>) = post {
        val l = legs[peerUserId]?.takeIf { it.callId == callId } ?: return@post
        for (c in candidates) {
            val ice = IceCandidate(c.mid, c.index, c.sdp)
            if (l.remoteSet) l.pc.addIceCandidate(ice) else l.waiting += ice
        }
    }

    override fun setCamera(callId: String, on: Boolean) = post {
        if (current == callId) camera(on)
    }

    override suspend fun startLocal(callId: String, video: Boolean) = withContext(onThread) {
        if (current != callId) { dropLegs(); current = callId }
        group = true
        local()
        if (video) camera(true)
    }

    override fun closePeer(callId: String, peerUserId: String) = post {
        val l = legs[peerUserId]?.takeIf { it.callId == callId } ?: return@post
        legs.remove(peerUserId)
        l.flush?.cancel(false)
        shaky -= peerUserId; reconnecting.value = shaky.isNotEmpty()
        remoteVideos.value = remoteVideos.value - peerUserId
        thread.schedule({ runCatching { l.pc.dispose() } }, 300, TimeUnit.MILLISECONDS)
        tune()
    }

    override fun close(callId: String) = post {
        if (current != callId) return@post
        val all = legs.values.toList()
        legs.clear(); current = null; group = false; shaky.clear()
        all.forEach { it.flush?.cancel(false) }
        localVideo.value = null; remoteVideo.value = null; remoteVideos.value = emptyMap(); reconnecting.value = false; muted.value = false; frontCamera.value = true
        val mine = local; local = null
        val shown = mine?.screen; mine?.screen = null
        if (shown != null) { watchScreen(false); shown.again?.cancel(false); runCatching { shown.capturer.stopCapture() } }   // the screen is let go at once
        // The views on screen let go of the pictures on the main thread; give them a moment before the pictures go.
        thread.schedule({
            runCatching { mine?.capturer?.let { if (mine.capturing) it.stopCapture(); it.dispose() } }
            all.forEach { l -> runCatching { l.pc.dispose() } }   // also ends the tracks they carried
            shown?.let { s -> runCatching { s.capturer.dispose() }; runCatching { s.helper.dispose() }; runCatching { s.track.dispose() }; runCatching { s.source.dispose() } }
            runCatching { mine?.helper?.dispose() }
            runCatching { mine?.videoSource?.dispose() }
            runCatching { mine?.audioSource?.dispose() }
        }, 300, TimeUnit.MILLISECONDS)
    }

    fun setMuted(on: Boolean) = post { local?.audio?.setEnabled(!on); muted.value = on }

    fun switchCamera() = post {
        val c = local?.capturer ?: return@post
        c.switchCamera(object : CameraVideoCapturer.CameraSwitchHandler {
            override fun onCameraSwitchDone(front: Boolean) { frontCamera.value = front }
            override fun onCameraSwitchError(error: String?) { Log.w(TAG, "camera switch failed: $error") }
        })
    }

    /** Android's pass for showing the screen, given by the owner a moment ago. Good for one showing. */
    @Volatile var screenGrant: android.content.Intent? = null
    /** Android itself ended the showing of the screen (its own "stop" was pressed, the phone was locked). */
    @Volatile var onScreenEnded: (() -> Unit)? = null

    override suspend fun setScreen(callId: String, on: Boolean): Boolean = withContext(onThread) {
        val mine = local
        if (current != callId || mine == null) return@withContext false
        if (!on) { stopScreen(mine); return@withContext true }
        if (mine.screen != null) return@withContext true
        val grant = screenGrant ?: return@withContext false
        screenGrant = null   // Android takes a pass once
        val f = factory()
        val source = f.createVideoSource(true)
        val helper = SurfaceTextureHelper.create("fc-screen", egl.eglBaseContext)
        var capturer: ScreenCapturerAndroid? = null
        val made = ScreenCapturerAndroid(grant, object : android.media.projection.MediaProjection.Callback() {
            // Android ended it: its own "stop" was pressed, the phone was locked, another app took the screen.
            override fun onStop() = post { if (capturer != null && local?.screen?.capturer === capturer) onScreenEnded?.invoke() }
        })
        capturer = made
        val format = screenFormat()
        try {
            // Each picture goes out with the time it goes out at: one that is sent again (see below) would else
            // carry the time of its first sending.
            val out = source.capturerObserver
            made.initialize(helper, context.applicationContext, object : org.webrtc.CapturerObserver {
                override fun onCapturerStarted(success: Boolean) = out.onCapturerStarted(success)
                override fun onCapturerStopped() = out.onCapturerStopped()
                override fun onFrameCaptured(frame: org.webrtc.VideoFrame) = out.onFrameCaptured(org.webrtc.VideoFrame(frame.buffer, frame.rotation, System.nanoTime()))
            })
            made.startCapture(format.first, format.second, format.third)
        } catch (e: Exception) {   // the call service has not said so, the pass was used before, the phone refuses
            Log.w(TAG, "the screen could not be shown", e)
            runCatching { made.dispose() }; runCatching { helper.dispose() }; runCatching { source.dispose() }
            return@withContext false
        }
        val track = f.createVideoTrack("screen", source)
        val shown = Screen(made, helper, source, track, format)
        mine.screen = shown
        for (l in legs.values) runCatching { l.videoSender?.setTrack(track, false) }
        tune()
        watchScreen(true)
        // Android hands over a picture only when something on the screen changes. Whoever comes into the call later,
        // or lost a picture on the way, would look at nothing until then: the last one is sent again and again.
        shown.again = thread.scheduleWithFixedDelay({ if (local?.screen === shown) runCatching { helper.forceFrame() } }, STILL_SCREEN_MS, STILL_SCREEN_MS, TimeUnit.MILLISECONDS)
        true
    }

    private fun stopScreen(mine: Local) {
        val s = mine.screen ?: return
        mine.screen = null
        watchScreen(false); s.again?.cancel(false)
        for (l in legs.values) runCatching { l.videoSender?.setTrack(mine.video, false) }
        runCatching { s.capturer.stopCapture() }
        tune()
        thread.schedule({ runCatching { s.capturer.dispose() }; runCatching { s.helper.dispose() }; runCatching { s.track.dispose() }; runCatching { s.source.dispose() } }, 300, TimeUnit.MILLISECONDS)
    }

    private fun screenFormat(): Triple<Int, Int, Int> {
        val (w, h) = if (android.os.Build.VERSION.SDK_INT >= 30)
            context.getSystemService(android.view.WindowManager::class.java).maximumWindowMetrics.bounds.let { it.width() to it.height() }
            else context.resources.displayMetrics.let { it.widthPixels to it.heightPixels }
        return screenCapture(w, h, legs.size)
    }

    /** The screen was turned, or the call grew or shrank: the picture of the screen follows. */
    private fun fitScreen() {
        val s = local?.screen ?: return
        val f = screenFormat()
        if (f != s.format) runCatching { s.capturer.changeCaptureFormat(f.first, f.second, f.third); s.format = f }
    }

    private val turning = object : android.hardware.display.DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {}
        override fun onDisplayRemoved(displayId: Int) {}
        override fun onDisplayChanged(displayId: Int) { if (displayId == android.view.Display.DEFAULT_DISPLAY) post { fitScreen() } }
    }
    /**
     * A screen that goes dark — switched off, locked, run out — ends the showing: nothing of a locked phone (what
     * arrives on it, how it is unlocked) is to go out. Newer Android sees to that itself; older ones do not.
     */
    private val dark = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: Context, intent: android.content.Intent) {
            if (intent.action == android.content.Intent.ACTION_SCREEN_OFF) post { if (local?.screen != null) onScreenEnded?.invoke() }
        }
    }
    private var watching = false
    /** While the screen is shown: follow its turning, and its going dark. */
    private fun watchScreen(on: Boolean) {
        if (watching == on) return
        watching = on
        runCatching {
            val displays = context.getSystemService(android.hardware.display.DisplayManager::class.java)
            if (on) displays.registerDisplayListener(turning, android.os.Handler(android.os.Looper.getMainLooper())) else displays.unregisterDisplayListener(turning)
        }
        runCatching {
            val app = context.applicationContext
            if (on) androidx.core.content.ContextCompat.registerReceiver(app, dark, android.content.IntentFilter(android.content.Intent.ACTION_SCREEN_OFF), androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED)
            else app.unregisterReceiver(dark)
        }
    }

    private fun camera(on: Boolean) {
        val mine = local ?: return
        if (on == mine.capturing) return
        if (!on) {
            runCatching { mine.capturer?.stopCapture() }
            mine.capturing = false; mine.video.setEnabled(false); localVideo.value = null
            return
        }
        try {
            val capturer = mine.capturer ?: run {
                val cameras = Camera2Enumerator(context)
                val name = cameras.deviceNames.firstOrNull { cameras.isFrontFacing(it) } ?: cameras.deviceNames.firstOrNull() ?: return
                frontCamera.value = cameras.isFrontFacing(name)
                val helper = SurfaceTextureHelper.create("fc-camera", egl.eglBaseContext)
                cameras.createCapturer(name, null).also {
                    it.initialize(helper, context.applicationContext, mine.videoSource.capturerObserver)
                    mine.capturer = it; mine.helper = helper
                }
            }
            val f = if (group) groupCapture(legs.size) else Triple(1280, 720, 30)
            capturer.startCapture(f.first, f.second, f.third)
            mine.format = f
            mine.capturing = true; mine.video.setEnabled(true); localVideo.value = mine.video
        } catch (e: Exception) {   // no camera permission, camera in use by another app
            Log.w(TAG, "camera could not start", e)
        }
    }

    @Volatile private var pass: TurnServers? = null
    @Volatile private var passAt = 0L

    /**
     * The pass for the relay. It is good for hours, so one fetched lately is used again: setting up a call should
     * not wait for the server each time (and a call on a bad network least of all).
     */
    private suspend fun pass(): TurnServers? {
        pass?.let { p -> if (SystemClock.elapsedRealtime() - passAt < minOf(PASS_REUSE_MS, p.ttlSeconds * 500L)) return p }
        val fresh = withTimeoutOrNull(5000) { runCatching { turn() }.getOrNull() }?.takeIf { it.urls.isNotEmpty() } ?: return null
        pass = fresh; passAt = SystemClock.elapsedRealtime()
        return fresh
    }

    /** Fetches the relay pass ahead of a call, so that the call itself need not wait for it. */
    suspend fun prepare() { pass() }

    private suspend fun serversFor(): List<PeerConnection.IceServer> {
        val t = pass()
        // "Protect IP address in calls" means: through the relay or not at all. Without the relay there is no call —
        // never an ordinary one that shows the address after all.
        if (t == null && alwaysRelay()) throw IOException("the call relay cannot be reached")
        if (t == null) return emptyList()
        val urls = if (group) groupRelayUrls(t.urls) else t.urls
        if (urls.isEmpty()) { if (alwaysRelay()) throw IOException("the call relay cannot be reached"); return emptyList() }
        return listOf(PeerConnection.IceServer.builder(urls).setUsername(t.username).setPassword(t.credential).createIceServer())
    }

    /** This phone's microphone and (still dark) camera picture for the call. */
    private fun local(): Local = local ?: run {
        val f = factory()
        val audioSource = f.createAudioSource(MediaConstraints())
        val videoSource = f.createVideoSource(false)
        Local(audioSource, f.createAudioTrack("audio", audioSource), videoSource, f.createVideoTrack("video", videoSource).apply { setEnabled(false) }).also { local = it }
    }

    private fun dropLegs() {
        val all = legs.values.toList()
        legs.clear(); shaky.clear(); remoteVideos.value = emptyMap(); remoteVideo.value = null; reconnecting.value = false
        all.forEach { old -> old.flush?.cancel(false); runCatching { old.pc.dispose() } }
    }

    /**
     * A group's call sends this phone's picture once per person: the more people, the smaller and slower each one,
     * so that eight phones on home connections can still see each other.
     */
    private fun tune() {
        if (!group) return
        val many = legs.size >= 4
        val two = legs.size <= 1
        for (l in legs.values) runCatching {
            val sender = l.videoSender ?: return@runCatching
            val p = sender.parameters
            if (p.encodings.isNotEmpty()) {
                // (Writing on a screen needs more than a face does to stay readable; it moves less, so fewer pictures do.)
                val screen = local?.screen != null
                p.encodings[0].maxBitrateBps = if (two) null else if (screen) (if (many) 500_000 else 900_000) else if (many) 250_000 else 500_000
                p.encodings[0].maxFramerate = if (two) null else if (screen) (if (many) 10 else 15) else if (many) 15 else 24
                sender.parameters = p
            }
        }
        // Changing the size restarts the camera — everyone sees the picture stop for a moment — so only when it must.
        val f = groupCapture(legs.size)
        local?.let { m -> if (m.capturing && m.format != f) runCatching { m.capturer?.changeCaptureFormat(f.first, f.second, f.third); m.format = f } }
        fitScreen()
    }

    private fun open(callId: String, peerUserId: String, servers: List<PeerConnection.IceServer>, video: Boolean): Leg {
        // Another call's connections are over; so is an earlier connection to the same phone.
        if (current != callId) { dropLegs(); current = callId; group = false }
        legs.remove(peerUserId)?.let { old -> old.flush?.cancel(false); runCatching { old.pc.dispose() } }
        val f = factory()
        val mine = local()
        val config = PeerConnection.RTCConfiguration(servers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
            bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
            rtcpMuxPolicy = PeerConnection.RtcpMuxPolicy.REQUIRE
            iceTransportsType = if (alwaysRelay()) PeerConnection.IceTransportsType.RELAY else PeerConnection.IceTransportsType.ALL
            // One connection per person: each asks the relay on one network only, so that a full call stays within
            // the relay's ports.
            if (group) candidateNetworkPolicy = PeerConnection.CandidateNetworkPolicy.LOW_COST
        }
        lateinit var l: Leg
        val pc = f.createPeerConnection(config, object : PeerConnection.Observer {
            override fun onIceCandidate(c: IceCandidate) = post {
                if (legs[peerUserId] !== l) return@post
                l.outbox += IceCandidateWire(c.sdpMid.orEmpty(), c.sdpMLineIndex, c.sdp)
                if (l.flush == null) l.flush = thread.schedule({
                    l.flush = null
                    if (legs[peerUserId] === l && l.outbox.isNotEmpty()) { _events.tryEmit(MediaEvent.LocalCandidates(callId, peerUserId, l.outbox.toList())); l.outbox.clear() }
                }, CANDIDATE_BATCH_MS, TimeUnit.MILLISECONDS)
            }
            override fun onConnectionChange(state: PeerConnection.PeerConnectionState) = post {
                if (legs[peerUserId] !== l) return@post
                when (state) {
                    PeerConnection.PeerConnectionState.CONNECTED -> { shaky -= peerUserId; reconnecting.value = shaky.isNotEmpty(); _events.tryEmit(MediaEvent.Connected(callId, peerUserId)) }
                    // A far end that vanishes without a word ends in FAILED by itself (RtcLoopbackTest holds that).
                    PeerConnection.PeerConnectionState.DISCONNECTED -> { shaky += peerUserId; reconnecting.value = true }
                    PeerConnection.PeerConnectionState.FAILED -> { _events.tryEmit(MediaEvent.Failed(callId, peerUserId)) }
                    else -> Unit
                }
            }
            override fun onTrack(transceiver: RtpTransceiver) {
                val track = transceiver.receiver.track()
                if (track is VideoTrack) post { if (legs[peerUserId] === l) { remoteVideo.value = track; remoteVideos.value = remoteVideos.value + (peerUserId to track) } }
            }
            override fun onSignalingChange(state: PeerConnection.SignalingState) {}
            override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) {}
            override fun onIceConnectionReceivingChange(receiving: Boolean) {}
            override fun onIceGatheringChange(state: PeerConnection.IceGatheringState) {}
            override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>) {}
            override fun onAddStream(stream: MediaStream) {}
            override fun onRemoveStream(stream: MediaStream) {}
            override fun onDataChannel(channel: DataChannel) {}
            override fun onRenegotiationNeeded() {}
        }) ?: error("no connection could be made")
        l = Leg(callId, peerUserId, pc)
        legs[peerUserId] = l
        pc.addTrack(mine.audio, listOf("fc"))
        l.videoSender = pc.addTrack(mine.screen?.track ?: mine.video, listOf("fc"))   // whoever comes in while the screen is shown sees it
        if (video) camera(true)
        tune()
        return l
    }

    private fun remoteIsSet(l: Leg) {
        l.remoteSet = true
        l.waiting.forEach { l.pc.addIceCandidate(it) }
        l.waiting.clear()
    }

    private fun post(block: () -> Unit) { thread.execute { runCatching(block).onFailure { Log.w(TAG, "rtc", it) } } }

    private suspend fun PeerConnection.create(ask: PeerConnection.(SdpObserver) -> Unit): SessionDescription = suspendCancellableCoroutine { c ->
        ask(object : SdpObserver {
            override fun onCreateSuccess(d: SessionDescription) { c.resume(d) }
            override fun onCreateFailure(error: String?) { c.resumeWithException(IllegalStateException(error ?: "could not describe the call")) }
            override fun onSetSuccess() {}
            override fun onSetFailure(error: String?) {}
        })
    }

    private suspend fun PeerConnection.set(ask: PeerConnection.(SdpObserver) -> Unit): Unit = suspendCancellableCoroutine { c ->
        ask(object : SdpObserver {
            override fun onSetSuccess() { c.resume(Unit) }
            override fun onSetFailure(error: String?) { c.resumeWithException(IllegalStateException(error ?: "could not use the call's description")) }
            override fun onCreateSuccess(d: SessionDescription) {}
            override fun onCreateFailure(error: String?) {}
        })
    }
}
