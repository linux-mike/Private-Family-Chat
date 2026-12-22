package app.familychat.android

import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import androidx.core.content.ContextCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import app.familychat.android.call.CallActivity
import app.familychat.android.call.CallNotifier
import app.familychat.android.call.CallService
import app.familychat.android.call.RtcMedia
import app.familychat.protocol.TurnServers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/** Things around a call that went wrong in review: each of these was a way to leak, redial, crash or get stuck. */
class CallHardeningTest {
    private val app get() = ApplicationProvider.getApplicationContext<FamilyChatApp>()
    private fun grant(vararg permissions: String) = permissions.forEach {
        InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(app.packageName, it)
    }

    /** "Protect IP address in calls" must never quietly turn into an ordinary call that shows the address. */
    @Test fun relayOnlyWithoutARelayMakesNoCall() = runBlocking {
        grant(android.Manifest.permission.RECORD_AUDIO)
        val media = RtcMedia(app, { null }, { true })
        val callId = UUID.randomUUID().toString()
        val offer = runCatching { media.createOffer(callId, "peer", video = false) }
        media.close(callId)
        assertTrue("a call was set up without the relay: ${offer.getOrNull()?.take(60)}", offer.isFailure)
        val answer = runCatching { media.acceptOffer(callId, "peer", "v=0", video = false) }
        media.close(callId)
        assertTrue("a call was answered without the relay", answer.isFailure)
    }

    /** Setting up a call waits for the relay pass; it is asked for once, not before every call. */
    @Test fun theRelayPassIsFetchedOnceForCallsCloseTogether() = runBlocking {
        grant(android.Manifest.permission.RECORD_AUDIO)
        val asked = AtomicInteger()
        val media = RtcMedia(app, { asked.incrementAndGet(); TurnServers(listOf("turn:192.0.2.1:3479?transport=udp"), "name", "pass", 21_600) }, { false })
        repeat(2) {
            val callId = UUID.randomUUID().toString()
            media.createOffer(callId, "peer", video = false)
            media.close(callId)
            Thread.sleep(600)
        }
        assertEquals(1, asked.get())
    }

    /** Android keeps the finished call's card in Recents and reopens it with the old request. That must not dial. */
    @Test fun reopeningTheCallScreenFromRecentsDoesNotCallAgain() {
        fun request() = CallActivity.intent(app).setAction(CallActivity.ACTION_CALL).putExtra(CallActivity.EXTRA_PEER, "someone")
        assertTrue(CallActivity.startsCall(request(), restored = false))
        assertFalse(CallActivity.startsCall(request(), restored = true))
        assertFalse(CallActivity.startsCall(request().addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY), restored = false))
        assertFalse(CallActivity.startsCall(CallActivity.intent(app), restored = false))
    }

    /** The same for "accept": since a call can wait behind a running one, an answer nobody gave would end that one. */
    @Test fun anAnswerReplayedFromTheListOfRecentAppsIsNoAnswer() {
        fun answer() = CallActivity.intent(app).setAction(CallActivity.ACTION_ACCEPT)
        assertTrue(CallActivity.answersCall(answer(), restored = false))
        assertFalse(CallActivity.answersCall(answer(), restored = true))
        assertFalse(CallActivity.answersCall(answer().addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY), restored = false))
        assertFalse(CallActivity.answersCall(CallActivity.intent(app), restored = false))
    }

    /** The app was killed while a call rang or ran: its notification stays, and its buttons do nothing any more. */
    @Test fun aCallNotificationLeftBehindByAnAppThatDiedIsCleared() {
        if (android.os.Build.VERSION.SDK_INT >= 33) grant(android.Manifest.permission.POST_NOTIFICATIONS)
        val nm = app.getSystemService(NotificationManager::class.java)
        // By their numbers: Android may add a summary of its own when an app shows several at once.
        fun callNotifications() = nm.activeNotifications.count { it.id == 2 || it.id == 3 }
        assumeTrue("a call is going on", app.container.calls.state.value == null)
        for ((id, channel) in listOf(2 to "calls_incoming", 3 to "calls_ongoing"))
            nm.notify(id, Notification.Builder(app, channel).setSmallIcon(R.drawable.ic_stat_chat).setContentTitle("left behind").setOngoing(true).build())
        Thread.sleep(500)
        assertEquals(2, callNotifications())
        CallNotifier(app, app.container)   // what happens when the app starts
        Thread.sleep(500)
        assertEquals(0, callNotifications())
    }

    /** A call can be over before Android has started the service for it (the other phone is busy, no connection). */
    @Test fun theCallServiceSurvivesBeingStartedWhenTheCallIsAlreadyOver() {
        grant(android.Manifest.permission.RECORD_AUDIO)
        assumeTrue("a call is going on", app.container.calls.state.value == null)
        try { ContextCompat.startForegroundService(app, Intent(app, CallService::class.java)) }
        catch (e: RuntimeException) { assumeTrue("Android does not let a test start it from here: $e", false) }
        Thread.sleep(8000)   // Android takes the whole app down for a call service that ends without having shown itself
        @Suppress("DEPRECATION")
        val running = app.getSystemService(ActivityManager::class.java).getRunningServices(100).any { it.service.className == CallService::class.java.name }
        assertFalse("the call service is still running with no call", running)
    }
}
