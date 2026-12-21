package app.familychat.android.call

import app.familychat.core.call.GroupCallInfo
import android.app.Application
import android.content.Context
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
    val callsSeenAt = MutableStateFlow(prefs.getLong(KEY_CALLS_SEEN, 0L))
    fun callsSeen(newest: Long) { if (newest > callsSeenAt.value) { prefs.edit().putLong(KEY_CALLS_SEEN, newest).apply(); callsSeenAt.value = newest } }

    val media = RtcMedia(app, turn = { container.api.turn() }, alwaysRelay = { alwaysRelay.value })
    val audio = CallAudio(app)
    val notifier = CallNotifier(app, container)
    /** The call this phone is in; for a moment after it ended, the ended call. */
    val state = MutableStateFlow<CallState?>(null)
    /** The calls known to be running in this phone's groups, by group: they can be joined. */
    val ongoing = MutableStateFlow<Map<String, GroupCallInfo>>(emptyMap())

    private val main = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var engine: CallEngine? = null
    /** Where call signals from the server go. Open to the on-device tests, which let a call come in this way. */
    internal val signals: app.familychat.core.call.CallSignals? get() = engine
    private var watching: Job? = null
    private var watchingGroups: Job? = null

    fun attach(e: CallEngine) {
        engine = e
        e.start()
        container.scope.launch { media.prepare() }   // the relay pass, so that the first call need not wait for it
        watching = main.launch {
            var last: CallState? = null
            e.state.collect { s -> state.value = s; runCatching { react(last, s) }; last = s }
        }
        watchingGroups = main.launch { e.ongoing.collect { ongoing.value = it } }
    }

    /** The account is gone from this phone: end whatever is going on. */
    suspend fun detach() {
        runCatching { engine?.hangUp() }
        watching?.cancel(); watching = null; watchingGroups?.cancel(); watchingGroups = null; engine = null
        main.launch { quiet(); state.value = null; ongoing.value = emptyMap() }
    }

    /** Calls someone. False if this phone is in a call already or there is no connection to the server. */
    suspend fun call(peerUserId: String, video: Boolean): Boolean = engine?.call(peerUserId, video) ?: false
    /** Calls a group — everyone in it rings — or joins the call that is running in it. False as for [call]. */
    suspend fun callGroup(groupId: String, video: Boolean): Boolean = engine?.callGroup(groupId, video) ?: false
    /** Joins the call that is running in a group, and only that: false if it is over (nobody is made to ring). */
    suspend fun joinGroup(groupId: String, video: Boolean): Boolean = engine?.joinGroup(groupId, video) ?: false
    fun accept() { container.scope.launch { engine?.accept() } }
    fun decline() { container.scope.launch { engine?.decline() } }
    fun hangUp() { container.scope.launch { engine?.hangUp() } }
    fun setCamera(on: Boolean) { container.scope.launch { engine?.setCamera(on) } }
    fun dismiss() { engine?.clear() }

    private fun react(before: CallState?, s: CallState?) {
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
                audio.ring()
                // With the app open the call screen comes up by itself; otherwise Android shows it (over the lock
                // screen, or as a banner on top of whatever is on screen).
                if (ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) CallActivity.show(app)
                notifier.incoming(s)
            }
            CallPhase.CALLING -> {
                audio.begin(s.camera)
                // A group's call has nobody who says "it rings here": the tone starts with the call.
                if (s.groupId != null && entered) audio.ringback()
                if (entered) CallService.start(app)
            }
            CallPhase.RINGING_THERE -> { audio.begin(s.camera); if (before?.phase != CallPhase.RINGING_THERE) audio.ringback(); if (entered) CallService.start(app) }
            CallPhase.CONNECTING, CallPhase.ACTIVE -> {
                audio.stopRinging(); audio.stopTone()
                notifier.cancelIncoming()
                audio.begin(s.camera)
                if (entered) CallService.start(app)
            }
            CallPhase.ENDED -> Unit
        }
        // A camera that goes on moves the sound to the loudspeaker: nobody holds a video call to the ear.
        if (s.camera && before?.callId == s.callId && !before.camera) audio.setSpeaker(true)
    }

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
        audio.stopRinging(); audio.stopTone(); audio.end()
        notifier.cancelIncoming()
    }

    private companion object { const val KEY_RELAY = "always_relay"; const val KEY_CALLS_SEEN = "calls_seen_at" }
}
