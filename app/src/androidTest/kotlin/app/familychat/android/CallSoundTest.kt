package app.familychat.android

import android.media.AudioManager
import androidx.test.core.app.ApplicationProvider
import app.familychat.android.call.Calls
import app.familychat.core.call.CallEngine
import app.familychat.core.call.CallMedia
import app.familychat.core.call.CallPhase
import app.familychat.core.call.MediaEvent
import app.familychat.protocol.CallSignal
import app.familychat.protocol.CallLink
import app.familychat.core.call.RoomEntry
import app.familychat.protocol.RoomPresence
import app.familychat.protocol.Content
import app.familychat.protocol.HangupReason
import app.familychat.protocol.IceCandidateWire
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.UUID

/**
 * What the phone's sound is set to around a call, with the real glue between the call logic and Android and a call
 * logic that talks to nobody: the signals are fed in here, and what it sends goes nowhere.
 */
class CallSoundTest {
    /** Connects the moment a call is answered, to nobody. */
    private class NoMedia : CallMedia {
        private val _events = MutableSharedFlow<MediaEvent>(extraBufferCapacity = 16)
        override val events: SharedFlow<MediaEvent> = _events
        override suspend fun createOffer(callId: String, peerUserId: String, video: Boolean) = "offer"
        override suspend fun acceptOffer(callId: String, peerUserId: String, sdp: String, video: Boolean): String { _events.tryEmit(MediaEvent.Connected(callId, peerUserId)); return "answer" }
        override suspend fun acceptAnswer(callId: String, peerUserId: String, sdp: String) {}
        override fun addCandidates(callId: String, peerUserId: String, candidates: List<IceCandidateWire>) {}
        override fun setCamera(callId: String, on: Boolean) {}
        override fun close(callId: String) {}
    }

    /** Alone in the call of a link, with the real glue: [then] runs while this phone waits there. */
    private fun waitingAloneInARoom(then: suspend (calls: Calls, engine: CallEngine, until: suspend (String, () -> Boolean) -> Unit) -> Unit) = runBlocking {
        val app = ApplicationProvider.getApplicationContext<FamilyChatApp>()
        app.container.ready.await()
        assumeTrue("a call is going on", app.container.calls.state.value == null)
        val sound = app.getSystemService(AudioManager::class.java)
        assumeTrue("the phone's sound is in use", sound.mode == AudioManager.MODE_NORMAL)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val engine = CallEngine("me", send = { _, _ -> true }, media = NoMedia(), record = {}, scope = scope,
            enterRoom = { _, callId, _ -> RoomPresence(callId, emptyList()) })
        val calls = Calls(app, app.container)
        calls.attach(engine)
        val until: suspend (String, () -> Boolean) -> Unit = { what, check -> assertNotNull(what, withTimeoutOrNull(5_000) { while (!check()) delay(50); true }) }
        try {
            assertEquals(RoomEntry.IN, calls.joinRoom(CallLink.new(video = false), camera = false))
            until("it waits in the room") { calls.state.value?.let { it.room && it.phase == CallPhase.CALLING } == true }
            then(calls, engine, until)
        } finally {
            runCatching { engine.decline(); engine.hangUp() }
            withTimeoutOrNull(3_000) { calls.state.first { it == null || it.over } }
            calls.detach()
            delay(300)
            scope.cancel()
        }
        until("nothing is left of it") { sound.mode == AudioManager.MODE_NORMAL && !calls.awake.held }
    }

    @Test fun whoWaitsAloneInTheCallOfALinkHearsACallThatComesIn() = waitingAloneInARoom { calls, engine, until ->
        val now = System.currentTimeMillis()
        val callId = UUID.randomUUID().toString()
        engine.onSignal(UUID.randomUUID().toString(), Content.Call(id = UUID.randomUUID().toString(), callId = callId, signal = CallSignal.OFFER, sdp = "offer", sentAt = now), now, backlog = false)
        until("the call waits") { calls.waiting.value?.callId == callId }
        until("and is heard") { calls.audio.knocking }
        assertEquals(CallPhase.CALLING, calls.state.value?.phase)
    }

    @Test fun thePhoneStaysAwakeWhileItWaitsAloneInTheCallOfALinkAndNoLonger() = waitingAloneInARoom { calls, engine, until ->
        until("it is kept awake") { calls.awake.held }
        engine.hangUp()
        until("the call is over") { calls.state.value.let { it == null || it.over } }
        until("and it may sleep again") { !calls.awake.held }
    }

    @Test fun aCallThatWaitedRingsLikeAnyOtherOnceTheRunningOneIsOver() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<FamilyChatApp>()
        app.container.ready.await()
        assumeTrue("a call is going on", app.container.calls.state.value == null)
        val sound = app.getSystemService(AudioManager::class.java)
        assumeTrue("the phone's sound is in use", sound.mode == AudioManager.MODE_NORMAL)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val engine = CallEngine("me", send = { _, _ -> true }, media = NoMedia(), record = {}, scope = scope)
        val calls = Calls(app, app.container)
        calls.attach(engine)
        fun call(from: String, callId: String, signal: CallSignal, reason: HangupReason? = null) = runBlocking {
            val now = System.currentTimeMillis()
            engine.onSignal(from, Content.Call(id = UUID.randomUUID().toString(), callId = callId, signal = signal, sdp = if (signal == CallSignal.OFFER) "offer" else null, reason = reason, sentAt = now), now, backlog = false)
        }
        suspend fun until(what: String, check: () -> Boolean) = assertNotNull(what, withTimeoutOrNull(5_000) { while (!check()) delay(50); true })
        val first = UUID.randomUUID().toString(); val second = UUID.randomUUID().toString()
        val anna = UUID.randomUUID().toString(); val ben = UUID.randomUUID().toString()
        try {
            call(anna, first, CallSignal.OFFER)
            until("the first call rings") { calls.state.value?.let { it.callId == first && it.phase == CallPhase.RINGING_HERE } == true }
            calls.accept()
            until("the first call is on") { calls.state.value?.phase == CallPhase.ACTIVE }
            until("the sound is the call's") { sound.mode == AudioManager.MODE_IN_COMMUNICATION }

            call(ben, second, CallSignal.OFFER)
            until("the second call waits") { calls.waiting.value?.callId == second }
            assertEquals(CallPhase.ACTIVE, calls.state.value?.phase)

            call(anna, first, CallSignal.HANGUP, HangupReason.ENDED)
            until("the second call rings now") { calls.state.value?.let { it.callId == second && it.phase == CallPhase.RINGING_HERE } == true }
            // A ringtone played while the phone's sound is still set for talking comes out of the earpiece, quietly.
            until("the sound was given back before it rings") { sound.mode == AudioManager.MODE_NORMAL }
            assertEquals(null, calls.audio.route.value)
        } finally {
            runCatching { engine.decline(); engine.hangUp() }
            withTimeoutOrNull(3_000) { calls.state.first { it == null || it.over } }
            calls.detach()
            delay(300)
            scope.cancel()
        }
        until("nothing is left of it") { sound.mode == AudioManager.MODE_NORMAL }
    }
}
