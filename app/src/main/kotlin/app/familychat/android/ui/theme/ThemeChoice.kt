package app.familychat.android.ui.theme

import android.content.SharedPreferences
import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** How the app looks. Dark unless somebody chooses otherwise (the owner's wish). */
enum class ThemeChoice(val stored: String) {
    DARK("dark"), LIGHT("light"), SYSTEM("system");

    /** Whether the dark look is shown; only [SYSTEM] asks how the phone is set. */
    fun dark(systemDark: Boolean) = when (this) { DARK -> true; LIGHT -> false; SYSTEM -> systemDark }
}

/** The chosen look, kept on this phone. */
class ThemeSetting(private val prefs: SharedPreferences) {
    private val state = MutableStateFlow(ThemeChoice.entries.firstOrNull { it.stored == prefs.getString(KEY, null) } ?: ThemeChoice.DARK)
    val choice: StateFlow<ThemeChoice> = state

    fun set(choice: ThemeChoice) {
        prefs.edit().putString(KEY, choice.stored).apply()
        state.value = choice
    }

    private companion object { const val KEY = "theme" }
}

/**
 * The colour of the bar at the top of every screen and of what stands on it: royal blue with white in both looks.
 * (In the dark look the scheme's `primary` is a pale blue made for text on dark surfaces — too bright for a bar.)
 */
fun ColorScheme.brandBar(): Pair<Color, Color> =
    if (background.luminance() < 0.5f) primaryContainer to onPrimaryContainer else primary to onPrimary
