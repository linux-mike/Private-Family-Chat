package app.familychat.android

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.font.FontWeight
import app.familychat.android.ui.chat.Bubble
import app.familychat.android.ui.chat.MentionPicker
import app.familychat.android.ui.chat.mentionNames
import app.familychat.android.ui.chat.richText
import app.familychat.android.ui.chat.selectionActions
import app.familychat.android.ui.groups.GroupPermissionsDialog
import app.familychat.android.ui.groups.groupNoteText
import app.familychat.android.ui.theme.FamilyChatTheme
import app.familychat.core.msg.ChatMessage
import app.familychat.core.msg.MsgKind
import app.familychat.core.msg.MsgStatus
import app.familychat.protocol.Content
import app.familychat.protocol.GroupAction
import app.familychat.protocol.GroupMemberWire
import app.familychat.protocol.GroupSettings
import app.familychat.protocol.toJson
import org.junit.Rule
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What the screens show of a group's rules, of mentions, and of an admin taking a message back. */
class GroupRulesUiTest {
    @get:Rule val compose = createComposeRule()
    private val names = mapOf("me" to "You", "anna" to "Anna", "ben" to "Ben")
    private fun text(id: String, outgoing: Boolean = false, body: String = "hello") =
        ChatMessage(id, "g:gid", outgoing, body, 1000, null, if (outgoing) MsgStatus.SENT else MsgStatus.RECEIVED, senderUserId = "anna".takeIf { !outgoing })

    @Test fun theRulesAreShownAsTheyAreAndASwitchChangesOneOfThem() {
        var rules by mutableStateOf(GroupSettings(edit = GroupSettings.ALL, send = GroupSettings.ALL, add = GroupSettings.ADMINS, approve = true, link = "abcdefghijklmnop"))
        val asked = mutableListOf<GroupSettings>()
        compose.setContent { FamilyChatTheme { GroupPermissionsDialog(rules, onChange = { asked += it; rules = it }, onDismiss = {}) } }
        compose.onNodeWithText("Members can:").assertIsDisplayed()
        compose.onNodeWithTag("rule-edit").assertIsOn()
        compose.onNodeWithTag("rule-send").assertIsOn()
        compose.onNodeWithTag("rule-add").assertIsOff()
        compose.onNodeWithText("Send messages").performClick()
        compose.onNodeWithTag("rule-send").assertIsOff()
        compose.onNodeWithText("Add other members").performClick()
        // one rule at a time, and what the dialog does not show stays as it was
        assertEquals(listOf(
            GroupSettings(GroupSettings.ALL, GroupSettings.ADMINS, GroupSettings.ADMINS, true, "abcdefghijklmnop"),
            GroupSettings(GroupSettings.ALL, GroupSettings.ADMINS, GroupSettings.ALL, true, "abcdefghijklmnop")), asked)
    }

    @Test fun whoCanBeCalledByNameIsOfferedAndPicked() {
        val picked = mutableListOf<String>()
        compose.setContent { FamilyChatTheme { MentionPicker(listOf("anna" to "Anna", "ben" to "Ben"), avatar = { }, onPick = { picked += it }) } }
        compose.onNodeWithText("Anna").assertIsDisplayed()
        compose.onNodeWithText("Ben").performClick()
        assertEquals(listOf("Ben"), picked)
    }

    @Test fun aNameThatIsCalledStandsOutInTheWords() {
        val shown = richText("@Anna and @Benny, *look*", linkColor = Color.Red, mentions = listOf("Anna", "Ben"))
        assertEquals("@Anna and @Benny, look", shown.text)
        val bold = shown.spanStyles.filter { it.item.fontWeight == FontWeight.Bold }.map { it.start until it.end }
        assertTrue(0 until 5 in bold, "the name with its sign: $bold")
        assertFalse(bold.any { it.first == 10 }, "Benny is somebody else")
        assertEquals(emptyList(), richText("@Anna", linkColor = Color.Red).spanStyles)
    }

    @Test fun theNamesToShowAreThoseThatWereWritten() {
        // on the phone of the one who is called, they are "You" everywhere else: in the words stands their own name
        val shown = mentionNames(listOf("anna", "me", "all", "gone"), selfId = "me", ownName = "Mike", everyone = "all") { names[it] ?: "Unknown" }
        assertEquals(listOf("Anna", "Mike", "all", "Unknown"), shown)
        assertEquals(listOf("You"), mentionNames(listOf("me"), "me", ownName = "", everyone = "all") { names[it] ?: "Unknown" }, "not known yet")
    }

    @Test fun anAdminMayTakeBackWhatOthersWroteAndAMemberOnlyTheirOwn() {
        val theirs = text("m1"); val mine = text("m2", outgoing = true)
        fun can(admin: Boolean, vararg m: ChatMessage, now: Long = 2000) =
            selectionActions(m.toList(), now, editWindowMs = 10_000, deleteWindowMs = 10_000, canSend = true, admin = admin).deleteForEveryone
        assertFalse(can(false, theirs)); assertTrue(can(false, mine)); assertFalse(can(false, theirs, mine))
        assertTrue(can(true, theirs)); assertTrue(can(true, theirs, mine))
        assertFalse(can(true, theirs, now = 50_000), "not for ever")
    }

    @Test fun whatAnAdminTookBackSaysWho() {
        var m by mutableStateOf(text("m1", body = "").copy(deleted = true, deletedBy = "ben"))
        compose.setContent { FamilyChatTheme { Bubble(m, selfId = "me", nameOf = { names[it] ?: "Unknown" }, onTap = {}, onLongPress = {}, onQuote = {}, onReactions = {}) } }
        compose.onNodeWithText("Deleted by admin Ben").assertIsDisplayed()
        m = m.copy(deletedBy = "me")
        compose.onNodeWithText("You deleted this message as admin").assertIsDisplayed()
        m = m.copy(deletedBy = null)
        compose.onNodeWithText("This message was deleted").assertIsDisplayed()
    }

    @Test fun aChangeOfTheRulesIsALineInTheChat() {
        fun line(by: String): String? {
            val u = Content.GroupUpdate("n1", "gid", 2, "Family", "", null, listOf(GroupMemberWire("anna", true)), GroupAction.DESCRIPTION, emptyList(), 1000,
                settings = GroupSettings.OPEN, kind = Content.GroupUpdate.RULES)
            val note = ChatMessage("n1", "g:gid", by == "me", u.toJson(), 1000, null, MsgStatus.RECEIVED_READ, MsgKind.GROUP_NOTE, senderUserId = by.takeIf { it != "me" })
            return groupNoteText(ctx(), note, "me") { names[it] ?: "Unknown" }
        }
        assertEquals("Anna changed the group permissions", line("anna"))
        assertEquals("You changed the group permissions", line("me"))
    }
}
