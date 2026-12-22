package app.familychat.android

import androidx.compose.material3.Text
import androidx.compose.foundation.layout.Row
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import app.familychat.android.data.ChatListInfo
import app.familychat.android.data.ChatSummary
import app.familychat.android.ui.chats.ChatListContent
import app.familychat.android.ui.chats.ChatRow
import app.familychat.android.ui.chats.ListDraft
import app.familychat.android.ui.chats.ListEditorDialog
import app.familychat.android.ui.chats.MuteDialog
import app.familychat.android.ui.chats.SelectionActions
import app.familychat.android.ui.chats.SelectionButtons
import app.familychat.android.ui.chats.listed
import app.familychat.android.ui.chats.selectionState
import app.familychat.android.ui.theme.FamilyChatTheme
import app.familychat.core.chats.ChatFilter
import app.familychat.core.chats.ChatPrefs
import app.familychat.core.chats.FAVOURITES
import app.familychat.core.chats.MUTED_ALWAYS
import app.familychat.core.chats.Mute
import app.familychat.core.chats.arrange
import org.junit.Rule
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The chat list with what its owner set: pins, mutes, the archive, filters, and what can be done with picked chats. */
class ChatListUiTest {
    @get:Rule val compose = createComposeRule()
    private val now = 1_000_000L
    private fun chat(id: String, name: String, unread: Int = 0, group: Boolean = false) =
        ChatSummary(id, name, 0, false, msg("m-$id", peer = id).copy(body = "last of $name"), unread, isGroup = group)
    private val chats = listOf(chat("bob-id", "Bob"), chat("carol-id", "Carol", unread = 2), chat("g:1", "Family", group = true), chat("dave-id", "Dave"))
    private fun gone(text: String) = assertEquals(0, compose.onAllNodes(hasText(text)).fetchSemanticsNodes().size, text)

    private class Seen { var filter: ChatFilter? = null; var clicked = ""; var held = ""; var archive = 0; var newList = 0; var edited: ChatListInfo? = null }
    private fun show(prefs: Map<String, ChatPrefs> = emptyMap(), lists: Map<String, Set<String>> = emptyMap(), filter: ChatFilter = ChatFilter.All,
                     own: List<ChatListInfo> = emptyList(), archivedView: Boolean = false, selected: Set<String> = emptySet()): Seen {
        val seen = Seen()
        compose.setContent { FamilyChatTheme {
            ChatListContent(arrange(listed(chats, prefs, lists), filter), filter, own, archivedView, selected, "me", emptyMap(), emptyMap(), now = now,
                onFilter = { seen.filter = it }, onNewList = { seen.newList++ }, onEditList = { seen.edited = it },
                onClick = { seen.clicked = it }, onLongClick = { seen.held = it }, onOpenArchived = { seen.archive++ })
        } }
        return seen
    }

    @Test fun aRowShowsThatItsChatIsPinnedMutedOrMarkedUnread() {
        compose.setContent { FamilyChatTheme { ChatRow(chats[0], "me", emptyMap(), prefs = ChatPrefs(pinnedAt = 5, mutedUntil = MUTED_ALWAYS, markedUnread = true), now = now) {} } }
        compose.onNodeWithContentDescription("Pinned").assertIsDisplayed()
        compose.onNodeWithContentDescription("Muted").assertIsDisplayed()
        compose.onNodeWithContentDescription("Marked as unread").assertIsDisplayed()
    }

    @Test fun aRowWithNothingSetShowsNoneOfItAndAMuteThatRanOutIsGone() {
        compose.setContent { FamilyChatTheme { Row { ChatRow(chats[0], "me", emptyMap(), prefs = ChatPrefs(mutedUntil = now - 1), now = now) {} } } }
        compose.onNodeWithText("Bob").assertIsDisplayed()
        for (mark in listOf("Pinned", "Muted", "Marked as unread")) assertEquals(0, compose.onAllNodes(androidx.compose.ui.test.hasContentDescription(mark)).fetchSemanticsNodes().size, mark)
    }

    @Test fun aTapOpensAndHoldingPicks() {
        val seen = show(selected = setOf("carol-id"))
        compose.onNodeWithText("Bob").performClick()
        assertEquals("bob-id", seen.clicked)
        compose.onNodeWithText("Dave").performTouchInput { longClick() }
        assertEquals("dave-id", seen.held)
        compose.onNode(hasText("Carol") and androidx.compose.ui.test.isSelected(), useUnmergedTree = false).assertIsSelected()
    }

