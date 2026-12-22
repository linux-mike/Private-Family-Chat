package app.familychat.android

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.foundation.layout.width
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import app.familychat.android.ui.chat.ContactConfirmDialog
import app.familychat.android.ui.chat.cleanNumber
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import app.familychat.android.ui.chat.EventEditorDialog
import app.familychat.android.ui.chat.GuestsDialog
import app.familychat.android.ui.chat.PollEditorDialog
import app.familychat.android.ui.chat.ShareAction
import app.familychat.android.ui.chat.ShareBody
import app.familychat.android.ui.chat.VotesDialog
import app.familychat.android.ui.chat.eventTime
import app.familychat.android.ui.chat.selectionActions
import app.familychat.android.ui.theme.FamilyChatTheme
import app.familychat.core.msg.ChatMessage
import app.familychat.protocol.ContactCard
import app.familychat.protocol.Content
import app.familychat.protocol.Event
import app.familychat.protocol.Poll
import app.familychat.protocol.Share
import org.junit.Rule
import org.junit.Test
import java.time.ZoneOffset
import java.util.Locale
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Polls, events and contact cards in a chat: what is shown, and what a tap does. */
class ShareUiTest {
    @get:Rule val compose = createComposeRule()
    private val names = mapOf("me-id" to "You", "bob-id" to "Bob", "carol-id" to "Carol")
    private val START = 1_798_135_200_000   // 24 Dec 2026, 18:00 UTC

    private var held = 0
    private fun show(m: ChatMessage, knows: (String) -> Boolean = { false }, readOnly: Boolean = false, canAnswer: Boolean = true,
                     width: androidx.compose.ui.unit.Dp? = null, fontScale: Float = 1f): MutableList<ShareAction> {
        val done = mutableListOf<ShareAction>()
        compose.setContent {
            FamilyChatTheme {
                val density = androidx.compose.ui.platform.LocalDensity.current
                androidx.compose.runtime.CompositionLocalProvider(
                    androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(density.density, fontScale)) {
                    androidx.compose.foundation.layout.Box(if (width != null) androidx.compose.ui.Modifier.width(width).testTag("card") else androidx.compose.ui.Modifier.testTag("card")) {
                        ShareBody(m, "me-id", { names[it] ?: it }, MaterialTheme.colorScheme.onSurface, MaterialTheme.colorScheme.onSurfaceVariant, knows,
                            onAction = if (readOnly) null else ({ done += it }), canAnswer = canAnswer, onLongPress = { held++ }, zone = ZoneOffset.UTC, locale = Locale.US)
                    }
                }
            }
        }
        return done
    }

    @Test fun aPollShowsItsAnswersWithTheirVotesAndATapVotes() {
        val m = msg("p1").copy(share = Share(poll = Poll("When shall we meet?", listOf("Sat", "Sun", "Never"))), answers = mapOf("bob-id" to "0,1", "carol-id" to "1"))
        val done = show(m)
        compose.onNodeWithText("When shall we meet?").assertIsDisplayed()
        compose.onNodeWithText("Select one or more").assertIsDisplayed()
        compose.onNodeWithTag("votes-0", useUnmergedTree = true).assertIsDisplayed()
        assertEquals(listOf("1", "2", "0"), (0..2).map { i -> compose.onNodeWithTag("votes-$i", useUnmergedTree = true).fetchSemanticsNode().config
            .first { it.key.name == "Text" }.value.let { (it as List<*>).first().toString() } })
        compose.onNodeWithText("Never").performClick()
        assertEquals(listOf<ShareAction>(ShareAction.Vote(2)), done)
    }

    @Test fun ownAnswersAreMarkedAndATapNamesTheAnswerTapped() {
        // which answers that leaves chosen is worked out where the answers are kept: two quick taps both count
        val m = msg("p1").copy(share = Share(poll = Poll("When?", listOf("Sat", "Sun"))), answers = mapOf("me-id" to "0,1"))
        val done = show(m)
        compose.onNodeWithText("Sat").assertIsSelected()
        compose.onNodeWithText("Sun").performClick()
        assertEquals(listOf<ShareAction>(ShareAction.Vote(1)), done)
    }

