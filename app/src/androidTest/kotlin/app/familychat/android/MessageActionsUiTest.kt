package app.familychat.android

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeRight
import app.familychat.android.ui.chat.Bubble
import app.familychat.android.ui.chat.ReplyBar
import app.familychat.android.ui.chat.SwipeToReply
import app.familychat.android.ui.chat.reactionChips
import app.familychat.android.ui.chat.selectionActions
import app.familychat.android.ui.common.previewText
import app.familychat.android.ui.theme.FamilyChatTheme
import app.familychat.core.msg.ChatMessage
import app.familychat.core.msg.MessageAttachment
import app.familychat.core.msg.MsgStatus
import app.familychat.protocol.AttachmentKind
import app.familychat.protocol.Quote
import org.junit.Rule
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What a message shows of what happened to it, and what can be done with the messages that are picked. */
class MessageActionsUiTest {
    @get:Rule val compose = createComposeRule()
    private val now = 1_700_000_000_000
    private val names = mapOf("me" to "You", "anna" to "Anna", "ben" to "Ben")
    private fun text(id: String, outgoing: Boolean = false, body: String = "Hello", sentAt: Long = now - 60_000, status: MsgStatus = if (outgoing) MsgStatus.DELIVERED else MsgStatus.RECEIVED) =
        ChatMessage(id, "anna", outgoing, body, sentAt, null, status)
    private val voice = MessageAttachment(AttachmentKind.VOICE, "audio/mp4", size = 10, durationMs = 3000, localPath = "/x/a.m4a")
    private val photo = MessageAttachment(AttachmentKind.IMAGE, "image/jpeg", size = 10)

    private fun show(m: ChatMessage, onQuote: () -> Unit = {}, onReactions: () -> Unit = {}) = compose.setContent {
        FamilyChatTheme { Bubble(m, selfId = "me", nameOf = { names[it] ?: "Unknown" }, onTap = {}, onLongPress = {}, onQuote = onQuote, onReactions = onReactions) }
    }
    private fun actions(vararg m: ChatMessage, canSend: Boolean = true) = selectionActions(m.toList(), now, editWindowMs = 15 * 60_000L, deleteWindowMs = 60 * 3600_000L, canSend = canSend)

    // ---- what a bubble shows

    @Test fun aMessageThatWasTakenBackSaysSoAndShowsNothingElse() {
        show(text("m1", body = "").copy(deleted = true))
        compose.onNodeWithText("This message was deleted").assertIsDisplayed()
    }

    @Test fun onesOwnDeletedMessageSaysWhoDeletedIt() {
        show(text("m1", outgoing = true, body = "").copy(deleted = true))
        compose.onNodeWithText("You deleted this message").assertIsDisplayed()
    }

    @Test fun anEditedAndAForwardedMessageAreMarked() {
        show(text("m1").copy(editedAt = now, forwarded = true, starred = true))
        compose.onNodeWithText("Hello").assertIsDisplayed()
        compose.onNodeWithText("Edited").assertIsDisplayed()
        compose.onNodeWithText("Forwarded").assertIsDisplayed()
        compose.onNodeWithContentDescription("Starred").assertIsDisplayed()
    }

    @Test fun aReplyShowsWhatItAnswersAndWhoWroteThat() {
        var tapped = 0
        show(text("m2", body = "Yes!").copy(replyTo = Quote("m1", "ben", "Shall we go?")), onQuote = { tapped++ })
        compose.onNodeWithText("Ben").assertIsDisplayed()
        compose.onNodeWithText("Shall we go?").assertIsDisplayed()
        compose.onNodeWithText("Yes!").assertIsDisplayed()
        compose.onNodeWithText("Shall we go?").performClick()
        assertEquals(1, tapped)
    }

    @Test fun anAnswerToAStatusSaysThatItWasOne() {
        show(text("m2", body = "Lovely!").copy(replyTo = Quote("s1", "anna", "The lake today", story = true)))
        compose.onNodeWithText("Anna · Status").assertIsDisplayed()
        compose.onNodeWithText("The lake today").assertIsDisplayed()
    }

    @Test fun aReplyToOnesOwnPhotoSaysYouAndPhoto() {
        show(text("m2", body = "Nice").copy(replyTo = Quote("m1", "me", "", "IMAGE")))
        compose.onNodeWithText("You").assertIsDisplayed()
        compose.onNodeWithText("Photo").assertIsDisplayed()
    }

    @Test fun reactionsSitUnderTheMessageWithTheirNumber() {
        var opened = 0
        show(text("m1").copy(reactions = mapOf("anna" to "❤️", "ben" to "❤️", "me" to "👍")), onReactions = { opened++ })
        compose.onNodeWithContentDescription("3 reactions").assertIsDisplayed().performClick()
        assertEquals(1, opened)
    }

