package app.familychat.android

import android.app.NotificationManager
import android.content.Context
import app.familychat.android.update.UpdateNotice
import app.familychat.android.update.UpdateState
import app.familychat.android.update.showUpdateNotification
import app.familychat.protocol.AppRelease
import org.junit.After
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A newer version is announced with a notification — once, and only to someone who is not looking at the app. */
class UpdateNoticeTest {
    private val prefs = ctx().getSharedPreferences("update-notice-test", Context.MODE_PRIVATE).also { it.edit().clear().commit() }
    private val shown = ArrayList<String>()
    private var hidden = 0
    private val notice = UpdateNotice(prefs, show = { shown += it.versionName }, hide = { hidden++ })
    private val v8 = AppRelease(8, "0.6.1", "00", 1)
    private val v9 = AppRelease(9, "0.6.2", "00", 1)

    @After fun tearDown() {
        prefs.edit().clear().commit()
        ctx().getSystemService(NotificationManager::class.java).cancel(UpdateNotice.NOTIFICATION_ID)
    }

    @Test fun aNewerVersionIsAnnouncedOnce() {
        notice.onState(UpdateState.Available(v8), appOpen = false)
        notice.onState(UpdateState.Available(v8), appOpen = false)
        notice.onState(UpdateState.Ready(v8), appOpen = false)
        assertEquals(listOf("0.6.1"), shown)
    }

    @Test fun itIsRememberedAcrossRestartsOfTheApp() {
        notice.onState(UpdateState.Available(v8), appOpen = false)
        UpdateNotice(prefs, show = { shown += it.versionName }, hide = {}).onState(UpdateState.Available(v8), appOpen = false)
        assertEquals(listOf("0.6.1"), shown)
    }

    @Test fun theNextVersionIsAnnouncedAgain() {
        notice.onState(UpdateState.Available(v8), appOpen = false)
        notice.onState(UpdateState.Available(v9), appOpen = false)
        assertEquals(listOf("0.6.1", "0.6.2"), shown)
    }

    @Test fun whoeverLooksAtTheAppSeesTheBannerAndGetsNoNotificationUntilTheAppIsClosed() {
        notice.onState(UpdateState.Available(v8), appOpen = true)
        assertEquals(emptyList(), shown)
        notice.onState(UpdateState.Available(v8), appOpen = false)
        assertEquals(listOf("0.6.1"), shown)
    }

    @Test fun whileItIsBeingFetchedNothingIsSaid() {
        notice.onState(UpdateState.Downloading(v8, 0.5f), appOpen = false)
        assertEquals(emptyList(), shown)
        assertEquals(0, hidden)
    }

    @Test fun theNotificationGoesAwayWhenThereIsNothingNewerAnyMore() {
        notice.onState(UpdateState.Available(v8), appOpen = false)
        notice.onState(UpdateState.None, appOpen = false)
        assertEquals(1, hidden)
    }

    @Test fun theNotificationNamesTheVersionAndOpensTheApp() {
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation
            .grantRuntimePermission(ctx().packageName, android.Manifest.permission.POST_NOTIFICATIONS)
        val nm = ctx().getSystemService(NotificationManager::class.java)
        // The system takes a moment to list it, and the app under test may be clearing its own notice just now
        // (it runs beside this test and looks for updates itself): shown again until it is seen.
        var found: android.service.notification.StatusBarNotification? = null
        for (attempt in 1..10) {
            showUpdateNotification(ctx(), v9)
            Thread.sleep(200)
            found = nm.activeNotifications.singleOrNull { it.id == UpdateNotice.NOTIFICATION_ID }
            if (found != null) break
        }
        val n = org.junit.Assert.assertNotNull("the update notification is not shown", found).let { found!!.notification }
        assertEquals("Update available", n.extras.getCharSequence(android.app.Notification.EXTRA_TITLE).toString())
        assertTrue("0.6.2" in n.extras.getCharSequence(android.app.Notification.EXTRA_TEXT).toString())
        assertEquals(ctx().packageName, n.contentIntent.creatorPackage)
        assertTrue(n.flags and android.app.Notification.FLAG_AUTO_CANCEL != 0)
    }
}
