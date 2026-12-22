package app.familychat.android

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.familychat.android.data.ChatPrefsStore
import app.familychat.android.ui.chat.BlockDialog
import app.familychat.android.ui.chat.BlockedBar
import app.familychat.android.ui.chat.BlockedListDialog
import app.familychat.android.ui.chat.ReportDialog
import app.familychat.android.ui.chat.reportText
import app.familychat.android.ui.theme.FamilyChatTheme
import app.familychat.protocol.AttachmentKind
import app.familychat.core.msg.MessageAttachment
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import java.time.ZoneOffset
import java.util.Locale
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Blocking and reporting someone: what the owner is asked and shown, and what a report says. */
class BlockUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun whoIsBlockedIsKeptOnThePhone() = runBlocking<Unit> {
        val t = TestDb()
        try {
            val store = ChatPrefsStore(t.open())
            store.block("bob-id"); store.block("carol-id"); store.block("bob-id")
            assertEquals(setOf("bob-id", "carol-id"), store.blockedNow())
            store.unblock("bob-id")
            assertEquals(listOf("carol-id"), store.blocked().first())
            store.forget("carol-id")
            assertEquals(setOf("carol-id"), store.blockedNow(), "deleting the chat with someone does not unblock them")
        } finally { t.delete() }
    }

    @Test fun inTheChatWithSomeoneBlockedThereIsNoInputBarButAWayBack() {
        var unblocked = 0
        compose.setContent { FamilyChatTheme { BlockedBar { unblocked++ } } }
        compose.onNodeWithText("You blocked this contact.").assertIsDisplayed()
        compose.onNodeWithText("Unblock").performClick()
        assertEquals(1, unblocked)
    }

    @Test fun blockingAsksFirstAndSaysWhatItMeans() {
        var blocked = 0; var dismissed = 0
        compose.setContent { FamilyChatTheme { BlockDialog("Bob", onDismiss = { dismissed++ }) { blocked++ } } }
        compose.onNodeWithText("Block Bob?").assertIsDisplayed()
        compose.onNode(hasText("no longer call you", substring = true)).assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick(); assertEquals(1 to 0, dismissed to blocked)
        compose.onNodeWithText("Block").performClick(); assertEquals(1, blocked)
    }

    @Test fun reportingNamesWhoGetsItAndBlocksAsWellUnlessUnticked() {
        val asked = mutableListOf<Boolean>()
        compose.setContent { FamilyChatTheme { ReportDialog("Bob", "Mum, Dad", onDismiss = {}) { asked += it } } }
        compose.onNodeWithText("Report Bob?").assertIsDisplayed()
        compose.onNode(hasText("administrator (Mum, Dad)", substring = true)).assertIsDisplayed()
        compose.onNodeWithText("Report").performClick()
        compose.onNodeWithText("Block contact and delete chat").performClick()
        compose.onNodeWithText("Report").performClick()
        assertEquals(listOf(true, false), asked)
    }

    @Test fun theListOfBlockedPeopleLetsEachOneBack() {
        val back = mutableListOf<String>()
        compose.setContent { FamilyChatTheme { BlockedListDialog(listOf("bob-id" to "Bob"), onDismiss = {}) { back += it } } }
        compose.onNodeWithText("Bob").assertIsDisplayed()
        compose.onNodeWithText("Unblock").performClick()
        assertEquals(listOf("bob-id"), back)
    }

    @Test fun withNobodyBlockedTheListSaysSo() {
        compose.setContent { FamilyChatTheme { BlockedListDialog(emptyList(), onDismiss = {}) {} } }
        compose.onNodeWithText("Nobody is blocked.").assertIsDisplayed()
    }

    @Test fun aReportSaysWhoItIsAboutAndQuotesTheirMessagesInOrder() {
        val res = ctx().resources
        val photo = MessageAttachment(AttachmentKind.IMAGE, "image/jpeg", "a.jpg", size = 10)
        val text = reportText(res, "Bob", listOf(
            msg("m1").copy(body = "first thing", serverTimestamp = 1_800_000_000_000),
            msg("m2").copy(body = "look at this", attachment = photo),
            msg("m3").copy(body = "", attachment = photo),
            msg("m4").copy(body = "x".repeat(1200))), ZoneOffset.UTC, Locale.US)
        assertTrue(text.startsWith("I am reporting Bob.\n\nTheir last messages to me:"), text.take(80))
        assertTrue(text.indexOf("first thing") in 1 until text.indexOf("[attachment] look at this"))
        assertTrue("2027" in text.substringBefore("first thing"), "each message comes with when it was sent")
        assertTrue(text.contains("\n[attachment]\n\n"), "a picture without words is still named")
        assertTrue(text.endsWith("x".repeat(1000) + "…"), "a very long message is cut")
        assertFalse("x".repeat(1001) in text)
        assertEquals("I am reporting Bob.\n\nThere are no messages from them on my phone.", reportText(res, "Bob", emptyList()))
    }
}
