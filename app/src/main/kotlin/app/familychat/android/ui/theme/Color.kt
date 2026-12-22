package app.familychat.android.ui.theme

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

// Brand colours.
val RoyalBlue = Color(0xFF2251CC)
val Orange = Color(0xFFFF8A00)

/**
 * Text and icons on [Orange]. White on this orange is only 2.4:1 and fails WCAG AA, so anything
 * drawn on an orange fill (FAB icon, unread count) uses this dark brown (7.2:1).
 */
val OnOrange = Color(0xFF2B1700)

/** Orange dark enough to be used as *text* on light surfaces (≥ 4.9:1 on every light surface). */
private val OrangeText = Color(0xFF8B5000)

/** Orange light enough to be read on the blue outgoing bubble (ticks are icons: ≥ 3:1). */
private val OrangeOnBlue = Color(0xFFFFB254)

/*
 * Contrast ratios (WCAG 2.x) are asserted by ThemeContrastTest: every on-colour against its
 * fill, and onSurface / onSurfaceVariant / primary / tertiary / error as text on every surface
 * tone, are at least 4.5:1; outline is at least 3:1.
 */

val LightColors = lightColorScheme(
    primary = RoyalBlue,                       // white on it: 6.7:1
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDBE1FF),
    onPrimaryContainer = Color(0xFF00174B),
    inversePrimary = Color(0xFFB4C5FF),
    secondary = Orange,                        // accent fill: FAB, badges — dark content only
    onSecondary = OnOrange,
    secondaryContainer = Color(0xFFFFDCBE),
    onSecondaryContainer = Color(0xFF2C1600),
    tertiary = OrangeText,                     // orange as text/icon colour on light surfaces
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFFDCBE),
    onTertiaryContainer = Color(0xFF2C1600),
    background = Color(0xFFFBFAFF),
    onBackground = Color(0xFF1A1B21),
    surface = Color(0xFFFBFAFF),
    onSurface = Color(0xFF1A1B21),
    surfaceVariant = Color(0xFFE1E2EC),
    onSurfaceVariant = Color(0xFF44464F),
    surfaceTint = RoyalBlue,
    inverseSurface = Color(0xFF2F3036),
    inverseOnSurface = Color(0xFFF1F0F7),
    error = Color(0xFFBA1A1A),
    onError = Color.White,
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
    outline = Color(0xFF757780),
    outlineVariant = Color(0xFFC5C6D0),
    scrim = Color.Black,
    surfaceBright = Color(0xFFFBFAFF),
    surfaceDim = Color(0xFFDAD9E0),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFF4F3FA),
    surfaceContainer = Color(0xFFEEEDF4),
    surfaceContainerHigh = Color(0xFFE8E7EF),
    surfaceContainerHighest = Color(0xFFE3E2E9),
)

val DarkColors = darkColorScheme(
    primary = Color(0xFFB4C5FF),               // royal blue lightened for dark surfaces: 10.9:1
    onPrimary = Color(0xFF002A78),
    primaryContainer = RoyalBlue,
    onPrimaryContainer = Color.White,
    inversePrimary = RoyalBlue,
    secondary = Orange,                        // 7.9:1 on the dark background
    onSecondary = OnOrange,
    secondaryContainer = Color(0xFF693C00),
    onSecondaryContainer = Color(0xFFFFDCBE),
    tertiary = Color(0xFFFFB870),
    onTertiary = Color(0xFF4A2800),
    tertiaryContainer = Color(0xFF693C00),
    onTertiaryContainer = Color(0xFFFFDCBE),
    background = Color(0xFF121318),
    onBackground = Color(0xFFE3E2E9),
    surface = Color(0xFF121318),
    onSurface = Color(0xFFE3E2E9),
    surfaceVariant = Color(0xFF44464F),
    onSurfaceVariant = Color(0xFFC5C6D0),
    surfaceTint = Color(0xFFB4C5FF),
    inverseSurface = Color(0xFFE3E2E9),
    inverseOnSurface = Color(0xFF2F3036),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    outline = Color(0xFF9899A3),
    outlineVariant = Color(0xFF44464F),
    scrim = Color.Black,
    surfaceBright = Color(0xFF38393F),
    surfaceDim = Color(0xFF121318),
    surfaceContainerLowest = Color(0xFF0D0E13),
    surfaceContainerLow = Color(0xFF1A1B21),
    surfaceContainer = Color(0xFF1E1F25),
    surfaceContainerHigh = Color(0xFF292A2F),
    surfaceContainerHighest = Color(0xFF33343A),
)