    @Test fun theFiltersNarrowTheListAndOwnListsAreAmongThem() {
        val family = ChatListInfo("l1", "Close family")
        val seen = show(own = listOf(family))
        for (name in listOf("All", "Unread", "Favourites", "Groups", "Close family")) compose.onNodeWithContentDescription(name).assertIsDisplayed()
        compose.onNodeWithContentDescription("Unread").performClick(); assertEquals(ChatFilter.Unread, seen.filter)
        compose.onNodeWithContentDescription("Favourites").performClick(); assertEquals(ChatFilter.InList(FAVOURITES), seen.filter)
        compose.onNodeWithContentDescription("Close family").performClick(); assertEquals(ChatFilter.InList("l1"), seen.filter)
        compose.onNodeWithContentDescription("Close family").performTouchInput { longClick() }; assertEquals(family, seen.edited)
        compose.onNodeWithContentDescription("New list").performScrollTo().performClick(); assertEquals(1, seen.newList)   // at the end of a row that scrolls sideways
    }

    @Test fun underUnreadOnlyChatsWithSomethingUnreadAreShown() {
        show(prefs = mapOf("dave-id" to ChatPrefs(markedUnread = true)), filter = ChatFilter.Unread)
        compose.onNodeWithText("Carol").assertIsDisplayed(); compose.onNodeWithText("Dave").assertIsDisplayed()
        gone("Bob"); gone("Family")
    }

    @Test fun aFilterWithNothingInItSaysSo() {
        compose.setContent { FamilyChatTheme {
            ChatListContent(arrange(listed(listOf(chats[0]), emptyMap(), emptyMap()), ChatFilter.Unread), ChatFilter.Unread, emptyList(), false, emptySet(), "me", emptyMap(), emptyMap(), now = now)
        } }
        compose.onNodeWithText("No unread chats").assertIsDisplayed()
    }

    @Test fun archivedChatsAreOutOfTheListBehindOneRowThatLeadsToThem() {
        val seen = show(prefs = mapOf("carol-id" to ChatPrefs(archived = true), "dave-id" to ChatPrefs(archived = true)))
        gone("Carol"); gone("Dave")
        compose.onNodeWithText("Bob").assertIsDisplayed()
        compose.onNodeWithContentDescription("1 archived chats with new messages").assertIsDisplayed()
        compose.onNodeWithText("Archived").performClick()
        assertEquals(1, seen.archive)
    }

    @Test fun theArchiveShowsOnlyWhatIsArchivedAndNoFilters() {
        show(prefs = mapOf("carol-id" to ChatPrefs(archived = true)), archivedView = true)
        compose.onNodeWithText("Carol").assertIsDisplayed()
        gone("Bob"); gone("Archived")
        assertEquals(0, compose.onAllNodes(androidx.compose.ui.test.hasContentDescription("Unread")).fetchSemanticsNodes().size)
    }

    @Test fun pinnedChatsComeFirst() {
        show(prefs = mapOf("dave-id" to ChatPrefs(pinnedAt = 9)))
        val top = { name: String -> compose.onNodeWithText(name).fetchSemanticsNode().boundsInRoot.top }
        assertTrue(top("Dave") < top("Bob"), "the pinned chat is above the one with the newest message")
    }

    // ---- what can be done with picked chats

    private fun state(vararg picked: String, prefs: Map<String, ChatPrefs> = emptyMap(), lists: Map<String, Set<String>> = emptyMap()) =
        selectionState(listed(chats, prefs, lists).filter { it.id in picked }, now)

    @Test fun theButtonsSayWhatTheyWillDo() {
        val fresh = state("bob-id", "dave-id", prefs = mapOf("bob-id" to ChatPrefs(pinnedAt = 1, mutedUntil = MUTED_ALWAYS)))
        assertFalse(fresh.allPinned || fresh.allMuted || fresh.allArchived || fresh.anyUnread || fresh.allFavourite)
        val done = state("bob-id", prefs = mapOf("bob-id" to ChatPrefs(pinnedAt = 1, mutedUntil = MUTED_ALWAYS, markedUnread = true)), lists = mapOf("bob-id" to setOf(FAVOURITES)))
        assertTrue(done.allPinned && done.allMuted && done.anyUnread && done.allFavourite && !done.allArchived)
        assertTrue(state("carol-id").anyUnread)
        assertFalse(state("bob-id", prefs = mapOf("bob-id" to ChatPrefs(mutedUntil = now - 1))).allMuted, "a mute that ran out is none")
    }

