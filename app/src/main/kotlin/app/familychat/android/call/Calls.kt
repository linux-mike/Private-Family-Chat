package app.familychat.android.call

import app.familychat.core.call.GroupCallInfo
import android.app.Application
import android.content.Context
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.CompletableDeferred
import android.os.Build
import android.content.Intent
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import app.familychat.android.AppContainer
import app.familychat.core.call.CallEnd
import app.familychat.core.call.CallEngine
import app.familychat.core.call.CallPhase
import app.familychat.core.call.CallState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import app.familychat.core.call.CallReaction
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import app.familychat.protocol.CallLink
import app.familychat.core.call.RoomEntry

/**
 * Calls as the phone experiences them: joins the call logic ([CallEngine]) to ringing, tones, the loudspeaker,
 * the notification and the call screen. Lives as long as the app.
 */
class Calls(private val app: Application, private val container: AppContainer) {
    private val prefs = app.getSharedPreferences("settings", Context.MODE_PRIVATE)
    /** Every call goes through the relay, so the other side never learns this phone's network address. */
    val alwaysRelay = MutableStateFlow(prefs.getBoolean(KEY_RELAY, false))
    fun setAlwaysRelay(on: Boolean) { prefs.edit().putBoolean(KEY_RELAY, on).apply(); alwaysRelay.value = on }

    /** The newest call the list of calls showed when it was last looked at: missed calls after it are counted on the tab. */
    val awake = StayAwake(app)
    val callsSeenAt = MutableStateFlow(prefs.getLong(KEY_CALLS_SEEN, 0L))
    fun callsSeen(newest: Long) { if (newest > callsSeenAt.value) { prefs.edit().putLong(KEY_CALLS_SEEN, newest).apply(); callsSeenAt.value = newest } }

    val media = RtcMedia(app, turn = { container.api.turn() }, alwaysRelay = { alwaysRelay.value })
    // (Android can end the showing of the screen by itself: the call, and with it the other phones, are told.)
    init { media.onScreenEnded = { stopScreen() } }
    val audio = CallAudio(app)
    val notifier = CallNotifier(app, container)
    /** The call this phone is in; for a moment after it ended, the ended call. */
    val state = MutableStateFlow<CallState?>(null)
    /** The calls known to be running in this phone's groups, by group: they can be joined. */
    val ongoing = MutableStateFlow<Map<String, GroupCallInfo>>(emptyMap())
    /** Someone calls while this phone is in a call: their call, waiting to be taken or turned away. */
    val waiting = MutableStateFlow<CallState?>(null)
    private val _reactions = MutableSharedFlow<CallReaction>(extraBufferCapacity = 32)
    /** Emoji sent into the call this phone is in, its own included. */
    val reactions: SharedFlow<CallReaction> = _reactions

    private val main = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var engine: CallEngine? = null
    /** Where call signals from the server go. Open to the on-device tests, which let a call come in this way. */
    internal val signals: app.familychat.core.call.CallSignals? get() = engine
    private var watching: Job? = null
    private var watchingGroups: Job? = null
    private var watchingMore: Job? = null

    fun attach(e: CallEngine) {
        engine = e
        e.start()
        container.scope.launch { media.prepare() }   // the relay pass, so that the first call need not wait for it
        watching = main.launch {
            var last: CallState? = null
            e.state.collect { s -> state.value = s; runCatching { react(last, s) }; last = s }
        }
        watchingGroups = main.launch { e.ongoing.collect { ongoing.value = it } }
        watchingMore = main.launch {
            launch { e.reactions.collect { _reactions.tryEmit(it) } }
            var last: CallState? = null
            e.callWaiting.collect { k -> waiting.value = k; runCatching { knocked(last, k) }; last = k }
        }
    }

    /** The account is gone from this phone: end whatever is going on. */
    suspend fun detach() {
        runCatching { engine?.hangUp() }
        watching?.cancel(); watching = null; watchingGroups?.cancel(); watchingGroups = null; watchingMore?.cancel(); watchingMore = null; engine = null
        main.launch { quiet(); state.value = null; ongoing.value = emptyMap(); waiting.value = null }
    }

