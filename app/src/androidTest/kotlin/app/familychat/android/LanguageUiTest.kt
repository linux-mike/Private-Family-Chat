package app.familychat.android

import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.familychat.android.ui.settings.LanguageDialog
import app.familychat.android.ui.settings.SettingsScreen
import app.familychat.android.ui.theme.FamilyChatTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Where the language is picked. (Picking for real is in [LanguageTest]: it restarts every screen.) */
@RunWith(AndroidJUnit4::class)
class LanguageUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun theLanguagesAreOfferedByTheirOwnNamesAndTheOnePickedIsTaken() {
        var picked: String? = null; var closed = false
        compose.setContent { FamilyChatTheme { LanguageDialog(current = "pt", onPick = { picked = it }, onDismiss = { closed = true }) } }
        compose.onNodeWithText("App language").assertExists()
        for (name in listOf("Phone language", "English", "Deutsch", "Português")) compose.onNodeWithText(name).assertExists()
        compose.onNodeWithTag("language-pt").assertIsSelected()
        compose.onNodeWithTag("language-de").performClick()
        compose.waitForIdle()
        assertEquals("de", picked); assertTrue("the list goes away", closed)
    }

    @Test fun pickingThePhonesLanguageTakesTheChoiceBack() {
        var picked: String? = null
        compose.setContent { FamilyChatTheme { LanguageDialog(current = "de", onPick = { picked = it }, onDismiss = { }) } }
        compose.onNodeWithTag("language-system").performClick()
        compose.waitForIdle()
        assertEquals("", picked)
    }

    @Test fun theSettingsSayWhichLanguageIsOnAndOfferTheOthers() {
        runBlocking { (androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>() as FamilyChatApp).container.ready.await() }
        compose.setContent { FamilyChatTheme { SettingsScreen(onBack = { }) } }
        compose.onNodeWithTag("settings-language").performScrollTo().assertTextContains("App language").assertTextContains("Phone language")
        compose.onNodeWithTag("settings-language").performClick()
        compose.waitForIdle()
        assertEquals(1, compose.onAllNodesWithText("Deutsch").fetchSemanticsNodes().size)
        compose.onNodeWithText("Cancel").performClick()
        compose.waitForIdle()
        assertEquals(0, compose.onAllNodesWithText("Deutsch").fetchSemanticsNodes().size)
    }
}
