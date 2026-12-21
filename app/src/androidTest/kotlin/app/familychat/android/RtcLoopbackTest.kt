package app.familychat.android

import android.Manifest
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import app.familychat.android.call.RtcMedia
import app.familychat.core.call.MediaEvent
import app.familychat.protocol.IceCandidateWire
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The real thing, end to end: two WebRTC ends on this device find each other through the live call relay and
 * nothing else ("always relay" on both sides), with a pass from the live server. Needs this device to be a member
 * (it is skipped otherwise) and the internet.
 */
class RtcLoopbackTest {
    @Test fun twoEndsReachEachOtherThroughTheRelayOnly() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<FamilyChatApp>()
        InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(app.packageName, Manifest.permission.RECORD_AUDIO)
        val container = app.container
        container.ready.await()
        val member = withTimeoutOrNull(5_000) { container.session.first { it is Session.Active } }
        assumeTrue("this device is not a member of a Family Chat server", member != null)
        val turn = withTimeoutOrNull(15_000) { runCatching { container.api.turn() }.getOrNull() }
        assumeTrue("the server could not be reached", turn != null)
        assertTrue("the server names no relay", turn!!.urls.isNotEmpty())

        val callId = UUID.randomUUID().toString()
        val a = RtcMedia(app, { turn }, { true })
        val b = RtcMedia(app, { turn }, { true })
        val sent = CopyOnWriteArrayList<IceCandidateWire>()
        val aConnected = CompletableDeferred<Unit>(); val bConnected = CompletableDeferred<Unit>()
        val pumps = listOf(
            launch { a.events.collect { e -> when (e) {
                is MediaEvent.LocalCandidates -> { sent += e.candidates; b.addCandidates(callId, "a", e.candidates) }
                is MediaEvent.Connected -> aConnected.complete(Unit)
                is MediaEvent.Failed -> aConnected.completeExceptionally(AssertionError("the caller's side failed"))
            } } },
            launch { b.events.collect { e -> when (e) {
                is MediaEvent.LocalCandidates -> { sent += e.candidates; a.addCandidates(callId, "b", e.candidates) }
                is MediaEvent.Connected -> bConnected.complete(Unit)
                is MediaEvent.Failed -> bConnected.completeExceptionally(AssertionError("the callee's side failed"))
            } } },
        )
        try {
            val offer = a.createOffer(callId, "b", video = false)
            assertTrue("the offer carries the key fingerprint the encryption rests on", "a=fingerprint:sha-256" in offer)
            assertTrue("sound and picture are both arranged from the start", "m=audio" in offer && "m=video" in offer)
            val answer = b.acceptOffer(callId, "a", offer, video = false)
            a.acceptAnswer(callId, "b", answer)
            val both = withTimeoutOrNull(40_000) { aConnected.await(); bConnected.await() }
            assertTrue("the two ends did not connect; caller ${aConnected.isCompleted}, callee ${bConnected.isCompleted}, offered: ${sent.map { it.sdp }}", both != null)
            assertTrue("something was offered as a way to reach each end", sent.isNotEmpty())
            assertTrue("only the relay was offered: ${sent.map { it.sdp }}", sent.all { " typ relay " in it.sdp + " " })
        } finally {
            pumps.forEach { it.cancel() }
            a.close(callId); b.close(callId)
        }
    }

    /**
     * The other phone is gone in the middle of a call (its app was killed, its battery died) and never says so.
     * The call must not sit at "Reconnecting…" with an open microphone for ever: this end gives it up.
     */
    @Test fun aCallWhoseOtherEndVanishesIsGivenUp() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<FamilyChatApp>()
        InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(app.packageName, Manifest.permission.RECORD_AUDIO)
        val container = app.container
        container.ready.await()
        assumeTrue("this device is not a member of a Family Chat server", withTimeoutOrNull(5_000) { container.session.first { it is Session.Active } } != null)
        val turn = withTimeoutOrNull(15_000) { runCatching { container.api.turn() }.getOrNull() }
        assumeTrue("the server could not be reached", turn != null && turn.urls.isNotEmpty())

        val callId = UUID.randomUUID().toString()
        val a = RtcMedia(app, { turn }, { true })
        val b = RtcMedia(app, { turn }, { true })
        val aConnected = CompletableDeferred<Unit>(); val aFailed = CompletableDeferred<Unit>()
        val cut = java.util.concurrent.atomic.AtomicBoolean(false)
        val pumps = listOf(
            launch { a.events.collect { e -> when (e) {
                is MediaEvent.LocalCandidates -> if (!cut.get()) b.addCandidates(callId, "a", e.candidates)
                is MediaEvent.Connected -> aConnected.complete(Unit)
                is MediaEvent.Failed -> aFailed.complete(Unit)
            } } },
            launch { b.events.collect { e -> if (e is MediaEvent.LocalCandidates && !cut.get()) a.addCandidates(callId, "b", e.candidates) } },
        )
        try {
            val offer = a.createOffer(callId, "b", video = false)
            a.acceptAnswer(callId, "b", b.acceptOffer(callId, "a", offer, video = false))
            assertTrue("the two ends did not connect", withTimeoutOrNull(40_000) { aConnected.await() } != null)
            cut.set(true)
            b.close(callId)   // gone, and no hang-up reaches the end that stays
            assertTrue("the end that stayed never gave the call up", withTimeoutOrNull(75_000) { aFailed.await() } != null)
        } finally {
            pumps.forEach { it.cancel() }
            a.close(callId); b.close(callId)
        }
    }
}
