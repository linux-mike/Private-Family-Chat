package app.familychat.android.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable

/**
 * Family Chat's Material 3 theme: royal blue primary, orange accent, light and dark.
 * Deliberately no dynamic (wallpaper) colour — the app looks the same on every phone.
 *
 * Chat-specific colours are available as `FamilyChatTheme.chatColors` (or [LocalChatColors]).
 * The orange accent is `colorScheme.secondary`; put only `onSecondary` (dark) content on it.
 */
@Composable
fun FamilyChatTheme(darkTheme: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalChatColors provides if (darkTheme) DarkChatColors else LightChatColors) {
        MaterialTheme(
            colorScheme = if (darkTheme) DarkColors else LightColors,
            typography = FamilyChatTypography,
            content = content,
        )
    }
}

/** Accessor in the style of `MaterialTheme.colorScheme`. */
object FamilyChatTheme {
    val chatColors: ChatColors
        @Composable @ReadOnlyComposable
        get() = LocalChatColors.current
}