    /** Calls someone. False if this phone is in a call already or there is no connection to the server. */
    suspend fun call(peerUserId: String, video: Boolean): Boolean = engine?.call(peerUserId, video) ?: false
    /** Calls a group — everyone in it rings — or joins the call that is running in it. False as for [call]. */
    suspend fun callGroup(groupId: String, video: Boolean, ring: Set<String>? = null): Boolean = engine?.callGroup(groupId, video, ring) ?: false
    /** Joins the call that is running in a group, and only that: false if it is over (nobody is made to ring). */
    suspend fun joinGroup(groupId: String, video: Boolean): Boolean = engine?.joinGroup(groupId, video) ?: false
    /** Comes into the call behind a call link; nobody is rung. */
    suspend fun joinRoom(link: CallLink, camera: Boolean): RoomEntry =
        engine?.joinRoom(link, camera) ?: RoomEntry.NO_SERVER
    fun accept() { container.scope.launch { engine?.accept() } }
    fun decline() { container.scope.launch { engine?.decline() } }
    fun hangUp() { container.scope.launch { engine?.hangUp() } }
    fun setCamera(on: Boolean) { container.scope.launch { engine?.setCamera(on) } }
    /** Ends the call this phone is in and takes the one that waits; [camera]: with this phone's camera, if that call has pictures. */
    fun acceptWaiting(camera: Boolean) { container.scope.launch { engine?.acceptWaiting(camera) } }
    fun declineWaiting() { container.scope.launch { engine?.declineWaiting() } }
    /** Sends an emoji into the call. */
    fun react(emoji: String) { container.scope.launch { engine?.react(emoji) } }
    /** Raises or lowers this phone's hand in a group's call. */
    fun setHand(up: Boolean) { container.scope.launch { engine?.setHand(up) } }

    /** Android's pass for the screen was just given, and the call service has to say so before it can be used. */
    @Volatile private var screenPending = false
    /** Whether the call service has to name the showing of the screen among what it does. */
    val showsScreen: Boolean get() = screenPending || state.value?.let { it.screen && !it.over } == true
    @Volatile private var serviceSaid: CompletableDeferred<Boolean>? = null
    /** The call service has shown itself to Android; [withScreen]: naming the showing of the screen was accepted. */
    internal fun serviceStarted(withScreen: Boolean) { serviceSaid?.complete(withScreen) }
    /**
     * Has the call service name the showing of the screen: Android lets the screen be captured only while a service
     * that says so is running. True once Android has accepted that.
     */
    internal var screenService: suspend () -> Boolean = {
        if (Build.VERSION.SDK_INT < 29) true
        else {
            val was = screenPending
            val said = CompletableDeferred<Boolean>()
            serviceSaid = said; screenPending = true
            try { CallService.start(app); withTimeoutOrNull(4_000) { said.await() } == true }
            finally { serviceSaid = null; screenPending = was }
        }
    }
    /**
     * Shows this phone's screen in the call; [grant] is Android's pass for it, which the owner just gave.
     * False if the screen is not shown.
     */
    suspend fun shareScreen(grant: Intent): Boolean {
        val e = engine ?: return false
        if (state.value?.let { !it.over && it.phase == CallPhase.ACTIVE } != true) return false
        screenPending = true
        try {
            if (!screenService()) return false
            media.screenGrant = grant
            return e.setScreen(true)
        } finally { media.screenGrant = null; screenPending = false }
    }
    fun stopScreen() { container.scope.launch { engine?.setScreen(false) } }

    /** A call began to wait here, or stopped. */
    private fun knocked(before: CallState?, k: CallState?) {
        if (k == null) {
            audio.stopKnock()
            // (If it rings now — the running call ended first — the notification is the ringing call's.)
            if (state.value?.phase != CallPhase.RINGING_HERE) notifier.cancelIncoming()
            return
        }
        if (before?.callId == k.callId) return
        val phase = state.value?.phase
        // (Also while this phone waits alone in the call of a link: that can take long, and nothing else would be heard.)
        if (phase == CallPhase.ACTIVE || phase == CallPhase.CONNECTING || (phase == CallPhase.CALLING && state.value?.room == true)) audio.knock()
        // On the call screen it shows there; anywhere else Android shows it, with the same two choices.
        if (!CallActivity.showsCall) notifier.incoming(k, waiting = true)
    }
    fun dismiss() { engine?.clear() }

