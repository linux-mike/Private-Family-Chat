package app.familychat.android

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.familychat.android.data.RoomMessageStore
import app.familychat.android.ui.chat.ClearChatDialog
import app.familychat.android.ui.theme.FamilyChatTheme
import app.familychat.core.msg.MsgKind
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** "Clear chat": the messages go from this phone, the chat stays in the list. */
class ClearChatTest {
    @get:Rule val compose = createComposeRule()
    private val t = TestDb()
    private lateinit var store: RoomMessageStore

    @Before fun setUp() = runBlocking {
        store = RoomMessageStore(t.open())
        store.insert(msg("m1")); store.insert(msg("m2", outgoing = true)); store.insert(msg("m3"))
        store.update("bob-id", false, "m1") { it.copy(starred = true) }
        store.insert(msg("c1", peer = "carol-id"))
        Unit
    }
    @After fun tearDown() { t.delete() }

    @Test fun theChatIsEmptiedButStaysInTheListWhereItWas() = runBlocking {
        store.clearChat("bob-id", keepStarred = false)
        assertEquals(emptyList(), store.messages("bob-id").first().map { it.id })
        val chats = store.chats().first()
        assertEquals(listOf("carol-id", "bob-id"), chats.map { it.peerUserId }, "still there, and where it was: emptying a chat is no news in it")
        assertEquals(MsgKind.CLEARED, chats.last().lastMessage?.kind)
        assertEquals(msg("m3").sentAt, chats.last().lastMessage?.sentAt, "with the time of what was last in it")
        assertEquals(0, chats.last().unreadCount)
        assertEquals(listOf("c1"), store.messages("carol-id").first().map { it.id }, "no other chat is touched")
    }

    @Test fun starredMessagesStayUnlessTheyAreToGoToo() = runBlocking {
        store.clearChat("bob-id", keepStarred = true)
        assertEquals(listOf("m1"), store.messages("bob-id").first().map { it.id })
        assertEquals(listOf("carol-id", "bob-id"), store.chats().first().map { it.peerUserId })
        assertEquals("m1", store.chats().first().last().lastMessage?.id, "what stays is what the list shows")
        assertEquals(listOf("m1"), store.starred().first().map { it.id })
        store.clearChat("bob-id", keepStarred = false)
        assertEquals(emptyList(), store.starred().first().map { it.id })
    }

    @Test fun clearingTwiceLeavesOneLineBehindAndANewMessageComesAfterIt() = runBlocking {
        store.clearChat("bob-id", keepStarred = false); store.clearChat("bob-id", keepStarred = false)
        store.insert(msg("m9"))
        assertEquals(listOf("m9"), store.messages("bob-id").first().map { it.id })
        assertEquals("m9", store.chats().first().first().lastMessage?.id)
    }

    @Test fun theDialogKeepsStarredMessagesUnlessTicked() {
        var asked: Boolean? = null
        compose.setContent { FamilyChatTheme { ClearChatDialog(onDismiss = {}) { asked = it } } }
        compose.onNodeWithText("Clear").performClick()
        assertEquals(false, asked)
        compose.onNodeWithText("Also delete starred messages").assertIsDisplayed().performClick()
        compose.onNodeWithText("Clear").performClick()
        assertEquals(true, asked)
    }
}