/** Colours of the chat screens that Material's scheme has no role for. Read via [LocalChatColors]. */
@Immutable
data class ChatColors(
    val outgoingBubble: Color,
    val onOutgoingBubble: Color,
    val incomingBubble: Color,
    val onIncomingBubble: Color,
    /** "Read" double tick, drawn on the outgoing bubble. An icon colour (≥ 3:1), not for text. */
    val readTick: Color,
    /** Sent/delivered ticks and the timestamp on the outgoing bubble (≥ 4.5:1). */
    val tick: Color,
    val unreadBadge: Color,
    /** The unread count on the badge — dark, because white on orange is unreadable. */
    val onUnreadBadge: Color,
    /** What a chat lies on: a quiet tone of its own, so that the bubbles (and the white ones too) stand out. */
    val chatBackground: Color,
    /** Date lines and notes in the middle of a chat. Text on it: `onSurfaceVariant`. */
    val notice: Color,
    /** The quoted message inside an outgoing bubble; its text is [onOutgoingBubble], the name [quoteAccentOnOutgoing]. */
    val quoteOnOutgoing: Color,
    val quoteAccentOnOutgoing: Color,
    /** The quoted message inside an incoming bubble; its text is `onSurfaceVariant`, the name `primary`. */
    val quoteOnIncoming: Color,
    /** The small pill of reactions under a bubble. */
    val reactionChip: Color,
    /** The field one writes in. */
    val field: Color,
)

val LightChatColors = ChatColors(
    outgoingBubble = RoyalBlue,
    onOutgoingBubble = Color.White,            // 6.7:1
    incomingBubble = Color.White,
    onIncomingBubble = Color(0xFF1A1B21),      // 17:1
    readTick = OrangeOnBlue,                   // 3.8:1 on the bubble
    tick = Color(0xFFD6DEF8),                  // 5.0:1 on the bubble
    unreadBadge = Orange,
    onUnreadBadge = OnOrange,                  // 7.2:1
    chatBackground = Color(0xFFECEFF8),        // the blue bubble on it: 5.9:1
    notice = Color.White,
    quoteOnOutgoing = Color(0xFF1B3F9F),       // white 9.3:1, the orange name 5.2:1
    quoteAccentOnOutgoing = OrangeOnBlue,
    quoteOnIncoming = Color(0xFFF0F2F9),       // blue name 6.0:1, grey text 8.4:1
    reactionChip = Color.White,
    field = Color.White,
)

val DarkChatColors = ChatColors(
    outgoingBubble = Color(0xFF2A58D2),        // a touch lighter so it stands out from the dark background (3.1:1)
    onOutgoingBubble = Color.White,            // 6.1:1
    incomingBubble = Color(0xFF23252D),
    onIncomingBubble = Color(0xFFE3E2E9),      // 11.9:1
    readTick = OrangeOnBlue,                   // 3.4:1 on the bubble
    tick = Color(0xFFD6DEF8),                  // 4.6:1 on the bubble
    unreadBadge = Orange,
    onUnreadBadge = OnOrange,
    chatBackground = Color(0xFF0E1016),
    notice = Color(0xFF1B1D24),
    quoteOnOutgoing = Color(0xFF20429E),       // white 9.0:1, the orange name 5.0:1
    quoteAccentOnOutgoing = OrangeOnBlue,
    quoteOnIncoming = Color(0xFF2E3039),       // light-blue name 7.7:1, grey text 7.7:1
    reactionChip = Color(0xFF2E3039),
    field = Color(0xFF23252D),
)

val LocalChatColors = staticCompositionLocalOf { LightChatColors }
