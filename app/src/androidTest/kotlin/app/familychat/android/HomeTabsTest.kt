package app.familychat.android

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import app.familychat.android.ui.calls.missedSince
import app.familychat.android.ui.home.HomeScreen
import app.familychat.android.ui.theme.FamilyChatTheme
import app.familychat.core.call.CallOutcome
import app.familychat.core.call.CallRecord
import app.familychat.core.msg.ChatMessage
import app.familychat.core.msg.MsgKind
import app.familychat.core.msg.MsgStatus
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Rule
import org.junit.Test
import kotlin.test.assertEquals

/** The start page: chats and calls as two tabs, each saying how much is new. */
class HomeTabsTest {
    @get:Rule val compose = createComposeRule()
    private val container get() = ApplicationProvider.getApplicationContext<FamilyChatApp>().container
    private val peer = "tabs-test-${System.nanoTime()}"

    @After fun tearDown() = runBlocking { container.ready.await(); container.messages.deleteChat(peer) }

    private fun call(id: String, outgoing: Boolean, outcome: CallOutcome, at: Long) =
        ChatMessage(id, peer, outgoing, CallRecord(false, outcome).encode(), at, null, if (outgoing) MsgStatus.SENT else MsgStatus.RECEIVED_READ, MsgKind.CALL)

    private fun show() {
        runBlocking { container.ready.await() }
        compose.setContent { FamilyChatTheme { HomeScreen(isAdmin = false, onOpenChat = {}, onNewChat = {}, onNewGroup = {}, onProfile = {}, onInvite = {}, onSettings = {}, onNewCall = {}) } }
    }

    @Test fun missedCallsAreCountedOnlyAfterTheListWasLastLookedAt() {
        val list = listOf(
            call("a", outgoing = false, CallOutcome.MISSED, 100), call("b", outgoing = false, CallOutcome.MISSED, 200),
            call("c", outgoing = false, CallOutcome.ANSWERED, 300), call("d", outgoing = true, CallOutcome.NO_ANSWER, 400),
            call("e", outgoing = false, CallOutcome.DECLINED, 500),
        )
        assertEquals(2, missedSince(list, 0))
        assertEquals(1, missedSince(list, 100))
        assertEquals(0, missedSince(list, 200))
    }

    @Test fun bothTabsAreReachedByATapAndTheRoundButtonFollows() {
        show()
        compose.onNodeWithText("Chats").assertIsSelected()
        compose.onNodeWithContentDescription("New chat").assertIsDisplayed()
        compose.onNodeWithText("Calls").performClick()
        compose.waitUntil(5000) { compose.onAllNodesWithContentDescription("New call").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Calls").assertIsSelected()
        compose.onNodeWithText("Chats").performClick()
        compose.waitUntil(5000) { compose.onAllNodesWithContentDescription("New chat").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Chats").assertIsSelected()
    }

    @Test fun backOnTheCallsGoesToTheChatsFirst() {
        show()
        compose.onNodeWithText("Calls").performClick()
        compose.waitUntil(5000) { compose.onAllNodesWithContentDescription("New call").fetchSemanticsNodes().isNotEmpty() }
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        compose.waitUntil(5000) { compose.onAllNodesWithContentDescription("New chat").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Chats").assertIsSelected()
    }

    @Test fun lookingAtTheCallsClearsTheirCount() {
        runBlocking { container.ready.await() }
        val at = System.currentTimeMillis() + 86_400_000L   // newer than anything this phone has
        container.calls.callsSeen(at - 1)
        runBlocking { container.messages.insert(call("missed-1", outgoing = false, CallOutcome.MISSED, at)) }
        show()
        compose.waitUntil(5000) { compose.onAllNodesWithContentDescription("1 missed calls").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Calls").performClick()
        compose.waitUntil(5000) { compose.onAllNodesWithContentDescription("1 missed calls").fetchSemanticsNodes().isEmpty() }
        compose.onAllNodesWithContentDescription("1 missed calls").assertCountEquals(0)
        assertEquals(at, container.calls.callsSeenAt.value)
    }
}