    @Test fun aPollWithOneAnswerSaysSoAndItsVotesCanBeLookedAt() {
        val m = msg("p1").copy(share = Share(poll = Poll("When?", listOf("Sat", "Sun"), multiple = false)), answers = mapOf("me-id" to "0"))
        val done = show(m)
        compose.onNodeWithText("Select one").assertIsDisplayed()
        compose.onNodeWithText("Sun").performClick()
        compose.onNodeWithText("View votes").performClick()
        assertEquals(listOf(ShareAction.Vote(1), ShareAction.ShowVotes), done)
    }

    @Test fun whileMessagesArePickedACardDoesNothing() {
        val m = msg("p1").copy(share = Share(poll = Poll("When?", listOf("Sat", "Sun"))))
        val done = show(m, readOnly = true)
        compose.onNodeWithText("Sun").performClick()
        assertTrue(done.isEmpty())
    }

    @Test fun whoCanNoLongerWriteInTheChatCanLookButNotAnswer() {
        val poll = msg("p1").copy(share = Share(poll = Poll("When?", listOf("Sat", "Sun"))))
        val done = show(poll, canAnswer = false)
        compose.onNodeWithText("Sun").assert(androidx.compose.ui.test.hasNoClickAction())
        compose.onNodeWithText("View votes").performClick()
        assertEquals(listOf<ShareAction>(ShareAction.ShowVotes), done)
    }

    @Test fun inAClosedChatAnEventTakesNoAnswerAndCannotBeCalledOff() {
        val event = msg("e1", outgoing = true).copy(share = Share(event = Event("Dinner", startsAt = START)))
        val done = show(event, canAnswer = false)
        compose.onNodeWithText("Going").assert(androidx.compose.ui.test.hasNoClickAction())
        assertEquals(0, compose.onAllNodes(androidx.compose.ui.test.hasText("Cancel event")).fetchSemanticsNodes().size)
        compose.onNodeWithText("Add to calendar").performClick()
        assertEquals(listOf<ShareAction>(ShareAction.AddToCalendar), done)
    }

    @Test fun holdingAnAnswerOfAPollPicksTheMessageAndDoesNotVote() {
        val done = show(msg("p1").copy(share = Share(poll = Poll("When?", listOf("Sat", "Sun")))))
        compose.onNodeWithText("Sun").performTouchInput { longClick() }
        assertEquals(1, held)
        assertTrue(done.isEmpty())
    }

