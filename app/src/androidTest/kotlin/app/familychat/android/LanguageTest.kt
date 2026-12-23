package app.familychat.android

import android.app.LocaleConfig
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.familychat.android.sync.CHANNEL_NAMES
import app.familychat.android.sync.Notifier
import app.familychat.android.ui.common.InLanguage
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/**
 * The app speaks English, German and Portuguese: the phone's language, or the one picked in its settings. These
 * tests change the language of the whole app on the test phone, and put it back.
 */
@RunWith(AndroidJUnit4::class)
class LanguageTest {
    private val app = ApplicationProvider.getApplicationContext<Context>()

    /** The app as Android made it, before the app put a language on it. */
    private fun Context.baseContextOfApp(): Context = (this as android.content.ContextWrapper).baseContext

    private fun wait(what: String, check: () -> Boolean) {
        val until = System.currentTimeMillis() + 10_000
        while (!check()) { if (System.currentTimeMillis() > until) throw AssertionError("never happened: $what"); Thread.sleep(50) }
    }

    @After fun backToThePhonesLanguage() {
        AppLanguage.set(app, "")
        wait("the phone's language again") { AppLanguage.current(app) == "" && app.getString(R.string.cancel) == "Cancel" }
    }

    @Test fun everyLanguageHasItsOwnWords() {
        assertEquals("Cancel", AppLanguage.localized(app, "en").getString(R.string.cancel))
        assertEquals("Abbrechen", AppLanguage.localized(app, "de").getString(R.string.cancel))
        assertEquals("Cancelar", AppLanguage.localized(app, "pt").getString(R.string.cancel))
        // Brazil and Portugal get the same words; Austria and Switzerland the German ones.
        assertEquals("Cancelar", AppLanguage.localized(app, "pt-BR").getString(R.string.cancel))
        assertEquals("Cancelar", AppLanguage.localized(app, "pt-PT").getString(R.string.cancel))
        assertEquals("Abbrechen", AppLanguage.localized(app, "de-AT").getString(R.string.cancel))
        // A language the app does not have is answered in English.
        assertEquals("Cancel", AppLanguage.localized(app, "fr").getString(R.string.cancel))
        for (tag in listOf("de", "pt")) {
            val there = AppLanguage.localized(app, tag).resources
            val one = there.getQuantityString(R.plurals.scheduled_count, 1, 1)
            val two = there.getQuantityString(R.plurals.scheduled_count, 2, 2)
            assertTrue("$tag: $one", one.contains("1")); assertTrue("$tag: $two", two.contains("2"))
            assertNotEquals("$tag: one and many are worded apart", one.replace("1", "2"), two)
            assertNotEquals("$tag: not left in English", app.resources.getQuantityString(R.plurals.scheduled_count, 2, 2), two)
        }
    }

    @Test fun theLanguagePickedIsTheOneTheWholeAppSpeaks() {
        assertEquals("nothing picked: the phone's language", "", AppLanguage.current(app))
        AppLanguage.set(app, "de")
        wait("German") { AppLanguage.current(app) == "de" && app.getString(R.string.cancel) == "Abbrechen" }
        assertEquals("the language dates and numbers go by", "de", Locale.getDefault().language)
        AppLanguage.set(app, "pt")
        wait("Portuguese") { AppLanguage.current(app) == "pt" && app.getString(R.string.cancel) == "Cancelar" }
        AppLanguage.set(app, "en")
        wait("English, though picked by hand") { AppLanguage.current(app) == "en" && app.getString(R.string.cancel) == "Cancel" }
        AppLanguage.set(app, "")
        wait("the phone's language") { AppLanguage.current(app) == "" }
    }

    @Test fun somethingThatIsNoLanguageOfTheAppIsNotTaken() {
        AppLanguage.set(app, "fr")
        Thread.sleep(300)
        assertEquals("", AppLanguage.current(app))
        assertTrue("the phone was told nothing", app.getSystemService(android.app.LocaleManager::class.java).applicationLocales.isEmpty)
    }

