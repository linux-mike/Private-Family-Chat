package app.familychat.android

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import app.familychat.android.ui.groups.groupNoteText
import app.familychat.android.ui.groups.senderColorsDark
import app.familychat.android.ui.groups.senderColorsLight
import app.familychat.android.ui.theme.DarkChatColors
import app.familychat.android.ui.theme.LightChatColors
import app.familychat.core.msg.ChatMessage
import app.familychat.core.msg.MsgKind
import app.familychat.core.msg.MsgStatus
import app.familychat.protocol.Content
import app.familychat.protocol.GroupAction
import app.familychat.protocol.GroupMemberWire
import app.familychat.protocol.toJson
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The lines a group's changes show as in its chat. */
class GroupNoteTextTest {
    private val names = mapOf("me" to "You", "anna" to "Anna", "ben" to "Ben", "cleo" to "Cleo")
    private fun text(action: GroupAction, by: String, subjects: List<String> = emptyList(), name: String = "Family"): String? {
        val u = Content.GroupUpdate("n1", "gid", 2, name, "", null, listOf(GroupMemberWire("anna", true)), action, subjects, 1000)
        val note = ChatMessage("n1", "g:gid", by == "me", u.toJson(), 1000, null, if (by == "me") MsgStatus.SENT else MsgStatus.RECEIVED_READ, MsgKind.GROUP_NOTE,
            senderUserId = by.takeIf { it != "me" })
        return groupNoteText(ctx(), note, "me") { names[it] ?: "Unknown" }
    }

    @Test fun creating() {
        assertEquals("You created group “Family”", text(GroupAction.CREATED, "me", listOf("anna")))
        assertEquals("Anna created group “Family”", text(GroupAction.CREATED, "anna", listOf("me", "ben")))
    }

    @Test fun addingAndRemoving() {
        assertEquals("You added Anna, Ben", text(GroupAction.ADDED, "me", listOf("anna", "ben")))
        assertEquals("Anna added Ben", text(GroupAction.ADDED, "anna", listOf("ben")))
        assertEquals("Anna added you", text(GroupAction.ADDED, "anna", listOf("me")))
        assertEquals("You removed Ben", text(GroupAction.REMOVED, "me", listOf("ben")))
        assertEquals("Anna removed Ben", text(GroupAction.REMOVED, "anna", listOf("ben")))
        assertEquals("Anna removed you", text(GroupAction.REMOVED, "anna", listOf("me")))
    }

    @Test fun leaving() {
        assertEquals("You left", text(GroupAction.LEFT, "me"))
        assertEquals("Ben left", text(GroupAction.LEFT, "ben"))
    }

    @Test fun changingTheDetails() {
        assertEquals("You changed the group name to “Trip”", text(GroupAction.RENAMED, "me", name = "Trip"))
        assertEquals("Anna changed the group name to “Trip”", text(GroupAction.RENAMED, "anna", name = "Trip"))
        assertEquals("Anna changed the group description", text(GroupAction.DESCRIPTION, "anna"))
        assertEquals("You changed the group picture", text(GroupAction.PHOTO, "me"))
    }

    @Test fun adminChangesAreShownOnlyToThePersonConcerned() {
        assertEquals("You are now an admin", text(GroupAction.PROMOTED, "anna", listOf("me")))
        assertEquals("You are no longer an admin", text(GroupAction.DEMOTED, "anna", listOf("me")))
        assertNull(text(GroupAction.PROMOTED, "anna", listOf("ben")))
        assertNull(text(GroupAction.PROMOTED, "me", listOf("ben")))
    }

    @Test fun somethingThatIsNotAChangeShowsNothing() {
        val broken = ChatMessage("n1", "g:gid", false, "{not json", 1, null, MsgStatus.RECEIVED_READ, MsgKind.GROUP_NOTE, senderUserId = "anna")
        assertNull(groupNoteText(ctx(), broken, "me") { it })
    }

    @Test fun senderNamesAreReadableOnTheBubble() {
        fun contrast(a: Color, b: Color): Double { val x = a.luminance() + 0.05; val y = b.luminance() + 0.05; return (maxOf(x, y) / minOf(x, y)).toDouble() }
        assertEquals(senderColorsLight.size, senderColorsDark.size)
        for (c in senderColorsLight) assertTrue(contrast(c, LightChatColors.incomingBubble) >= 4.5, "light $c")
        for (c in senderColorsDark) assertTrue(contrast(c, DarkChatColors.incomingBubble) >= 4.5, "dark $c")
    }
}
