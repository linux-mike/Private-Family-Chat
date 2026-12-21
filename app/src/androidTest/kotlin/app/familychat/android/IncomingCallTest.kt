package app.familychat.android

import android.Manifest
import android.app.NotificationManager
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import app.familychat.android.call.RtcMedia
import app.familychat.core.call.CallPhase
import app.familychat.protocol.CallSignal
import app.familychat.protocol.Content
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.UUID

/**
 * A call comes in: the phone rings and Android shows the call (the notification that carries Accept and Decline, and
 * opens over the lock screen). Declining ends all of it. The offer is a real one, made by a second WebRTC end here.
 * Needs this device to be a member with at least one contact (it is skipped otherwise).
 *
 * Run with `-e holdSeconds 30` to leave it ringing that long before it is declined, to look at it.
 */
class IncomingCallTest {
    @Test fun aCallThatComesInRingsAndIsShownUntilItIsDeclined() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<FamilyChatApp>()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        if (android.os.Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.grantRuntimePermission(app.packageName, Manifest.permission.POST_NOTIFICATIONS)
        instrumentation.uiAutomation.grantRuntimePermission(app.packageName, Manifest.permission.RECORD_AUDIO)
        val container = app.container
        container.ready.await()
        assumeTrue("this device is not a member of a Family Chat server", withTimeoutOrNull(5_000) { container.session.first { it is Session.Active } } != null)
        val calls = container.calls
        val signals = withTimeoutOrNull(10_000) { while (calls.signals == null) delay(100); calls.signals }
        assumeTrue("the app's call engine did not start", signals != null)
        val caller = container.contacts.byId().first().values.firstOrNull { !it.removed }
        assumeTrue("this device knows nobody who could call", caller != null)
        assumeTrue("a call is going on already", calls.state.value == null)

        val notifications = app.getSystemService(NotificationManager::class.java)
        fun shown() = notifications.activeNotifications.any { it.notification.channelId == "calls_incoming" }
        val callId = UUID.randomUUID().toString()
        val far = RtcMedia(app, { null }, { false })
        try {
            val offer = far.createOffer(callId, "here", video = false)
            signals!!.onSignal(caller!!.userId, Content.Call(id = UUID.randomUUID().toString(), callId = callId, signal = CallSignal.OFFER, sdp = offer, sentAt = System.currentTimeMillis()),
                System.currentTimeMillis(), backlog = false)

            val ringing = withTimeoutOrNull(5_000) { calls.state.first { it?.callId == callId && it.phase == CallPhase.RINGING_HERE } }
            assertNotNull("the call did not ring", ringing)
            assertEquals(caller.userId, ringing!!.peerUserId)
            assertTrue("Android was not asked to show the call", withTimeoutOrNull(5_000) { while (!shown()) delay(100); true } == true)

            val hold = InstrumentationRegistry.getArguments().getString("holdSeconds")?.toLongOrNull() ?: 0
            withTimeoutOrNull(hold * 1000) { calls.state.first { it?.callId != callId || it.phase != CallPhase.RINGING_HERE } }

            if (calls.state.value?.phase == CallPhase.RINGING_HERE) calls.decline()
            assertNotNull("the call did not end", withTimeoutOrNull(40_000) { calls.state.first { it == null || it.callId != callId || it.over } })
            assertTrue("the call is still shown after it ended", withTimeoutOrNull(5_000) { while (shown()) delay(100); true } == true)
        } finally {
            far.close(callId)
            if (calls.state.value?.callId == callId) { calls.hangUp(); delay(500); calls.dismiss() }
        }
    }

    /**
     * Someone who has switched the app's notifications off gets no banner to tap. The phone rings, they open the
     * app — and that has to show the call, not the chat list. (It is also the way back to a call that is running.)
     */
    @Test fun openingTheAppWhileACallRingsShowsTheCall() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<FamilyChatApp>()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.uiAutomation.grantRuntimePermission(app.packageName, Manifest.permission.RECORD_AUDIO)
        val container = app.container
        container.ready.await()
        assumeTrue("this device is not a member of a Family Chat server", withTimeoutOrNull(5_000) { container.session.first { it is Session.Active } } != null)
        val calls = container.calls
        val signals = withTimeoutOrNull(10_000) { while (calls.signals == null) delay(100); calls.signals }
        assumeTrue("the app's call engine did not start", signals != null)
        val caller = container.contacts.byId().first().values.firstOrNull { !it.removed }
        assumeTrue("this device knows nobody who could call", caller != null)
        assumeTrue("a call is going on already", calls.state.value == null)

        val callId = UUID.randomUUID().toString()
        val far = RtcMedia(app, { null }, { false })
        var opened: android.app.Activity? = null
        fun inFront(): List<String> {
            var names = emptyList<String>()
            instrumentation.runOnMainSync {
                names = androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
                    .getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED).map { it.javaClass.simpleName }
            }
            return names
        }
        try {
            val offer = far.createOffer(callId, "here", video = false)
            signals!!.onSignal(caller!!.userId, Content.Call(id = UUID.randomUUID().toString(), callId = callId, signal = CallSignal.OFFER, sdp = offer, sentAt = System.currentTimeMillis()),
                System.currentTimeMillis(), backlog = false)
            assertNotNull("the call did not ring", withTimeoutOrNull(5_000) { calls.state.first { it?.callId == callId && it.phase == CallPhase.RINGING_HERE } })

            opened = instrumentation.startActivitySync(android.content.Intent(app, MainActivity::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
            val shown = withTimeoutOrNull(8_000) { while ("CallActivity" !in inFront()) delay(200); true }
            assertTrue("opening the app showed ${inFront()}, not the call", shown == true)
        } finally {
            far.close(callId)
            if (calls.state.value?.callId == callId) { calls.decline(); delay(800); calls.dismiss() }
            instrumentation.runOnMainSync {
                androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance().let { r ->
                    androidx.test.runner.lifecycle.Stage.values().flatMap { r.getActivitiesInStage(it) }.forEach { it.finish() }
                }
                opened?.finish()
            }
        }
    }
}
