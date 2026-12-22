package app.familychat.android

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.familychat.android.data.RoomMessageStore
import app.familychat.android.ui.chat.Bubble
import app.familychat.android.ui.chat.PinDialog
import app.familychat.android.ui.chat.PinnedBar
import app.familychat.android.ui.chat.pinNoteText
import app.familychat.android.ui.chat.selectionActions
import app.familychat.android.ui.theme.FamilyChatTheme
import app.familychat.core.msg.MsgKind
import app.familychat.core.msg.pinnedMessages
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Rule
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Messages pinned to the top of a chat: kept with the message, shown in a bar, offered in the menu. */
class PinTest {
    @get:Rule val compose = createComposeRule()
    private val t = TestDb()
    @After fun tearDown() { t.delete() }
    private val day = 24 * 3600_000L
    private val now get() = System.currentTimeMillis()

    @Test fun aMessageKeepsItsPinAndTheChatKnowsItsPinnedMessages() = runBlocking {
        val db = t.open()
        val store = RoomMessageStore(db)
        store.insert(msg("m1", body = "Dinner on Sunday"))
        store.insert(msg("m2", body = "not pinned"))
        store.insert(msg("m3", body = "Wifi password on the fridge"))
        assertTrue(store.update("bob-id", false, "m1") { it.copy(pinnedUntil = now + day, pinnedAt = 10) })
        assertTrue(store.update("bob-id", false, "m3") { it.copy(pinnedUntil = now + day, pinnedAt = 20) })
        assertEquals(setOf("m1", "m3"), store.pinned("bob-id").map { it.id }.toSet())
        assertEquals(emptyList(), store.pinned("someone-else"))
        // as the chat screen reads it: the one pinned last comes first
        assertEquals(listOf("Wifi password on the fridge", "Dinner on Sunday"), pinnedMessages(store.messages("bob-id").first(), now).map { it.body })
        // taking the pin off keeps when that was decided
        store.update("bob-id", false, "m1") { it.copy(pinnedUntil = null, pinnedAt = 30) }
        val off = store.message("bob-id", false, "m1")!!
        assertNull(off.pinnedUntil); assertEquals(30L, off.pinnedAt)
        assertEquals(listOf("m3"), store.pinned("bob-id").map { it.id })
        db.close()
    }

    @Test fun theLineThatSaysWhoPinnedIsKeptAndDoesNotCountAsAMessage() = runBlocking {
        val db = t.open()
        val store = RoomMessageStore(db)
        store.insert(msg("m1", body = "Dinner on Sunday"))
        store.insert(msg("pin-1", body = "m1").copy(kind = MsgKind.PIN_NOTE, status = app.familychat.core.msg.MsgStatus.RECEIVED_READ))
        assertEquals(listOf(MsgKind.TEXT, MsgKind.PIN_NOTE), store.messages("bob-id").first().map { it.kind })
        assertEquals(1, store.chats().first().single().unreadCount, "the message is unread, the line is not counted")
        assertEquals("Bob pinned a message", pinNoteText(ctx(), store.messages("bob-id").first().last()) { "Bob" })
        assertEquals("You pinned a message", pinNoteText(ctx(), msg("pin-2", outgoing = true, body = "m1").copy(kind = MsgKind.PIN_NOTE)) { "Bob" })
        db.close()
    }

    @Test fun oneMessageCanBePinnedAndAPinnedOneUnpinned() {
        val plain = msg("m1", body = "hello")
        val pinned = msg("m2", body = "kept").copy(pinnedUntil = now + day, pinnedAt = 1)
        val over = msg("m3", body = "was").copy(pinnedUntil = now - 1, pinnedAt = 1)
        fun actions(vararg m: app.familychat.core.msg.ChatMessage, canSend: Boolean = true) = selectionActions(m.toList(), now, 1, 1, canSend)
        assertEquals(true to false, actions(plain).let { it.pin to it.unpin })
        assertEquals(false to true, actions(pinned).let { it.pin to it.unpin })
        assertEquals(true to false, actions(over).let { it.pin to it.unpin })
        assertEquals(false to false, actions(plain, pinned).let { it.pin to it.unpin })
        assertEquals(false to false, actions(plain, canSend = false).let { it.pin to it.unpin })
        assertEquals(false to false, actions(plain.copy(deleted = true)).let { it.pin to it.unpin })
    }

    @Test fun theBarShowsOnePinAtATimeAndATapLeadsToIt() {
        val pins = listOf(msg("m3", body = "Wifi password on the fridge"), msg("m1", body = "Dinner on Sunday"))
        val tapped = ArrayList<String>()
        var index = 0
        compose.setContent { FamilyChatTheme { PinnedBar(pins, index) { tapped += it.id } } }
        compose.onNodeWithText("Pinned message 1 of 2").assertIsDisplayed()
        compose.onNodeWithText("Wifi password on the fridge").assertIsDisplayed().performClick()
        assertEquals(listOf("m3"), tapped)
    }

    @Test fun aSinglePinIsNotCountedAndAnIndexPastTheEndShowsTheLast() {
        compose.setContent { FamilyChatTheme { PinnedBar(listOf(msg("m1", body = "Dinner on Sunday")), 5) {} } }
        compose.onNodeWithText("Pinned message").assertIsDisplayed()
        compose.onNodeWithText("Dinner on Sunday").assertIsDisplayed()
    }

    @Test fun pinningAsksHowLongSevenDaysFirstAndSaysWhenTheOldestMakesRoom() {
        var picked = 0L
        compose.setContent { FamilyChatTheme { PinDialog(replaces = true, onDismiss = {}) { picked = it } } }
        compose.onNodeWithText("7 days").assertIsDisplayed()
        compose.onNode(hasText("7 days").and(androidx.compose.ui.test.isSelectable()), useUnmergedTree = false).assertIsSelected()
        compose.onNodeWithText("This chat already has three pinned messages. The oldest one makes room.").assertIsDisplayed()
        compose.onNodeWithText("24 hours").performClick()
        compose.onNodeWithText("Pin").performClick()
        assertEquals(day, picked)
    }

    @Test fun aPinnedMessageCarriesAPinInItsBubbleAndOneWhosePinRanOutDoesNot() {
        var m = msg("m1", body = "Dinner on Sunday").copy(pinnedUntil = now + day, pinnedAt = 1)
        compose.setContent { FamilyChatTheme { Bubble(m, selfId = "me", nameOf = { it }, onTap = {}, onLongPress = {}, onQuote = {}, onReactions = {}) } }
        compose.onNodeWithContentDescription("Pinned").assertIsDisplayed()
    }

    @Test fun aBubbleWhosePinRanOutShowsNoPin() {
        val m = msg("m1", body = "Dinner on Sunday").copy(pinnedUntil = now - 1000, pinnedAt = 1)
        compose.setContent { FamilyChatTheme { Bubble(m, selfId = "me", nameOf = { it }, onTap = {}, onLongPress = {}, onQuote = {}, onReactions = {}) } }
        compose.onNodeWithText("Dinner on Sunday").assertIsDisplayed()
        assertFalse(compose.onAllNodes(androidx.compose.ui.test.hasContentDescription("Pinned")).fetchSemanticsNodes().isNotEmpty())
    }
}
