package app.familychat.android

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.familychat.android.ui.settings.ThemeDialog
import app.familychat.android.ui.theme.DarkColors
import app.familychat.android.ui.theme.FamilyChatTheme
import app.familychat.android.ui.theme.RoyalBlue
import app.familychat.android.ui.theme.ThemeChoice
import app.familychat.android.ui.theme.ThemeSetting
import app.familychat.android.ui.theme.brandBar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The owner wants the dark look unless somebody chooses otherwise. */
@RunWith(AndroidJUnit4::class)
class ThemeSettingTest {
    @get:Rule val compose = createComposeRule()
    private val prefs = ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("theme-test", Context.MODE_PRIVATE)

    @Before fun clean() { prefs.edit().clear().commit() }

    @Test fun nothingChosenMeansDark() {
        assertEquals(ThemeChoice.DARK, ThemeSetting(prefs).choice.value)
    }

    @Test fun theChoiceIsKept() {
        ThemeSetting(prefs).set(ThemeChoice.LIGHT)
        assertEquals(ThemeChoice.LIGHT, ThemeSetting(prefs).choice.value)
        ThemeSetting(prefs).set(ThemeChoice.SYSTEM)
        assertEquals(ThemeChoice.SYSTEM, ThemeSetting(prefs).choice.value)
    }

    @Test fun somethingUnreadableMeansDark() {
        prefs.edit().putString("theme", "sepia").commit()
        assertEquals(ThemeChoice.DARK, ThemeSetting(prefs).choice.value)
    }

    @Test fun onlyFollowingThePhoneLooksAtThePhone() {
        assertTrue(ThemeChoice.DARK.dark(systemDark = false))
        assertFalse(ThemeChoice.LIGHT.dark(systemDark = true))
        assertTrue(ThemeChoice.SYSTEM.dark(systemDark = true))
        assertFalse(ThemeChoice.SYSTEM.dark(systemDark = false))
    }

    @Test fun theBarIsRoyalBlueWithWhiteInBothLooks() {
        var bars = emptyList<Pair<Color, Color>>()
        compose.setContent {
            val seen = mutableListOf<Pair<Color, Color>>()
            FamilyChatTheme(darkTheme = false) { seen += MaterialTheme.colorScheme.brandBar() }
            FamilyChatTheme(darkTheme = true) { seen += MaterialTheme.colorScheme.brandBar() }
            bars = seen
        }
        compose.waitForIdle()
        assertEquals(listOf(RoyalBlue to Color.White, RoyalBlue to Color.White), bars)
        assertEquals(RoyalBlue, DarkColors.primaryContainer)
    }

    @Test fun theDialogShowsTheChoiceAndHandsOverANewOne() {
        var choice by mutableStateOf(ThemeChoice.DARK)
        var closed = false
        compose.setContent { FamilyChatTheme { ThemeDialog(choice, onPick = { choice = it }, onDismiss = { closed = true }) } }
        val radio = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)
        compose.onNodeWithText("Dark").assertIsSelected().assert(radio)
        compose.onNodeWithText("Light").performClick()
        compose.waitForIdle()
        assertEquals(ThemeChoice.LIGHT, choice)
        assertTrue(closed)
    }
}
