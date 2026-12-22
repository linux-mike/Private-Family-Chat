package app.familychat.android

import android.app.NotificationManager
import androidx.core.app.NotificationCompat
import androidx.test.platform.app.InstrumentationRegistry
import app.familychat.android.media.VoiceNotice
import app.familychat.android.media.VoicePlayer
import org.junit.After
import org.junit.Before
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A voice message that plays on while the app is not on the screen can be paused and stopped from a notification. */
class VoiceNoticeTest {
    private val nm = ctx().getSystemService(NotificationManager::class.java)
    private val notice = VoiceNotice(ctx())
    private val track = VoicePlayer.Track("bob-id", "m1", "Gisele")
    private fun now(playing: Boolean, track: VoicePlayer.Track? = this.track) = VoicePlayer.Now("/x.m4a", playing, 0, 9000, 1f, track)
    private fun posted() = nm.activeNotifications.firstOrNull { it.id == VoiceNotice.NOTIFICATION_ID }?.notification
    private fun waitFor(what: String, done: () -> Boolean) {
        val end = System.currentTimeMillis() + 5000
        while (!done()) { assertTrue(System.currentTimeMillis() < end, "waited in vain: $what"); Thread.sleep(50) }
    }

    @Before fun allow() {
        InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(ctx().packageName, android.Manifest.permission.POST_NOTIFICATIONS)
    }
    @After fun tidy() { nm.cancel(VoiceNotice.NOTIFICATION_ID) }

    @Test fun whilePlayingOutsideTheAppItSaysWhoIsSpeakingAndOffersPauseAndStop() {
        notice.update(now(playing = true), appOpen = false)
        waitFor("the notification") { posted() != null }
        val n = posted()!!
        assertEquals("Gisele", n.extras.getCharSequence(NotificationCompat.EXTRA_TITLE).toString())
        assertEquals("Voice message", n.extras.getCharSequence(NotificationCompat.EXTRA_TEXT).toString())
        assertEquals(listOf("Pause", "Stop playing"), n.actions.map { it.title.toString() })
        assertNotNull(n.contentIntent, "a tap leads to the chat")
        // Paused, it offers to go on.
        notice.update(now(playing = false), appOpen = false)
        waitFor("the play button") { posted()?.actions?.firstOrNull()?.title?.toString() == "Play" }
    }

    @Test fun itIsNotShownWhileTheAppIsOnTheScreenAndGoesAwayWhenPlaybackEnds() {
        notice.update(now(playing = true), appOpen = true)
        Thread.sleep(300); assertNull(posted())
        notice.update(now(playing = true), appOpen = false)
        waitFor("the notification") { posted() != null }
        notice.update(now(playing = true), appOpen = true)
        waitFor("its end when the app is opened") { posted() == null }
        notice.update(now(playing = true), appOpen = false)
        waitFor("the notification") { posted() != null }
        notice.update(null, appOpen = false)
        waitFor("its end when playback ends") { posted() == null }
    }

    @Test fun aRecordingListenedToBeforeSendingGetsNone() {
        notice.update(now(playing = true, track = null), appOpen = false)
        Thread.sleep(300); assertNull(posted())
    }
}