    /**
     * Phones before Android 13 do not keep an app's language: there the app does it itself ([AppLanguage.Kept]). That
     * way is run here by hand — the test phone is a newer one — on the app itself, without its screens.
     */
    @Test fun onOlderPhonesTheAppKeepsTheChoiceItselfAndPutsItBackWhenThePhoneWritesOverIt() {
        val before = Locale.getDefault()
        try {
            AppLanguage.Kept.set(app, "de")
            assertEquals("de", AppLanguage.Kept.current(app))
            assertEquals("what runs without a screen speaks it at once", "Abbrechen", app.getString(R.string.cancel))
            assertEquals("de", Locale.getDefault().language)
            assertEquals("a screen that starts speaks it", "Abbrechen", AppLanguage.Kept.wrap(app.baseContextOfApp()).getString(R.string.cancel))
            // The phone is turned, or goes dark: Android writes its own settings over the app's — language included.
            @Suppress("DEPRECATION") app.resources.updateConfiguration(android.content.res.Resources.getSystem().configuration, app.resources.displayMetrics)
            Locale.setDefault(Locale.US)
            assertEquals("Cancel", app.getString(R.string.cancel))
            AppLanguage.Kept.restore(app)
            assertEquals("put back", "Abbrechen", app.getString(R.string.cancel))
            assertEquals("de", Locale.getDefault().language)
            // another one is picked while the app runs, and the phone writes over it again
            AppLanguage.Kept.set(app, "pt")
            assertEquals("Cancelar", app.getString(R.string.cancel))
            @Suppress("DEPRECATION") app.resources.updateConfiguration(android.content.res.Resources.getSystem().configuration, app.resources.displayMetrics)
            AppLanguage.Kept.restore(app)
            assertEquals("Cancelar", app.getString(R.string.cancel))
            // back to the phone's own
            AppLanguage.Kept.set(app, "")
            assertEquals("", AppLanguage.Kept.current(app))
            assertEquals("Cancel", app.getString(R.string.cancel))
            AppLanguage.Kept.restore(app)
            assertEquals("Cancel", app.getString(R.string.cancel))
            assertEquals("nothing is picked: a screen that starts is left as the phone made it", app.baseContextOfApp(), AppLanguage.Kept.wrap(app.baseContextOfApp()))
            AppLanguage.Kept.set(app, "fr")
            assertEquals("no language of the app", "", AppLanguage.Kept.current(app))
        } finally {
            AppLanguage.Kept.set(app, "")
            Locale.setDefault(before)
        }
    }

    @Test fun aChoiceTheAppKeptItselfIsHandedToThePhoneOnceThePhoneKeepsSuchThings() {
        // as after Android itself was updated from 12 to 13: the app's own note is still there
        app.getSharedPreferences("language", Context.MODE_PRIVATE).edit().putString("tag", "pt").commit()
        try {
            AppLanguage.Kept.handOver(app)
            wait("the phone has it") { AppLanguage.current(app) == "pt" && app.getString(R.string.cancel) == "Cancelar" }
            assertEquals("and the app's own note is gone", "", AppLanguage.Kept.current(app))
            // and it is not handed over a second time, against what was picked since
            AppLanguage.set(app, "de")
            wait("German") { app.getString(R.string.cancel) == "Abbrechen" }
            AppLanguage.Kept.handOver(app)
            Thread.sleep(300)
            assertEquals("de", AppLanguage.current(app))
        } finally { app.getSharedPreferences("language", Context.MODE_PRIVATE).edit().clear().commit() }
    }

    @Test fun theKindsOfNotificationsInAndroidsSettingsAreNamedInTheNewLanguage() {
        runBlocking { (app as FamilyChatApp).container.ready.await() }
        val nm = app.getSystemService(NotificationManager::class.java)
        // no kind of notification is forgotten: every one this phone has is one that gets named anew
        val forgotten = nm.notificationChannels.map { it.id }.filterNot { it in CHANNEL_NAMES }
        assertTrue("not named anew: $forgotten", forgotten.isEmpty())
        val german = AppLanguage.localized(app, "de").getString(R.string.channel_messages)
        assertNotEquals("the German name is another one", app.getString(R.string.channel_messages), german)
        AppLanguage.set(app, "de")
        wait("the channel's German name") { nm.getNotificationChannel(Notifier.CHANNEL)?.name?.toString() == german }
        AppLanguage.set(app, "")
        wait("the channel's English name") { nm.getNotificationChannel(Notifier.CHANNEL)?.name?.toString() == "Messages" }
    }

    @Test fun androidsOwnLanguagePageForTheAppKnowsTheThree() {
        val known = LocaleConfig(app).supportedLocales
        assertEquals(setOf("en", "de", "pt"), (0 until known!!.size()).map { known[it].language }.toSet())
    }

    @Test fun timesAndDatesAreWrittenAsTheLanguageOfTheMomentWritesThem() {
        var spoken = Locale.US
        var made = 0
        val day by InLanguage({ made++; DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG) }) { spoken }
        val christmas = LocalDate.of(2026, 12, 24)
        assertTrue(day.format(christmas), day.format(christmas).contains("December"))
        // the app was not restarted in between: what was made for English is not kept
        spoken = Locale.GERMANY
        assertTrue(day.format(christmas), day.format(christmas).contains("Dezember"))
        spoken = Locale.forLanguageTag("pt-BR")
        assertTrue(day.format(christmas), day.format(christmas).contains("dezembro"))
        // and for as long as the language stays, it is not made over and over
        repeat(20) { day.format(christmas) }
        assertEquals(3, made)
    }
}
