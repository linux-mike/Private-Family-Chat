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
import org.webrtc.RtpTransceiver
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
/** How long a relay pass is used again before a new one is fetched (it is good for six hours). */
private const val PASS_REUSE_MS = 3_600_000L

/**
 * Sound and picture of a call, made with WebRTC: one direct, encrypted connection to the other phone. The keys of
 * that connection are agreed between the two phones; their fingerprints travel in the (end-to-end encrypted) call
 * messages, so nobody in between — not the relay either — can listen in.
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
    val frontCamera = MutableStateFlow(true)
    val muted = MutableStateFlow(false)
    /** The connection dropped and WebRTC is trying to get it back. */
    val reconnecting = MutableStateFlow(false)

    private class Leg(val callId: String, val peerUserId: String, val pc: PeerConnection) {
        var remoteSet = false
        val waiting = ArrayList<IceCandidate>()
        val outbox = ArrayList<IceCandidateWire>()
        var flush: ScheduledFuture<*>? = null
    }
    private class Local(val audioSource: AudioSource, val audio: AudioTrack, val videoSource: VideoSource, val video: VideoTrack) {
        var capturer: CameraVideoCapturer? = null
        var helper: SurfaceTextureHelper? = null
        var capturing = false
    }
    private var leg: Leg? = null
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
        val l = leg?.takeIf { it.callId == callId && it.peerUserId == peerUserId } ?: return@withContext
        l.pc.set { setRemoteDescription(it, SessionDescription(SessionDescription.Type.ANSWER, sdp)) }
        remoteIsSet(l)
    }

    override fun addCandidates(callId: String, peerUserId: String, candidates: List<IceCandidateWire>) = post {
        val l = leg?.takeIf { it.callId == callId && it.peerUserId == peerUserId } ?: return@post
        for (c in candidates) {
            val ice = IceCandidate(c.mid, c.index, c.sdp)
            if (l.remoteSet) l.pc.addIceCandidate(ice) else l.waiting += ice
        }
    }

    override fun setCamera(callId: String, on: Boolean) = post {
        if (leg?.callId == callId) camera(on)
    }

    override fun close(callId: String) = post {
        val l = leg?.takeIf { it.callId == callId } ?: return@post
        leg = null
        l.flush?.cancel(false)
        localVideo.value = null; remoteVideo.value = null; reconnecting.value = false; muted.value = false; frontCamera.value = true
        val mine = local; local = null
        // The views on screen let go of the pictures on the main thread; give them a moment before the pictures go.
        thread.schedule({
            runCatching { mine?.capturer?.let { if (mine.capturing) it.stopCapture(); it.dispose() } }
            runCatching { l.pc.dispose() }   // also ends the tracks it carried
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
            capturer.startCapture(1280, 720, 30)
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
        return listOf(PeerConnection.IceServer.builder(t.urls).setUsername(t.username).setPassword(t.credential).createIceServer())
    }

    private fun open(callId: String, peerUserId: String, servers: List<PeerConnection.IceServer>, video: Boolean): Leg {
        leg?.let { old -> leg = null; runCatching { old.pc.dispose() } }
        val f = factory()
        val mine = local ?: run {
            val audioSource = f.createAudioSource(MediaConstraints())
            val videoSource = f.createVideoSource(false)
            Local(audioSource, f.createAudioTrack("audio", audioSource), videoSource, f.createVideoTrack("video", videoSource).apply { setEnabled(false) }).also { local = it }
        }
        val config = PeerConnection.RTCConfiguration(servers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
            bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
            rtcpMuxPolicy = PeerConnection.RtcpMuxPolicy.REQUIRE
            iceTransportsType = if (alwaysRelay()) PeerConnection.IceTransportsType.RELAY else PeerConnection.IceTransportsType.ALL
        }
        lateinit var l: Leg
        val pc = f.createPeerConnection(config, object : PeerConnection.Observer {
            override fun onIceCandidate(c: IceCandidate) = post {
                if (leg !== l) return@post
                l.outbox += IceCandidateWire(c.sdpMid.orEmpty(), c.sdpMLineIndex, c.sdp)
                if (l.flush == null) l.flush = thread.schedule({
                    l.flush = null
                    if (leg === l && l.outbox.isNotEmpty()) { _events.tryEmit(MediaEvent.LocalCandidates(callId, peerUserId, l.outbox.toList())); l.outbox.clear() }
                }, CANDIDATE_BATCH_MS, TimeUnit.MILLISECONDS)
            }
            override fun onConnectionChange(state: PeerConnection.PeerConnectionState) = post {
                if (leg !== l) return@post
                when (state) {
                    PeerConnection.PeerConnectionState.CONNECTED -> { reconnecting.value = false; _events.tryEmit(MediaEvent.Connected(callId, peerUserId)) }
                    // A far end that vanishes without a word ends in FAILED by itself (RtcLoopbackTest holds that).
                    PeerConnection.PeerConnectionState.DISCONNECTED -> reconnecting.value = true
                    PeerConnection.PeerConnectionState.FAILED -> { _events.tryEmit(MediaEvent.Failed(callId, peerUserId)) }
                    else -> Unit
                }
            }
            override fun onTrack(transceiver: RtpTransceiver) {
                val track = transceiver.receiver.track()
                if (track is VideoTrack) post { if (leg === l) remoteVideo.value = track }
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
        leg = l
        pc.addTrack(mine.audio, listOf("fc"))
        pc.addTrack(mine.video, listOf("fc"))
        if (video) camera(true)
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