    private fun react(before: CallState?, s: CallState?) {
        // Waiting alone in the call of a link, the phone has to say "still here" every half minute, and nothing is
        // heard that would keep it awake: for as long as that lasts (and a little longer than the wait can), it stays awake.
        awake.set(s != null && !s.over && s.room && s.phase == CallPhase.CALLING, ROOM_AWAKE_MS)
        if (s == null) { if (before != null && !before.over) quiet(); return }
        if (s.over) {
            if (before?.callId == s.callId && before.over) return
            ended(before?.takeIf { it.callId == s.callId }, s)
            return
        }
        // The call service is started when this phone enters a call (and again from the call screen when the camera
        // is allowed) — from the screen, that is. Android refuses microphone and camera to one started from behind.
        val entered = before == null || before.over || before.callId != s.callId || before.phase == CallPhase.RINGING_HERE
        when (s.phase) {
            CallPhase.RINGING_HERE -> {
                // A call that waited rings the moment the running one is over: the phone's sound is still set for
                // talking then (it is given back a moment after a call, see [ended]) — and a ringtone played like
                // that comes out of the earpiece, quietly.
                if (before != null && before.callId != s.callId) audio.end()
                audio.ring()
                // With the app open the call screen comes up by itself; otherwise Android shows it (over the lock
                // screen, or as a banner on top of whatever is on screen).
                if (ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) CallActivity.show(app)
                notifier.incoming(s)
            }
            CallPhase.CALLING -> {
                audio.begin(s.camera)
                // A group's call has nobody who says "it rings here": the tone starts with the call.
                // (Not in a call link's room: nobody is being called there, this phone just waits.)
                if (s.groupId != null && !s.room && entered) audio.ringback()
                if (entered) CallService.start(app)
            }
            CallPhase.RINGING_THERE -> { audio.begin(s.camera); if (before?.phase != CallPhase.RINGING_THERE) audio.ringback(); if (entered) CallService.start(app) }
            CallPhase.CONNECTING, CallPhase.ACTIVE -> {
                // Only on getting here: later news of the same call (a camera, someone joining) must not silence or
                // hide a caller who waits.
                val moved = before?.callId != s.callId || before.phase != s.phase
                val knock = waiting.value
                if (moved) { audio.stopRinging(); audio.stopTone(); if (knock == null) notifier.cancelIncoming() }
                audio.begin(s.camera)
                // (A call taken while another ran finds the sound already taken — for a voice call, perhaps.)
                if (entered && s.camera) audio.loud()
                // Someone who began to wait while it still rang at the other end is heard from now on.
                if (moved && knock != null) audio.knock()
                if (entered) CallService.start(app)
            }
            CallPhase.ENDED -> Unit
        }
        // A camera that goes on moves the sound to the loudspeaker: nobody holds a video call to the ear.
        if (s.camera && before?.callId == s.callId && !before.camera) audio.loud()
        // So does a screen that is shown, one's own or someone else's: it is looked at, not held to the ear (where
        // the phone would also turn its own screen dark).
        if (s.showsAScreen() && before?.callId == s.callId && !before.showsAScreen()) audio.loud()
    }

    private fun CallState.showsAScreen() = !over && (screen || peerScreen || members.any { it.screen })

    private fun ended(before: CallState?, s: CallState) {
        audio.stopRinging(); audio.stopTone()
        notifier.cancelIncoming()
        val busy = s.outgoing && s.end == CallEnd.BUSY
        if (busy) audio.busy() else if (before != null && before.phase != CallPhase.RINGING_HERE) audio.ended()
        main.launch {
            delay(if (busy) 3000 else 1500)
            if (state.value === s) { audio.stopTone(); audio.end(); engine?.clear() }
        }
    }

    private fun quiet() {
        awake.set(false)
        audio.stopRinging(); audio.stopTone(); audio.end()
        notifier.cancelIncoming()
    }

    private companion object { const val KEY_RELAY = "always_relay"; const val KEY_CALLS_SEEN = "calls_seen_at"; const val ROOM_AWAKE_MS = 16 * 60_000L }
}