    @Test fun forChatsWithNothingSetTheBarOffersToPinMuteArchiveAndMore() {
        val did = mutableListOf<String>()
        compose.setContent { FamilyChatTheme { Row { SelectionButtons(state("bob-id"), SelectionActions(pin = { did += "pin $it" }, delete = { did += "delete" }, mute = { did += "mute $it" },
            archive = { did += "archive $it" }, markUnread = { did += "unread $it" }, favourite = { did += "fav $it" }, addToList = { did += "list" }, selectAll = { did += "all" })) } } }
        compose.onNodeWithContentDescription("Pin chat").performClick()
        compose.onNodeWithContentDescription("Delete chat").performClick()
        compose.onNodeWithContentDescription("Mute").performClick()
        compose.onNodeWithContentDescription("Archive").performClick()
        for (item in listOf("Mark as unread", "Add to favourites", "Add to list", "Select all")) { compose.onNodeWithContentDescription("Menu").performClick(); compose.onNodeWithText(item).performClick() }
        assertEquals(listOf("pin true", "delete", "mute true", "archive true", "unread true", "fav true", "list", "all"), did)
    }

    @Test fun forChatsThatHaveItAllTheBarOffersToTakeItOff() {
        val did = mutableListOf<String>()
        val all = state("bob-id", prefs = mapOf("bob-id" to ChatPrefs(pinnedAt = 1, mutedUntil = MUTED_ALWAYS, markedUnread = true)), lists = mapOf("bob-id" to setOf(FAVOURITES)))
        compose.setContent { FamilyChatTheme { Row { SelectionButtons(all, SelectionActions(pin = { did += "pin $it" }, mute = { did += "mute $it" }, markUnread = { did += "unread $it" }, favourite = { did += "fav $it" })) } } }
        compose.onNodeWithContentDescription("Unpin chat").performClick()
        compose.onNodeWithContentDescription("Unmute").performClick()
        for (item in listOf("Mark as read", "Remove from favourites")) { compose.onNodeWithContentDescription("Menu").performClick(); compose.onNodeWithText(item).performClick() }
        assertEquals(listOf("pin false", "mute false", "unread false", "fav false"), did)
    }

    @Test fun anArchivedChatCanBeTakenOutButNotPinned() {
        val did = mutableListOf<String>()
        compose.setContent { FamilyChatTheme { Row { SelectionButtons(state("bob-id", prefs = mapOf("bob-id" to ChatPrefs(archived = true))), SelectionActions(archive = { did += "archive $it" })) } } }
        compose.onNodeWithContentDescription("Unarchive").performClick()
        assertEquals(listOf("archive false"), did)
        assertEquals(0, compose.onAllNodes(androidx.compose.ui.test.hasContentDescription("Pin chat")).fetchSemanticsNodes().size)
    }

    @Test fun mutingAsksForHowLong() {
        var picked: Mute? = null
        compose.setContent { FamilyChatTheme { MuteDialog(onDismiss = {}) { picked = it } } }
        compose.onNodeWithText("8 hours").assertIsSelected()
        compose.onNodeWithText("1 week").performClick()
        compose.onNodeWithText("Mute").performClick()
        assertEquals(Mute.ONE_WEEK, picked)
    }

    @Test fun aListNeedsANameAndTakesTheChatsThatAreTicked() {
        var saved: Pair<String, Set<String>>? = null
        compose.setContent { FamilyChatTheme { ListEditorDialog(ListDraft(null, "", setOf("bob-id")), chats, onDismiss = {}, onSave = { name, ids -> saved = name to ids }) } }
        compose.onNodeWithText("Save").assertIsNotEnabled()
        compose.onNodeWithText("List name").performTextInput("Close family")
        compose.onNodeWithText("Carol").performClick()
        compose.onNodeWithText("Bob").performClick()
        compose.onNodeWithText("Save").assertIsEnabled().performClick()
        assertEquals("Close family" to setOf("carol-id"), saved)
    }

    @Test fun anExistingListCanBeDeleted() {
        var deleted = 0
        compose.setContent { FamilyChatTheme { ListEditorDialog(ListDraft("l1", "Close family", emptySet()), chats, onDismiss = {}, onSave = { _, _ -> }, onDelete = { deleted++ }) } }
        compose.onNodeWithText("Edit list").assertIsDisplayed()
        compose.onNodeWithText("Delete list").performClick()
        assertEquals(1, deleted)
    }
}
