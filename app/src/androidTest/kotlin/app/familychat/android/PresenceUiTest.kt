package app.familychat.android

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.familychat.android.data.PresenceSetting
import app.familychat.android.ui.chat.presenceLine
import app.familychat.android.ui.settings.SwitchEntry
import app.familychat.android.ui.theme.FamilyChatTheme
import app.familychat.core.presence.Seen
import org.junit.Rule
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The line under a person's name ("online", "last seen …") and the switch that keeps one's own to oneself. */
class PresenceUiTest {
    @get:Rule val compose = createComposeRule()
    private val zone = ZoneId.systemDefault()
    private val now = ZonedDateTime.of(2026, 12, 22, 15, 30, 0, 0, zone)
    private fun line(seen: Seen?) = presenceLine(ctx(), seen, now.toInstant().toEpochMilli(), zone)
    private fun at(t: ZonedDateTime) = Seen(false, t.toInstant().toEpochMilli())

    @Test fun someoneWithTheAppOpenIsOnline() {
        assertEquals("online", line(Seen(true, null)))
    }

    @Test fun lastSeenNamesTheDayAndTheTime() {
        assertTrue(line(at(now.minusHours(2)))!!.startsWith("last seen today at "), line(at(now.minusHours(2))))
        assertTrue(line(at(now.minusHours(2)))!!.contains("1:30") || line(at(now.minusHours(2)))!!.contains("13:30"))
        assertTrue(line(at(now.minusDays(1)))!!.startsWith("last seen yesterday at "))
        val earlier = line(at(now.minusDays(9)))!!
        assertTrue(earlier.startsWith("last seen ") && "13" in earlier && "at" !in earlier.removePrefix("last seen "), earlier)
    }

    @Test fun whenNothingIsKnownNothingIsShown() {
        assertNull(line(null))
        assertNull(line(Seen(false, null)))
    }

    @Test fun theSwitchIsOnUntilSwitchedOffAndTheChoiceIsKept() {
        val prefs = ctx().getSharedPreferences("presence-test-${System.nanoTime()}", android.content.Context.MODE_PRIVATE)
        val setting = PresenceSetting(prefs)
        assertTrue(setting.on.value)
        compose.setContent { FamilyChatTheme {
            val on by setting.on.collectAsState()
            SwitchEntry("Last seen and online", "Others see when you have the app open.", on, setting::set)
        } }
        compose.onNode(isToggleable()).assertIsOn()
        compose.onNodeWithText("Last seen and online").assertIsDisplayed().performClick()
        compose.onNode(isToggleable()).assertIsOff()
        assertFalse(PresenceSetting(prefs).on.value)
        prefs.edit().clear().commit()
    }
}