    @Test fun reactionsAreCountedMostUsedFirst() {
        assertEquals(listOf("❤️" to 2, "👍" to 1), reactionChips(mapOf("a" to "👍", "b" to "❤️", "c" to "❤️")))
        assertEquals(emptyList(), reactionChips(emptyMap()))
    }

    @Test fun listAndNotificationSayThatAMessageWasDeleted() {
        assertEquals("This message was deleted", previewText(ctx(), text("m1", body = "").copy(deleted = true)))
        assertEquals("You deleted this message", previewText(ctx(), text("m1", outgoing = true, body = "").copy(deleted = true)))
    }

    // ---- answering by swiping, and the bar that shows what is being answered

    @Test fun swipingAMessageToTheRightAnswersIt() {
        var replies = 0
        compose.setContent { FamilyChatTheme { SwipeToReply(enabled = true, onReply = { replies++ }) { Text("swipe me", Modifier.fillMaxWidth()) } } }
        compose.onNodeWithText("swipe me").performTouchInput { swipeRight() }
        compose.waitForIdle()
        assertEquals(1, replies)
    }

    @Test fun aMessageThatCannotBeAnsweredDoesNotMove() {
        var replies = 0
        compose.setContent { FamilyChatTheme { SwipeToReply(enabled = false, onReply = { replies++ }) { Text("swipe me", Modifier.fillMaxWidth()) } } }
        compose.onNodeWithText("swipe me").performTouchInput { swipeRight() }
        compose.waitForIdle()
        assertEquals(0, replies)
    }

    @Test fun theBarAboveTheKeyboardShowsWhatIsBeingAnsweredAndCanBeClosed() {
        var closed = 0
        compose.setContent { FamilyChatTheme { ReplyBar(title = "Ben", text = "Shall we go?", editing = false, onClose = { closed++ }) } }
        compose.onNodeWithText("Ben").assertIsDisplayed()
        compose.onNodeWithText("Shall we go?").assertIsDisplayed()
        compose.onNodeWithContentDescription("Cancel").performClick()
        assertEquals(1, closed)
    }

    // ---- what can be done with the picked messages

    @Test fun someoneElsesMessageCanBeAnsweredReactedToCopiedForwardedAndStarred() {
        val a = actions(text("m1"))
        assertTrue(a.reply && a.react && a.copy && a.forward && a.star)
        assertFalse(a.edit); assertFalse(a.deleteForEveryone); assertFalse(a.unstar)
    }

    @Test fun onesOwnFreshMessageCanBeEditedAndTakenBack() {
        val a = actions(text("m1", outgoing = true))
        assertTrue(a.edit); assertTrue(a.deleteForEveryone)
    }

    @Test fun editingEndsAfterAQuarterOfAnHourAndTakingBackAfterSixtyHours() {
        val older = actions(text("m1", outgoing = true, sentAt = now - 16 * 60_000))
        assertFalse(older.edit); assertTrue(older.deleteForEveryone)
        val old = actions(text("m1", outgoing = true, sentAt = now - 61 * 3600_000L))
        assertFalse(old.edit); assertFalse(old.deleteForEveryone)
    }

    @Test fun aVoiceMessageHasNoTextToEditOrCopy() {
        val a = actions(text("m1", outgoing = true, body = "").copy(attachment = voice))
        assertFalse(a.edit); assertFalse(a.copy); assertTrue(a.forward); assertTrue(a.deleteForEveryone)
    }

    @Test fun aFileThatIsNotOnThePhoneYetCannotBeForwarded() {
        assertFalse(actions(text("m1", body = "").copy(attachment = photo)).forward)
    }

    @Test fun aDeletedMessageCanOnlyBeRemovedFromThisPhone() {
        val a = actions(text("m1", outgoing = true, body = "").copy(deleted = true))
        assertFalse(a.reply || a.react || a.copy || a.forward || a.star || a.edit || a.deleteForEveryone)
    }

    @Test fun severalMessagesCanBeStarredCopiedForwardedAndDeletedTogether() {
        val a = actions(text("m1", outgoing = true), text("m2", outgoing = true))
        assertFalse(a.reply); assertFalse(a.react); assertFalse(a.edit)
        assertTrue(a.copy && a.forward && a.star && a.deleteForEveryone)
        assertFalse(actions(text("m1", outgoing = true), text("m2")).deleteForEveryone)   // one of them is not mine
    }

    @Test fun messagesThatAreAllStarredOfferToTakeTheStarAway() {
        val a = actions(text("m1").copy(starred = true), text("m2").copy(starred = true))
        assertTrue(a.unstar); assertFalse(a.star)
        assertTrue(actions(text("m1").copy(starred = true), text("m2")).star)
    }

    @Test fun inAChatOneCanNoLongerWriteToNothingIsSentButTheRestStays() {
        val a = actions(text("m1", outgoing = true), canSend = false)
        assertFalse(a.reply || a.react || a.edit || a.deleteForEveryone)
        assertTrue(a.copy && a.forward && a.star)
    }
}
