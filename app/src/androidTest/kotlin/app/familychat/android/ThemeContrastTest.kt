package app.familychat.android

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import app.familychat.android.ui.theme.ChatColors
import app.familychat.android.ui.theme.DarkChatColors
import app.familychat.android.ui.theme.DarkColors
import app.familychat.android.ui.theme.LightChatColors
import app.familychat.android.ui.theme.LightColors
import app.familychat.android.ui.theme.Orange
import app.familychat.android.ui.theme.RoyalBlue
import kotlin.math.pow
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** WCAG 2.x contrast: body text needs 4.5:1, icons and other graphics 3:1. */
class ThemeContrastTest {
    private fun channel(c: Float): Double = if (c <= 0.04045f) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
    private fun luminance(c: Color): Double = 0.2126 * channel(c.red) + 0.7152 * channel(c.green) + 0.0722 * channel(c.blue)

    private fun contrast(foreground: Color, background: Color): Double {
        val fg = luminance(foreground.compositeOver(background))
        val bg = luminance(background)
        return (maxOf(fg, bg) + 0.05) / (minOf(fg, bg) + 0.05)
    }

    private fun assertText(name: String, fg: Color, bg: Color) =
        assertTrue(contrast(fg, bg) >= 4.5, "$name: ${"%.2f".format(contrast(fg, bg))} < 4.5")

    private fun assertGraphic(name: String, fg: Color, bg: Color) =
        assertTrue(contrast(fg, bg) >= 3.0, "$name: ${"%.2f".format(contrast(fg, bg))} < 3.0")

    @Test
    fun brandColours() {
        assertEquals(Color(0xFF2251CC), RoyalBlue)
        assertEquals(Color(0xFFFF8A00), Orange)
        assertEquals(RoyalBlue, LightColors.primary)
        assertEquals(Orange, LightColors.secondary)
        assertEquals(Orange, DarkColors.secondary)
        assertEquals(RoyalBlue, LightChatColors.outgoingBubble)
        assertEquals(Color.White, LightChatColors.onOutgoingBubble)
        // the known trap: white text on the orange accent is not readable
        assertTrue(contrast(Color.White, Orange) < 4.5)
    }

    private fun checkScheme(n: String, s: ColorScheme) {
        assertText("$n onPrimary", s.onPrimary, s.primary)
        assertText("$n onPrimaryContainer", s.onPrimaryContainer, s.primaryContainer)
        assertText("$n onSecondary", s.onSecondary, s.secondary)
        assertText("$n onSecondaryContainer", s.onSecondaryContainer, s.secondaryContainer)
        assertText("$n onTertiary", s.onTertiary, s.tertiary)
        assertText("$n onTertiaryContainer", s.onTertiaryContainer, s.tertiaryContainer)
        assertText("$n onError", s.onError, s.error)
        assertText("$n onErrorContainer", s.onErrorContainer, s.errorContainer)
        assertText("$n onBackground", s.onBackground, s.background)
        assertText("$n inverseOnSurface", s.inverseOnSurface, s.inverseSurface)
        assertText("$n inversePrimary", s.inversePrimary, s.inverseSurface)
        val surfaces = listOf(
            "background" to s.background, "surface" to s.surface, "surfaceVariant" to s.surfaceVariant,
            "surfaceDim" to s.surfaceDim, "surfaceBright" to s.surfaceBright,
            "surfaceContainerLowest" to s.surfaceContainerLowest, "surfaceContainerLow" to s.surfaceContainerLow,
            "surfaceContainer" to s.surfaceContainer, "surfaceContainerHigh" to s.surfaceContainerHigh,
            "surfaceContainerHighest" to s.surfaceContainerHighest,
        )
        for ((name, bg) in surfaces) {
            assertText("$n onSurface on $name", s.onSurface, bg)
            assertText("$n onSurfaceVariant on $name", s.onSurfaceVariant, bg)
            // text-coloured uses of the brand colours (links, text buttons, labels)
            assertText("$n primary on $name", s.primary, bg)
            assertText("$n tertiary on $name", s.tertiary, bg)
            assertText("$n error on $name", s.error, bg)
            assertGraphic("$n outline on $name", s.outline, bg)
        }
    }

    private fun checkChat(n: String, c: ChatColors, s: ColorScheme) {
        assertText("$n outgoing text", c.onOutgoingBubble, c.outgoingBubble)
        assertText("$n incoming text", c.onIncomingBubble, c.incomingBubble)
        assertText("$n badge text", c.onUnreadBadge, c.unreadBadge)
        // timestamps next to the ticks are small text in the tick colour
        assertText("$n tick/timestamp on outgoing", c.tick, c.outgoingBubble)
        assertGraphic("$n read tick on outgoing", c.readTick, c.outgoingBubble)
        // the bubble must stand out from the screen it sits on
        assertGraphic("$n outgoing bubble on background", c.outgoingBubble, s.background)
        // links inside an incoming bubble use the primary colour
        assertText("$n primary on incoming", s.primary, c.incomingBubble)
        assertText("$n onSurfaceVariant on incoming", s.onSurfaceVariant, c.incomingBubble)
        // the chat's own background: bubbles, date lines and the writing field sit on it
        assertGraphic("$n outgoing bubble on chat background", c.outgoingBubble, c.chatBackground)
        assertText("$n notice text", s.onSurfaceVariant, c.notice)
        assertText("$n text on chat background", s.onSurfaceVariant, c.chatBackground)
        // what a reply quotes, inside either bubble
        assertText("$n quoted name on outgoing", c.quoteAccentOnOutgoing, c.quoteOnOutgoing)
        assertText("$n quoted text on outgoing", c.onOutgoingBubble, c.quoteOnOutgoing)
        assertText("$n quoted name on incoming", s.primary, c.quoteOnIncoming)
        assertText("$n quoted text on incoming", s.onSurfaceVariant, c.quoteOnIncoming)
        assertText("$n reaction count", s.onSurfaceVariant, c.reactionChip)
        assertText("$n writing field", s.onSurface, c.field)
        assertText("$n writing field hint", s.onSurfaceVariant, c.field)
    }

    @Test fun lightSchemeMeetsAA() = checkScheme("light", LightColors)
    @Test fun darkSchemeMeetsAA() = checkScheme("dark", DarkColors)
    @Test fun lightChatColoursMeetAA() = checkChat("light", LightChatColors, LightColors)
    @Test fun darkChatColoursMeetAA() = checkChat("dark", DarkChatColors, DarkColors)
}
