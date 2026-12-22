package app.familychat.android

import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import app.familychat.android.ui.chat.Bubble
import app.familychat.android.ui.groups.GroupLinkContent
import app.familychat.android.ui.groups.JoinGroupDialog
import app.familychat.android.ui.groups.JoinRequests
import app.familychat.android.ui.groups.groupNoteText
import app.familychat.android.ui.theme.FamilyChatTheme
import app.familychat.core.msg.ChatMessage
import app.familychat.core.msg.GroupInvite
import app.familychat.core.msg.JoinRequest
import app.familychat.core.msg.MsgKind
import app.familychat.core.msg.MsgStatus
import app.familychat.protocol.Content
import app.familychat.protocol.GroupAction
import app.familychat.protocol.GroupMemberWire
import app.familychat.protocol.toJson
import org.junit.Rule
import org.junit.Test
import kotlin.test.assertEquals

/** What the screens show of a group's invitation link, of people asking to join, and of messages from before. */
class GroupInviteUiTest {
    @get:Rule val compose = createComposeRule()
    private val names = mapOf("me" to "You", "anna" to "Anna", "ben" to "Ben")
    private fun name(id: String) = names[id] ?: "Unknown"

    @Test fun aGroupWithoutALinkOffersToMakeOne() {
        var made = 0
        compose.setContent { FamilyChatTheme { GroupLinkContent(link = null, approve = false, groupName = "Family", busy = false, onCreate = { made++ }, onReset = {}, onApprove = {}) } }
        compose.onNodeWithText("Create invite link").performClick()
        assertEquals(1, made)
    }

    @Test fun theLinkIsShownWithItsCodeAndCanBeMadeAnewOnlyAfterAYes() {
        var resets = 0
        var approve by mutableStateOf(false)
        val asked = mutableListOf<Boolean>()
        compose.setContent {
            FamilyChatTheme {
                androidx.compose.foundation.layout.Column(androidx.compose.ui.Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState())) {
                    GroupLinkContent(link = "https://chat.example.org/g/#abc", approve = approve, groupName = "Family", busy = false,
                        onCreate = {}, onReset = { resets++ }, onApprove = { asked += it; approve = it })
                }
            }
        }
        compose.onNodeWithText("https://chat.example.org/g/#abc").assertIsDisplayed()
        compose.onNodeWithTag("group-link-qr").assertIsDisplayed()
        compose.onNodeWithText("Copy").assertIsDisplayed()
        compose.onNodeWithText("Share").assertIsDisplayed()
        compose.onNodeWithTag("link-approve").performScrollTo().assertIsOff()
        compose.onNodeWithText("Approve new members").performClick()
        compose.onNodeWithTag("link-approve").assertIsOn()
        assertEquals(listOf(true), asked)
        compose.onNodeWithText("Reset link").performScrollTo().performClick()
        compose.onNodeWithText("Reset the invite link?").assertIsDisplayed()
        assertEquals(0, resets)
        compose.onNodeWithTag("link-reset-yes").performClick()
        assertEquals(1, resets)
    }

    @Test fun whoFollowsALinkIsAskedBeforeAnythingIsSent() {
        var joined = 0; var closed = 0
        val invite = GroupInvite("00000000-0000-0000-0000-000000000001", "abcdefghijklmnop", "Family & friends", listOf("00000000-0000-0000-0000-000000000002"))
        compose.setContent { FamilyChatTheme { JoinGroupDialog(invite, onJoin = { joined++ }, onDismiss = { closed++ }) } }
        compose.onNodeWithText("Join group \u201cFamily & friends\u201d?").assertIsDisplayed()
        compose.onNodeWithText("Cancel").assertIsDisplayed()
        compose.onNodeWithText("Join group").performClick()
        assertEquals(1, joined)
    }

    @Test fun whoWaitsIsListedForAnAdminToLetInOrNot() {
        val done = mutableListOf<String>()
        compose.setContent {
            FamilyChatTheme {
                JoinRequests(listOf(JoinRequest("gid", "anna", 1), JoinRequest("gid", "ben", 2)), nameOf = ::name, avatar = {},
                    onAdmit = { done += "in:$it" }, onTurnAway = { done += "no:$it" })
            }
        }
        compose.onNodeWithText("Asking to join").assertIsDisplayed()
        compose.onNodeWithText("Anna").assertIsDisplayed()
        compose.onNodeWithTag("admit-ben").performClick()
        compose.onNodeWithTag("reject-anna").performClick()
        assertEquals(listOf("in:ben", "no:anna"), done)
    }

    @Test fun aMessageFromBeforeSaysWhoPassedItOn() {
        var m by mutableStateOf(ChatMessage("m1", "g:gid", false, "old words", 1000, null, MsgStatus.RECEIVED_READ, senderUserId = "ben", sharedBy = "anna"))
        compose.setContent { FamilyChatTheme { Bubble(m, selfId = "me", nameOf = ::name, onTap = {}, onLongPress = {}, onQuote = {}, onReactions = {}) } }
        compose.onNodeWithText("From before you joined \u00b7 shared by Anna").assertIsDisplayed()
        compose.onNodeWithText("old words").assertIsDisplayed()
    }

    @Test fun joiningWithTheLinkAndANewLinkAreLinesInTheChat() {
        fun line(by: String, kind: String, action: GroupAction, subjects: List<String>): String? {
            val u = Content.GroupUpdate("n1", "gid", 2, "Family", "", null, listOf(GroupMemberWire("anna", true)), action, subjects, 1000, kind = kind)
            val note = ChatMessage("n1", "g:gid", by == "me", u.toJson(), 1000, null, MsgStatus.RECEIVED_READ, MsgKind.GROUP_NOTE, senderUserId = by.takeIf { it != "me" })
            return groupNoteText(ctx(), note, "me", ::name)
        }
        // whose phone let them in does not matter: they came by themselves
        assertEquals("Ben joined using this group\u2019s invite link", line("anna", Content.GroupUpdate.JOINED, GroupAction.ADDED, listOf("ben")))
        assertEquals("Ben joined using this group\u2019s invite link", line("me", Content.GroupUpdate.JOINED, GroupAction.ADDED, listOf("ben")))
        assertEquals("You joined using this group\u2019s invite link", line("anna", Content.GroupUpdate.JOINED, GroupAction.ADDED, listOf("me")))
        assertEquals("Anna made a new invite link for this group", line("anna", Content.GroupUpdate.LINK, GroupAction.DESCRIPTION, emptyList()))
        assertEquals("You made a new invite link for this group", line("me", Content.GroupUpdate.LINK, GroupAction.DESCRIPTION, emptyList()))
    }
}