    @Test fun onANarrowScreenWithLargeLettersEveryButtonOfACardStaysWhole() {
        val event = msg("e1", outgoing = true).copy(share = Share(event = Event("Dinner", startsAt = START)), answers = mapOf("me-id" to Content.Change.GOING))
        show(event, width = 236.dp, fontScale = 1.5f)
        val edge = compose.onNodeWithTag("card").getUnclippedBoundsInRoot().right
        for (label in listOf("Going", "Maybe", "Can’t go", "Add to calendar", "Cancel event")) {
            val node = compose.onNodeWithText(label, useUnmergedTree = true)
            val b = node.getUnclippedBoundsInRoot()
            assertTrue(b.right <= edge && b.left >= 0.dp, "$label runs out of the card: $b, card ends at $edge")
            val laidOut = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
            node.fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult].action!!.invoke(laidOut)
            val t = laidOut.single()
            // one line, all of it: not broken into a second line that is not shown, and not wider than its place
            assertTrue(!t.multiParagraph.didExceedMaxLines && t.getLineRight(0) - t.getLineLeft(0) <= t.size.width + 0.5f,
                "$label is cut off: ${t.getLineRight(0) - t.getLineLeft(0)} px of letters in ${t.size.width} px, more lines hidden: ${t.multiParagraph.didExceedMaxLines}")
        }
    }

    @Test fun whatCanBeTappedOnACardIsLargeEnoughForAFinger() {
        val event = msg("e1").copy(share = Share(event = Event("Dinner", startsAt = START)), answers = mapOf("bob-id" to Content.Change.GOING))
        show(event)
        for (label in listOf("Going", "Maybe", "Can’t go", "1 going")) compose.onNodeWithText(label).assertHeightIsAtLeast(48.dp)
    }

    @Test fun theNumberAndAddressOfAContactAreLargeEnoughForAFinger() {
        show(msg("c1").copy(share = Share(contact = ContactCard("Anna Example", listOf("+49 170 0000000"), listOf("anna@example.org")))))
        compose.onNodeWithText("+49 170 0000000").assertHeightIsAtLeast(48.dp)
        compose.onNodeWithText("anna@example.org").assertHeightIsAtLeast(48.dp)
    }

    @Test fun aNumberFromTheAddressBookIsTidiedAndOneThatIsNoNumberIsRefused() {
        assertEquals("+49 170 1234567", cleanNumber("+49\u00a0170\u00a01234567"))
        assertEquals("+49 170 1234567", cleanNumber("\u202a+49 170 1234567\u202c"))
        assertEquals("0123456", cleanNumber("٠١٢٣٤٥٦"))
        assertEquals("030 1234", cleanNumber("030 1234 ext. 12"))
        assertEquals(null, cleanNumber("*100#"))
        assertEquals(null, cleanNumber("call me"))
    }

    @Test fun aContactFromTheAddressBookIsShownBeforeItIsSent() {
        // the phone's own picker closes on one tap: a slip must not put someone's number into a chat
        val card = ContactCard("Anna Example", listOf("+49 170 0000000"))
        val sent = mutableListOf<ContactCard>(); var dismissed = 0
        compose.setContent { FamilyChatTheme { ContactConfirmDialog(card, onDismiss = { dismissed++ }) { sent += it } } }
        compose.onNodeWithText("Anna Example").assertIsDisplayed()
        compose.onNodeWithText("+49 170 0000000").assertIsDisplayed()
        compose.onNodeWithText("Send").performClick()
        assertEquals(listOf(card), sent)
        compose.onNodeWithText("Cancel").performClick()
        assertEquals(1, dismissed)
    }

    @Test fun anEventShowsWhenAndWhereAndTakesAnAnswer() {
        val m = msg("e1").copy(share = Share(event = Event("Christmas dinner", "Bring cake", START, START + 3 * 3_600_000, "At home")),
            answers = mapOf("bob-id" to Content.Change.GOING, "carol-id" to Content.Change.MAYBE))
        val done = show(m)
        compose.onNodeWithText("Christmas dinner").assertIsDisplayed()
        compose.onNodeWithText("Dec 24, 2026, 6:00 PM – 9:00 PM").assertIsDisplayed()
        compose.onNodeWithText("At home").assertIsDisplayed()
        compose.onNodeWithText("Bring cake").assertIsDisplayed()
        compose.onNodeWithText("1 going · 1 maybe").performClick()
        compose.onNodeWithText("Going").performClick()
        compose.onNodeWithText("Can’t go").performClick()
        compose.onNodeWithText("Add to calendar").performClick()
        assertEquals(listOf(ShareAction.ShowGuests, ShareAction.Rsvp(Content.Change.GOING), ShareAction.Rsvp(Content.Change.NOT_GOING), ShareAction.AddToCalendar), done)
        assertEquals(0, compose.onAllNodes(androidx.compose.ui.test.hasText("Cancel event")).fetchSemanticsNodes().size, "only its writer can call it off")
    }

    @Test fun tappingOnesOwnAnswerAgainTakesItBackAndTheWriterCanCallTheEventOff() {
        val m = msg("e1", outgoing = true).copy(share = Share(event = Event("Dinner", startsAt = START)), answers = mapOf("me-id" to Content.Change.GOING))
        val done = show(m)
        compose.onNodeWithText("Going").performClick()
        compose.onNodeWithText("Cancel event").performClick()
        assertEquals(listOf(ShareAction.Rsvp(""), ShareAction.CancelEvent), done)
    }

    @Test fun anEventThatIsOffSaysSoAndTakesNoAnswers() {
        show(msg("e1").copy(share = Share(event = Event("Dinner", startsAt = START, cancelled = true))))
        compose.onNodeWithText("Cancelled").assertIsDisplayed()
        assertEquals(0, compose.onAllNodes(androidx.compose.ui.test.hasText("Going")).fetchSemanticsNodes().size)
    }

    @Test fun theTimeOfAnEventIsWrittenAsThePhoneWritesTimes() {
        assertEquals("Dec 24, 2026, 6:00 PM", eventTime(Event("x", startsAt = START), ZoneOffset.UTC, Locale.US))
        assertEquals("Dec 24, 2026, 6:00 PM – Dec 26, 2026, 6:00 PM", eventTime(Event("x", startsAt = START, endsAt = START + 48 * 3_600_000L), ZoneOffset.UTC, Locale.US))
        assertEquals("24.12.2026, 19:00 – 20:30", eventTime(Event("x", startsAt = START, endsAt = START + 90 * 60_000), java.time.ZoneId.of("Europe/Berlin"), Locale.GERMANY))
    }

    @Test fun aContactCardOffersToWriteToAMemberAndToKeepTheNumber() {
        val card = ContactCard("Anna Example", listOf("+49 170 0000000"), userId = "0f8fad5b-d9cb-469f-a165-70867728950e")
        val done = show(msg("c1").copy(share = Share(contact = card)), knows = { it == card.userId })
        compose.onNodeWithText("Anna Example").assertIsDisplayed()
        compose.onNodeWithText("+49 170 0000000").performClick()
        compose.onNodeWithText("Message").performClick()
        compose.onNodeWithText("Add to contacts").performClick()
        assertEquals(listOf(ShareAction.Dial("+49 170 0000000"), ShareAction.Message(card.userId!!), ShareAction.SaveContact), done)
    }

    @Test fun aCardOfSomeoneWhoIsNotAMemberHasNoMessageButton() {
        show(msg("c1").copy(share = Share(contact = ContactCard("Anna Example", listOf("+49 170 0000000")))))
        assertEquals(0, compose.onAllNodes(androidx.compose.ui.test.hasText("Message")).fetchSemanticsNodes().size)
        compose.onNodeWithText("Add to contacts").assertIsDisplayed()
    }

    @Test fun aPollNeedsAQuestionAndTwoAnswersBeforeItCanBeSent() {
        val sent = mutableListOf<Poll>()
        compose.setContent { FamilyChatTheme { PollEditorDialog(onDismiss = {}) { sent += it } } }
        compose.onNodeWithText("Send").assertIsNotEnabled()
        compose.onNodeWithTag("poll-question").performTextInput("Pizza or pasta?")
        compose.onNodeWithTag("poll-option-0").performTextInput("Pizza")
        compose.onNodeWithText("Send").assertIsNotEnabled()
        compose.onNodeWithTag("poll-option-1").performTextInput("Pasta")
        compose.onNodeWithTag("poll-option-2").assertIsDisplayed()   // a new empty line appears for the next answer
        compose.onNodeWithText("Allow multiple answers").performClick()
        compose.onNodeWithText("Send").assertIsEnabled().performClick()
        assertEquals(listOf(Poll("Pizza or pasta?", listOf("Pizza", "Pasta"), multiple = false)), sent)
    }

    private val callLink = app.familychat.protocol.CallLink("3f2a9c1e-5b7d-4e8a-9f01-23456789abcd", video = true)

    @Test fun anEventWithACallSaysSoAndOffersToJoinIt() {
        val done = show(msg("e1").copy(share = Share(event = Event("Family call", startsAt = START, call = callLink.code()))))
        compose.onNodeWithText("Video call").assertIsDisplayed()
        compose.onNodeWithText("Join call").performClick()
        assertEquals(listOf<ShareAction>(ShareAction.JoinCall(callLink)), done)
    }

    @Test fun aVoiceCallOfAnEventIsNamedAsOne() {
        show(msg("e1").copy(share = Share(event = Event("Family call", startsAt = START, call = callLink.copy(video = false).code()))))
        compose.onNodeWithText("Voice call").assertIsDisplayed()
        compose.onNodeWithText("Join call").assertIsDisplayed()
    }

    @Test fun anEventWithoutACallOrOneCalledOffOffersNoCall() {
        show(msg("e1").copy(share = Share(event = Event("Dinner", startsAt = START))))
        assertEquals(0, compose.onAllNodes(androidx.compose.ui.test.hasText("Join call")).fetchSemanticsNodes().size)
        compose.onNodeWithText("Add to calendar").assertIsDisplayed()
    }

    @Test fun theCallOfAnEventThatWasCalledOffCannotBeJoinedFromIt() {
        show(msg("e1").copy(share = Share(event = Event("Family call", startsAt = START, cancelled = true, call = callLink.code()))))
        assertEquals(0, compose.onAllNodes(androidx.compose.ui.test.hasText("Join call")).fetchSemanticsNodes().size)
    }

    @Test fun onANarrowScreenTheCallButtonOfAnEventStaysWhole() {
        show(msg("e1", outgoing = true).copy(share = Share(event = Event("Family call", startsAt = START, call = callLink.code()))), width = 236.dp, fontScale = 1.5f)
        val edge = compose.onNodeWithTag("card").getUnclippedBoundsInRoot().right
        assertTrue(compose.onNodeWithText("Join call").getUnclippedBoundsInRoot().right <= edge, "the button reaches out of the card")
    }

    @Test fun aCallCanBeSetForAnEvent() {
        val sent = mutableListOf<Event>()
        val now = 1_798_000_000_000
        compose.setContent { FamilyChatTheme { EventEditorDialog(onDismiss = {}, now = now, zone = ZoneOffset.UTC) { sent += it } } }
        compose.onNodeWithTag("event-name").performTextInput("Family call")
        compose.onNodeWithTag("event-call-none").assertIsSelected()
        compose.onNodeWithTag("event-call-video").performScrollTo().performClick()
        compose.onNodeWithTag("event-call-video").assertIsSelected()
        compose.onNodeWithText("Send").performClick()
        compose.onNodeWithTag("event-call-voice").performScrollTo().performClick()
        compose.onNodeWithText("Send").performClick()
        compose.onNodeWithTag("event-call-none").performScrollTo().performClick()
        compose.onNodeWithText("Send").performClick()
        assertEquals(listOf(true, false, null), sent.map { it.callLink()?.video })
        assertEquals("", sent[2].call)
        assertEquals(sent[0].callLink()?.roomId, sent[1].callLink()?.roomId, "the call stays the same one while its kind is chosen")
        assertEquals(sent[0], Share(event = sent[0]).sanitized()?.event)
    }

    @Test fun anEventNeedsANameAndStartsInTheFuture() {
        val sent = mutableListOf<Event>()
        val now = 1_798_000_000_000
        compose.setContent { FamilyChatTheme { EventEditorDialog(onDismiss = {}, now = now, zone = ZoneOffset.UTC) { sent += it } } }
        compose.onNodeWithText("Send").assertIsNotEnabled()
        compose.onNodeWithTag("event-name").performTextInput("Birthday")
        compose.onNodeWithTag("event-place").performTextInput("At home")
        compose.onNodeWithText("Send").assertIsEnabled().performClick()
        val e = sent.single()
        assertEquals("Birthday", e.title); assertEquals("At home", e.place)
        assertTrue(e.startsAt > now && e.startsAt - now <= 2 * 3_600_000, "it starts at the next full hour unless another time is chosen")
        assertEquals(0L, e.startsAt % 3_600_000)
        assertEquals(null, e.endsAt)
    }

    @Test fun theVotesAndTheGuestsAreListedByName() {
        val poll = Poll("When?", listOf("Sat", "Sun"))
        compose.setContent { FamilyChatTheme { VotesDialog(poll, mapOf("bob-id" to "0,1", "me-id" to "1"), { names[it] ?: it }) {} } }
        compose.onNodeWithText("Sat · 1").assertIsDisplayed()
        compose.onNodeWithText("Sun · 2").assertIsDisplayed()
        compose.onNodeWithText("You").assertIsDisplayed()
    }

    @Test fun theGuestsOfAnEventAreListedByTheirAnswer() {
        compose.setContent { FamilyChatTheme { GuestsDialog(mapOf("bob-id" to Content.Change.GOING, "carol-id" to Content.Change.NOT_GOING), { names[it] ?: it }) {} } }
        compose.onNodeWithText("Going · 1").assertIsDisplayed()
        compose.onNodeWithText("Bob").assertIsDisplayed()
        compose.onNodeWithText("Can’t go · 1").assertIsDisplayed()
        compose.onNodeWithText("Carol").assertIsDisplayed()
    }

    @Test fun theChatListAndANotificationNameAShareInOneLine() {
        val ctx = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        fun line(share: Share) = app.familychat.android.ui.common.previewText(ctx, msg("s", body = app.familychat.core.msg.shareWords(share, ZoneOffset.UTC)).copy(share = share))
        assertEquals("📊 When?", line(Share(poll = Poll("When?", listOf("Sat", "Sun")))))
        assertEquals("📅 Dinner", line(Share(event = Event("Dinner", "Bring cake", START, place = "At home"))))
        assertEquals("👤 Anna Example", line(Share(contact = ContactCard("Anna Example", listOf("+49 170 0000000")))))
    }

    @Test fun aPersonsPageOffersToShareTheirContact() {
        val done = mutableListOf<String>()
        compose.setContent { FamilyChatTheme { androidx.compose.foundation.layout.Column {
            app.familychat.android.ui.members.ContactButtons(removed = false, onMessage = { done += "message" }, onMedia = { done += "media" }, onShare = { done += "share" })
        } } }
        compose.onNodeWithText("Share contact").performClick()
        assertEquals(listOf("share"), done)
    }

    @Test fun someoneWhoWasRemovedCannotBeSharedOrWrittenTo() {
        compose.setContent { FamilyChatTheme { androidx.compose.foundation.layout.Column {
            app.familychat.android.ui.members.ContactButtons(removed = true, onMessage = {}, onMedia = {}, onShare = {})
        } } }
        assertEquals(0, compose.onAllNodes(androidx.compose.ui.test.hasText("Share contact")).fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodes(androidx.compose.ui.test.hasText("Message")).fetchSemanticsNodes().size)
        compose.onNodeWithText("Media and files").assertIsDisplayed()
    }

    @Test fun aPollOrAnEventCannotBePassedOnOrEditedAndAContactCanBePassedOn() {
        fun actions(m: ChatMessage) = selectionActions(listOf(m), now = 0, editWindowMs = 10_000_000, deleteWindowMs = 10_000_000, canSend = true)
        val poll = msg("p", outgoing = true).copy(share = Share(poll = Poll("q", listOf("a", "b"))))
        val event = msg("e", outgoing = true).copy(share = Share(event = Event("x", startsAt = START)))
        val card = msg("c", outgoing = true).copy(share = Share(contact = ContactCard("Anna")))
        assertFalse(actions(poll).forward); assertFalse(actions(poll).edit); assertTrue(actions(poll).deleteForEveryone)
        assertFalse(actions(event).forward); assertFalse(actions(event).edit)
        assertTrue(actions(card).forward); assertFalse(actions(card).edit)
        assertTrue(actions(msg("t", outgoing = true)).edit)
    }
}
