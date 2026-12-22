package app.familychat.core.chats

import app.familychat.core.msg.ChatMessage
import app.familychat.core.msg.MsgKind
import app.familychat.core.msg.MsgStatus
import kotlin.test.Test
import kotlin.test.assertEquals

class ReportTest {
    private fun m(id: String, outgoing: Boolean = false, kind: MsgKind = MsgKind.TEXT, deleted: Boolean = false) =
        ChatMessage(id, "bob", outgoing, "text of $id", 1, 1, if (outgoing) MsgStatus.SENT else MsgStatus.RECEIVED, kind, deleted = deleted)

    @Test fun `a report carries the last five things the person wrote, oldest first`() {
        val chat = (1..8).map { m("in$it") }
        assertEquals(listOf("in4", "in5", "in6", "in7", "in8"), reportedMessages(chat).map { it.id })
        assertEquals(listOf("in1", "in2"), reportedMessages(chat.take(2)).map { it.id })
    }

    @Test fun `own messages, deleted ones and lines that are no messages are left out`() {
        val chat = listOf(m("in1"), m("out1", outgoing = true), m("call", kind = MsgKind.CALL), m("gone", deleted = true), m("note", kind = MsgKind.SECURITY_CODE_CHANGED), m("in2"))
        assertEquals(listOf("in1", "in2"), reportedMessages(chat).map { it.id })
        assertEquals(emptyList(), reportedMessages(emptyList()))
    }
}
