package app.familychat.android

import android.app.Notification
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import app.familychat.android.call.CallNotifier
import app.familychat.android.call.Calls
import app.familychat.android.call.RouteKind
import app.familychat.core.call.CallEngine
import app.familychat.core.call.CallMedia
import app.familychat.core.call.CallPhase
import app.familychat.core.call.CallState
import app.familychat.core.call.MediaEvent
import app.familychat.protocol.CallSignal
import app.familychat.protocol.Content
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

/** Showing the screen, between the call logic and Android: the pass, the call service, and Android ending it by itself. */
class ScreenShareGlueTest {
    private class ScreenMedia : CallMedia {
        private val _events = MutableSharedFlow<MediaEvent>(extraBufferCapacity = 16)
        override val events: SharedFlow<MediaEvent> = _events
        val screens = CopyOnWriteArrayList<Boolean>()
        override suspend fun createOffer(callId: String, peerUserId: String, video: Boolean) = "offer"
        override suspend fun acceptOffer(callId: String, peerUserId: String, sdp: String, video: Boolean): String { _events.tryEmit(MediaEvent.Connected(callId, peerUserId)); return "answer" }
        override suspend fun acceptAnswer(callId: String, peerUserId: String, sdp: String) {}
        override fun addCandidates(callId: String, peerUserId: String, candidates: List<IceCandidateWire>) {}
        override fun setCamera(callId: String, on: Boolean) {}
        override suspend fun setScreen(callId: String, on: Boolean): Boolean { screens += on; return true }
        override fun close(callId: String) {}
    }

    /** In a call with someone, with the real glue: [then] runs while the call does. */
    private fun talking(then: suspend (calls: Calls, media: ScreenMedia, sent: List<Content.Call>, until: suspend (String, () -> Boolean) -> Unit) -> Unit) = runBlocking {
        val app = ApplicationProvider.getApplicationContext<FamilyChatApp>()
        app.container.ready.await()
        assumeTrue("a call is going on", app.container.calls.state.value == null)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val media = ScreenMedia()
        val sent = CopyOnWriteArrayList<Content.Call>()
        val engine = CallEngine("me", send = { _, s -> sent += s; true }, media = media, record = {}, scope = scope)
        val calls = Calls(app, app.container)
        this@ScreenShareGlueTest.engine = engine
        calls.attach(engine)
        val until: suspend (String, () -> Boolean) -> Unit = { what, check -> assertNotNull(what, withTimeoutOrNull(5_000) { while (!check()) delay(50); true }) }
        try {
            val now = System.currentTimeMillis()
            callId = UUID.randomUUID().toString()
            engine.onSignal(UUID.randomUUID().toString().also { peer = it }, Content.Call(id = UUID.randomUUID().toString(), callId = callId, signal = CallSignal.OFFER, sdp = "offer", sentAt = now), now, backlog = false)
            until("it rings") { calls.state.value?.phase == CallPhase.RINGING_HERE }
            engine.accept()
            until("the call runs") { calls.state.value?.phase == CallPhase.ACTIVE }
            then(calls, media, sent, until)
        } finally {
            runCatching { engine.hangUp() }
            withTimeoutOrNull(3_000) { calls.state.first { it == null || it.over } }
            calls.detach()
            delay(300)
            scope.cancel()
        }
    }
    private var peer = ""
    private var callId = ""
    private lateinit var engine: CallEngine

    @Test fun whoShowsTheirScreenHearsTheOtherOnTheLoudspeakerNotAtTheEar() = talking { calls, _, _, until ->
        until("the call's sound is set up") { calls.audio.route.value != null }
        assertFalse("a voice call is held to the ear", calls.audio.loud)
        calls.screenService = { true }
        assertTrue(calls.shareScreen(Intent()))
        until("the sound is wanted on the loudspeaker") { calls.audio.loud }
        if (calls.audio.routes.value.any { it.kind == RouteKind.SPEAKER } && calls.audio.routes.value.none { it.kind == RouteKind.WIRED || it.kind == RouteKind.BLUETOOTH })
            until("and is there: ${calls.audio.route.value?.kind}") { calls.audio.route.value?.kind == RouteKind.SPEAKER }
    }

