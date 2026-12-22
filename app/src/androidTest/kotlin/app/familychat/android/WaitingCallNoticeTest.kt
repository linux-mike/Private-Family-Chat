package app.familychat.android

import android.Manifest
import android.app.NotificationManager
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import app.familychat.core.call.CallPhase
import app.familychat.core.call.CallState
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.UUID

/**
 * Someone calls while this phone is in a call and the call screen is not in front: Android shows who it is, with the
 * two things to do about it — and without taking the screen, which belongs to whatever the person is doing.
 */
class WaitingCallNoticeTest {
    @Test fun aCallThatWaitsIsShownByAndroidWithItsTwoButtonsAndTakesNoScreen() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<FamilyChatApp>()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        if (android.os.Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.grantRuntimePermission(app.packageName, Manifest.permission.POST_NOTIFICATIONS)
        val container = app.container
        container.ready.await()
        val calls = container.calls
        assumeTrue("a call is going on", calls.state.value == null && calls.waiting.value == null)
        val notifications = app.getSystemService(NotificationManager::class.java)
        fun shown() = notifications.activeNotifications.firstOrNull { it.notification.channelId == "calls_incoming" }

        val waiting = CallState(UUID.randomUUID().toString(), UUID.randomUUID().toString(), outgoing = false, video = false, phase = CallPhase.RINGING_HERE, startedAt = System.currentTimeMillis())
        calls.waiting.value = waiting
        try {
            calls.notifier.incoming(waiting, waiting = true)
            val n = withTimeoutOrNull(5_000) { var x = shown(); while (x == null) { delay(100); x = shown() }; x }
            assertNotNull("Android was not asked to show the waiting call", n)
            assertEquals(listOf("Decline", "End & accept"), n!!.notification.actions.orEmpty().map { it.title.toString() })
            assertNull("a waiting call must not take the screen", n.notification.fullScreenIntent)
        } finally {
            calls.waiting.value = null
            calls.notifier.cancelIncoming()
        }
        // One that waits no longer is not shown, however late the request to show it comes.
        calls.notifier.incoming(waiting, waiting = true)
        delay(700)
        assertNull(shown())
    }
}
