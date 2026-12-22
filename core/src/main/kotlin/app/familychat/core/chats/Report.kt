package app.familychat.core.chats

import app.familychat.core.msg.ChatMessage
import app.familychat.core.msg.MsgKind

/** How many messages go along with a report. */
const val REPORTED_MESSAGES = 5

/**
 * What a report about someone carries: the last things they wrote to the one who reports them, oldest first. Taken
 * from the one-to-one [chat] with them; the reporter's own messages stay out.
 */
fun reportedMessages(chat: List<ChatMessage>, limit: Int = REPORTED_MESSAGES): List<ChatMessage> =
    chat.filter { !it.outgoing && it.kind == MsgKind.TEXT && !it.deleted }.takeLast(limit)
