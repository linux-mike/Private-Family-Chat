package app.familychat.android

import android.app.NotificationManager
import android.content.Context
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The language is changed while the app is open: its screen and the notification that is always there follow, without
 * the app being started again. (Needs the test phone to have an account, and to be set to English.)
 */
@RunWith(AndroidJUnit4::class)
class LanguageLiveTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val app = ApplicationProvider.getApplicationContext<Context>()
    private val nm = app.getSystemService(NotificationManager::class.java)

    private fun shows(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    private fun wait(what: String, check: () -> Boolean) = try { compose.waitUntil(20_000) { check() } } catch (e: androidx.compose.ui.test.ComposeTimeoutException) { throw AssertionError("never happened: $what") }
    /** What the notification that keeps the connection says. */
    private fun standing() = nm.activeNotifications.firstOrNull { it.notification.channelId == "connection" }?.notification?.extras?.getCharSequence("android.title")?.toString()
    private fun words(tag: String) = AppLanguage.localized(app, tag).let { setOf(it.getString(R.string.service_connected), it.getString(R.string.service_connecting)) }

    @After fun backToThePhonesLanguage() {
        AppLanguage.Kept.set(app, "")
        AppLanguage.set(app, "")
        wait("English again") { AppLanguage.current(app) == "" && app.getString(R.string.cancel) == "Cancel" }
    }

    @Test fun theScreenAndTheStandingNotificationChangeTheirLanguageWhileTheAppIsOpen() {
        wait("the home screen, in English") { shows("Updates") && shows("Calls") }
        wait("the standing notification, in English") { standing() in words("en") }
        AppLanguage.set(app, "de")
        wait("the home screen, in German") { shows("Aktuelles") && shows("Anrufe") }
        wait("the standing notification, in German: ${standing()}") { standing() in words("de") }
        AppLanguage.set(app, "pt")
        wait("the home screen, in Portuguese") { shows("Atualizações") && shows("Ligações") }
        wait("the standing notification, in Portuguese: ${standing()}") { standing() in words("pt") }
    }

    /** The way of phones before Android 13, run by hand: there the app's services do not get the language by themselves. */
    @Test fun onOlderPhonesTheStandingNotificationFollowsToo() {
        wait("the standing notification, in English") { standing() in words("en") }
        AppLanguage.Kept.set(app, "de")
        wait("the standing notification, in German: ${standing()}") { standing() in words("de") }
        AppLanguage.Kept.set(app, "")
        wait("the standing notification, in English again: ${standing()}") { standing() in words("en") }
    }
}