    @Test fun whoIsShownAScreenHearsTheOtherOnTheLoudspeakerToo() = talking { calls, _, _, until ->
        until("the call's sound is set up") { calls.audio.route.value != null }
        assertFalse("a voice call is held to the ear", calls.audio.loud)
        val now = System.currentTimeMillis()
        engine.onSignal(peer, Content.Call(id = UUID.randomUUID().toString(), callId = callId, signal = CallSignal.MEDIA, video = true, screen = true, sentAt = now), now, backlog = false)
        until("the call knows of the screen") { calls.state.value?.peerScreen == true }
        until("the sound is wanted on the loudspeaker") { calls.audio.loud }
    }

    @Test fun withThePassAndTheCallServiceSayingSoTheScreenIsShownAndTheOtherPhoneIsTold() = talking { calls, media, sent, until ->
        val asked = CopyOnWriteArrayList<String>()
        calls.screenService = { asked += "service"; true }
        assertTrue(calls.shareScreen(Intent()))
        until("the call shows the screen") { calls.state.value?.screen == true }
        assertEquals(listOf("service"), asked.toList())
        assertEquals(listOf(true), media.screens.toList())
        assertTrue("the other phone is told that the picture is a screen", sent.any { it.signal == CallSignal.MEDIA && it.video && it.screen })
        calls.stopScreen()
        until("and no longer") { calls.state.value?.screen == false }
        assertEquals(listOf(true, false), media.screens.toList())
        assertTrue(sent.last().let { it.signal == CallSignal.MEDIA && !it.screen })
    }

    @Test fun ifAndroidDoesNotLetTheCallServiceSaySoNothingIsShown() = talking { calls, media, sent, _ ->
        calls.screenService = { false }
        assertFalse(calls.shareScreen(Intent()))
        delay(300)
        assertEquals(false, calls.state.value?.screen)
        assertTrue(media.screens.isEmpty())
        assertTrue(sent.none { it.screen })
    }

    @Test fun whenAndroidEndsTheShowingByItselfTheCallAndTheOtherPhoneFollow() = talking { calls, media, sent, until ->
        calls.screenService = { true }
        assertTrue(calls.shareScreen(Intent()))
        until("the call shows the screen") { calls.state.value?.screen == true }
        assertNotNull("the sound-and-picture side can say that Android stopped it", calls.media.onScreenEnded)
        calls.media.onScreenEnded?.invoke()
        until("the call knows") { calls.state.value?.screen == false }
        until("and the other phone is told") { sent.last().let { it.signal == CallSignal.MEDIA && !it.screen } }
        assertEquals(CallPhase.ACTIVE, calls.state.value?.phase)
    }

    @Test fun theCallServiceNamesTheShowingOnlyWhileThereIsOne() = talking { calls, _, _, until ->
        assertFalse(calls.showsScreen)
        var during: Boolean? = null
        calls.screenService = { during = calls.showsScreen; true }
        assertTrue(calls.shareScreen(Intent()))
        assertEquals("while the pass is fresh, the service is to say so", true, during)
        until("the call shows the screen") { calls.state.value?.screen == true }
        assertTrue(calls.showsScreen)
        calls.stopScreen()
        until("no longer") { calls.state.value?.screen == false }
        assertFalse(calls.showsScreen)
    }

    @Test fun theNoticeOfTheCallSaysThatTheScreenIsShownAndOffersToStop() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<FamilyChatApp>()
        app.container.ready.await()
        val notifier = CallNotifier(app, app.container)
        val s = CallState("call-1", "anna", outgoing = true, video = false, phase = CallPhase.ACTIVE, startedAt = 1000, connectedAt = 2000)
        val plain = notifier.ongoing(s)
        assertTrue(plain.actions.orEmpty().none { it.title.toString() == "Stop sharing" })
        val sharing = notifier.ongoing(s.copy(screen = true))
        assertEquals("Sharing your screen", sharing.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        assertTrue("it can be stopped from the notice: ${sharing.actions.orEmpty().map { it.title }}", sharing.actions.orEmpty().any { it.title.toString() == "Stop sharing" })
    }
}
