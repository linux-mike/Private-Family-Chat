package app.familychat.android

import android.content.Context
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.click
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.familychat.android.data.ChatSummary
import app.familychat.android.data.MemberReceipt
import app.familychat.android.ui.chat.Bubble
import app.familychat.android.ui.chat.URL_TAG
import app.familychat.android.ui.chat.receiptGroups
import app.familychat.android.ui.chat.richText
import app.familychat.android.ui.chat.selectionActions
import app.familychat.android.ui.chats.ChatRow
import app.familychat.android.ui.theme.ChatLookSetting
import app.familychat.android.ui.theme.FamilyChatTheme
import app.familychat.android.ui.theme.FontSize
import app.familychat.android.ui.theme.Wallpaper
import app.familychat.core.msg.MsgStatus
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Text size and wallpaper, the marks in a message's words, drafts in the chat list, and who read a message. */
@RunWith(AndroidJUnit4::class)
class ChatLookTest {
    @get:Rule val compose = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val prefs = context.getSharedPreferences("look-test", Context.MODE_PRIVATE)
    private val dir = File(context.cacheDir, "look-test")

    @Before fun clean() { prefs.edit().clear().commit(); dir.deleteRecursively() }

    // ---- the setting

    @Test fun withoutAChoiceTheTextIsMediumAndTheWallpaperTheAppsOwn() {
        val look = ChatLookSetting(prefs, dir)
        assertEquals(FontSize.MEDIUM, look.fontSize.value)
        assertEquals(Wallpaper.Default, look.wallpaper.value)
    }

    @Test fun aChoiceIsStillThereAfterTheAppWasClosed() {
        ChatLookSetting(prefs, dir).apply { setFontSize(FontSize.LARGE); setPlain(0xFF0F2A22.toInt()) }
        val again = ChatLookSetting(prefs, dir)
        assertEquals(FontSize.LARGE, again.fontSize.value)
        assertEquals(Wallpaper.Plain(0xFF0F2A22.toInt()), again.wallpaper.value)
        again.setDefault()
        assertEquals(Wallpaper.Default, ChatLookSetting(prefs, dir).wallpaper.value)
    }

    @Test fun aPhotoIsKeptAsItsOwnFileAndTheOneBeforeItIsRemoved() {
        val look = ChatLookSetting(prefs, dir)
        val first = File(context.cacheDir, "pick1.jpg").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        assertTrue(look.setPhoto(first))
        val kept = (look.wallpaper.value as Wallpaper.Photo).path
        assertTrue(File(kept).isFile); assertFalse(first.exists())
        assertEquals(Wallpaper.Photo(kept), ChatLookSetting(prefs, dir).wallpaper.value)
        Thread.sleep(5)
        val second = File(context.cacheDir, "pick2.jpg").apply { writeBytes(byteArrayOf(4, 5)) }
        assertTrue(look.setPhoto(second))
        val now = (look.wallpaper.value as Wallpaper.Photo).path
        assertTrue(now != kept); assertFalse(File(kept).exists())
        look.setPlain(0xFF000000.toInt())
        assertEquals(emptyList(), dir.listFiles().orEmpty().toList())
    }

    @Test fun aPhotoThatIsGoneMeansTheAppsOwnWallpaper() {
        val look = ChatLookSetting(prefs, dir)
        look.setPhoto(File(context.cacheDir, "pick3.jpg").apply { writeBytes(byteArrayOf(1)) })
        File((look.wallpaper.value as Wallpaper.Photo).path).delete()
        assertEquals(Wallpaper.Default, ChatLookSetting(prefs, dir).wallpaper.value)
    }

    @Test fun aLargerTextSizeMakesTheMessageTaller() {
        val heights = HashMap<FontSize, Int>()
        compose.setContent {
            FamilyChatTheme {
                androidx.compose.foundation.layout.Column {
                    for (size in FontSize.entries) androidx.compose.runtime.CompositionLocalProvider(app.familychat.android.ui.theme.LocalChatFontScale provides size.scale) {
                        androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.onSizeChanged { heights[size] = it.height }) {
                            Bubble(msg("m-" + size.stored).copy(body = "How tall is this line?"), selfId = "me", nameOf = { it }, onTap = {}, onLongPress = {}, onQuote = {}, onReactions = {})
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        assertTrue(heights.getValue(FontSize.SMALL) < heights.getValue(FontSize.MEDIUM), heights.toString())
        assertTrue(heights.getValue(FontSize.MEDIUM) < heights.getValue(FontSize.LARGE), heights.toString())
    }

    // ---- the marks in a message's words

    @Test fun marksBecomeStylesAndAWebAddressIsNotedForOpening() {
        val text = richText("*Big* _news_ ~old~ at www.example.org.", linkColor = Color.Red)
        assertEquals("Big news old at www.example.org.", text.text)
        assertTrue(text.spanStyles.any { it.item.fontWeight == FontWeight.Bold && it.start == 0 && it.end == 3 })
        assertTrue(text.spanStyles.any { it.item.fontStyle == FontStyle.Italic && it.start == 4 && it.end == 8 })
        assertTrue(text.spanStyles.any { it.item.textDecoration == TextDecoration.LineThrough && it.start == 9 && it.end == 12 })
        assertTrue(text.spanStyles.any { it.item.textDecoration == TextDecoration.Underline && it.item.color == Color.Red && it.start == 16 && it.end == 31 })
        val link = text.getStringAnnotations(URL_TAG, 0, text.length).single()
        assertEquals(16 to 31, link.start to link.end)
        assertEquals("https://www.example.org", link.item)
        // nothing in the words takes touches for itself: a long press on an address must reach the message
        assertEquals(0, text.getLinkAnnotations(0, text.length).size)
    }

    @Test fun textThatIsShownAlreadyIsNotReadForMarksAgain() {
        assertEquals("*a* b", richText("*a* b", linkColor = Color.Red, plain = true).text)
        assertEquals("a b", richText("*a* b", linkColor = Color.Red).text)
    }

    private class Opened : androidx.compose.ui.platform.UriHandler {
        val urls = ArrayList<String>()
        override fun openUri(uri: String) { urls += uri }
    }

    private fun showLink(opened: Opened, linksOpen: Boolean = true, onTap: () -> Unit = {}, onLongPress: () -> Unit = {}) = compose.setContent {
        FamilyChatTheme {
            androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalUriHandler provides opened) {
                Bubble(msg("m1").copy(body = "https://example.org/a"), selfId = "me", nameOf = { it }, onTap = onTap, onLongPress = onLongPress, onQuote = {}, onReactions = {}, linksOpen = linksOpen)
            }
        }
    }

    @Test fun aTapOnAWebAddressOpensIt() {
        val opened = Opened(); var taps = 0
        showLink(opened, onTap = { taps++ })
        compose.onNodeWithText("https://example.org/a").performTouchInput { click(androidx.compose.ui.geometry.Offset(width / 3f, height / 2f)) }
        compose.waitForIdle()
        assertEquals(listOf("https://example.org/a"), opened.urls)
        assertEquals(0, taps)
    }

    @Test fun aLongPressOnAWebAddressPicksTheMessageAndOpensNothing() {
        val opened = Opened(); var presses = 0
        showLink(opened, onLongPress = { presses++ })
        compose.onNodeWithText("https://example.org/a").performTouchInput { longClick(androidx.compose.ui.geometry.Offset(width / 3f, height / 2f)) }
        compose.waitForIdle()
        assertEquals(1, presses)
        assertEquals(emptyList(), opened.urls)
    }

    @Test fun whileMessagesAreBeingPickedATapOnAWebAddressPicksToo() {
        val opened = Opened(); var taps = 0
        showLink(opened, linksOpen = false, onTap = { taps++ })
        compose.onNodeWithText("https://example.org/a").performTouchInput { click(androidx.compose.ui.geometry.Offset(width / 3f, height / 2f)) }
        compose.waitForIdle()
        assertEquals(1, taps)
        assertEquals(emptyList(), opened.urls)
    }

    @Test fun aMessageIsShownWithoutItsMarks() {
        compose.setContent {
            FamilyChatTheme { Bubble(msg("m1").copy(body = "see you *tomorrow*"), selfId = "me", nameOf = { it }, onTap = {}, onLongPress = {}, onQuote = {}, onReactions = {}) }
        }
        compose.onNodeWithText("see you tomorrow").assertIsDisplayed()
    }

    // ---- the chat list

    @Test fun aChatWithUnsentWordsShowsThemAsADraft() {
        val chat = ChatSummary("bob-id", "Bob", 0, false, msg("m1").copy(body = "the last message"), 0)
        compose.setContent { FamilyChatTheme { ChatRow(chat, "me", emptyMap(), draft = "not sent\nyet") {} } }
        compose.onNodeWithText("Draft:").assertIsDisplayed()
        compose.onNodeWithText("not sent yet").assertIsDisplayed()
        assertEquals(0, compose.onAllNodes(androidx.compose.ui.test.hasText("the last message")).fetchSemanticsNodes().size)
    }

    @Test fun aChatWithoutUnsentWordsShowsItsLastMessageWithoutMarks() {
        val chat = ChatSummary("bob-id", "Bob", 0, false, msg("m1").copy(body = "the _last_ message"), 0)
        compose.setContent { FamilyChatTheme { ChatRow(chat, "me", emptyMap()) {} } }
        compose.onNodeWithText("the last message").assertIsDisplayed()
        assertEquals(0, compose.onAllNodes(androidx.compose.ui.test.hasText("Draft:")).fetchSemanticsNodes().size)
    }

    // ---- message info

    @Test fun infoIsOfferedForOneOwnMessageOnly() {
        val mine = msg("m1", outgoing = true, status = MsgStatus.SENT); val theirs = msg("m2")
        fun info(vararg m: app.familychat.core.msg.ChatMessage) = selectionActions(m.toList(), now = 0, editWindowMs = 1, deleteWindowMs = 1, canSend = true).info
        assertTrue(info(mine))
        assertFalse(info(theirs))
        assertFalse(info(mine, mine.copy(id = "m3")))
        assertFalse(info(mine.copy(deleted = true)))
    }

    @Test fun aGroupsReceiptsAreSortedIntoReadDeliveredAndRemaining() {
        val g = receiptGroups(listOf(
            MemberReceipt("ann", MsgStatus.READ, 10, 20), MemberReceipt("bob", MsgStatus.READ, 10, 30), MemberReceipt("old", MsgStatus.READ, null, null),
            MemberReceipt("cat", MsgStatus.DELIVERED, 15, null), MemberReceipt("dan", MsgStatus.SENT, null, null), MemberReceipt("eve", MsgStatus.PENDING, null, null),
        ))
        assertEquals(listOf("bob", "ann", "old"), g.read.map { it.userId })
        assertEquals(listOf("cat"), g.delivered.map { it.userId })
        assertEquals(listOf("dan", "eve"), g.remaining.map { it.userId })
    }
}
