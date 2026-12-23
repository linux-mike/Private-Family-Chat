package app.familychat.core.msg

import app.familychat.core.text.styled
import app.familychat.protocol.LinkPreview
import app.familychat.core.text.links
import app.familychat.protocol.Quote
import app.familychat.protocol.Share

import app.familychat.protocol.Attachment
import app.familychat.protocol.AttachmentKind
import app.familychat.protocol.ReceiptKind

/** Outgoing: PENDING → SENT → DELIVERED → READ, or FAILED. Incoming: RECEIVED → RECEIVED_READ. */
enum class MsgStatus { PENDING, SENT, DELIVERED, READ, FAILED, RECEIVED, RECEIVED_READ }

/** GROUP_NOTE: a change to a group, shown as a line in its chat; the body is the change as JSON ([app.familychat.protocol.Content.GroupUpdate]). */
/** [UNSUPPORTED]: something a newer version of the app sent that this one cannot show. */
/** [CALL]: a call that took place or was missed; the body is a [app.familychat.core.call.CallRecord]. */
/**
 * [CHANGE]: a reaction, edit or deletion on its way to the other phones; the body is the change as JSON
 * ([app.familychat.protocol.Content.Change]). Never shown, and removed once it has arrived.
 */
enum class MsgKind { TEXT, UNDECRYPTABLE, SECURITY_CODE_CHANGED, GROUP_NOTE, UNSUPPORTED, CALL, CHANGE,
    /** "… pinned a message", a line in the chat: the body is the id of that message; who pinned it is the line's writer. */
    PIN_NOTE,
    /** Its owner emptied the chat. Nothing to show: the line only keeps the chat in the list, where it was. */
    CLEARED }

/** Where a file is on its way between this phone and the server. */
enum class TransferState { NONE, IN_PROGRESS, DONE, FAILED }

/** Why a transfer ended in [TransferState.FAILED]. */
object TransferFailure {
    const val TOO_LARGE = "too_large"
    const val QUOTA = "quota_exceeded"
    /** The file to send is no longer on this phone. */
    const val MISSING = "missing"
    /** The server no longer has the file (it keeps files for a limited time). */
    const val EXPIRED = "expired"
    /** The file from the server failed its integrity check and was discarded. */
    const val INVALID = "invalid"
    /** Sending the file failed several times in a row; it is tried again only when the person asks. */
    const val UPLOAD = "upload_failed"
    /** This phone has too little free space for the file. */
    const val NO_SPACE = "no_space"
}

/** A file belonging to a message, as this phone knows it. */
data class MessageAttachment(
    val kind: AttachmentKind,
    val mime: String,
    val fileName: String? = null,
    /** Size of the file itself in bytes. */
    val size: Long,
    val width: Int? = null,
    val height: Int? = null,
    val durationMs: Long? = null,
    /** Tiny JPEG, base64. */
    val preview: String? = null,
    /** Set once the encrypted file is on the server (outgoing) or as received (incoming). */
    val mediaId: String? = null,
    val key: String? = null,
    val digest: String? = null,
    /** The readable file on this phone: the original for outgoing, the decrypted download for incoming. */
    val localPath: String? = null,
    val transfer: TransferState = TransferState.NONE,
    val failure: String? = null,
    /** A short round video recorded in the chat. */
    val round: Boolean = false,
    /** A voice message's sound as bars ([app.familychat.core.media.Waveform]), base64. */
    val waveform: String? = null,
) {
    /** Something that is listened to or watched in the chat, and of which the sender learns when it was. */
    val playable: Boolean get() = kind == AttachmentKind.VOICE || round
    /** The form that travels inside the encrypted message, or null before the upload has finished. */
    fun toWire(): Attachment? {
        return Attachment(mediaId ?: return null, key ?: return null, digest ?: return null, size, kind, mime, fileName, width, height, durationMs, preview, round, waveform)
    }
}

/** What the sender knows about a file before it is sent. */
data class OutgoingAttachment(
    val kind: AttachmentKind,
    val mime: String,
    val fileName: String? = null,
    val width: Int? = null,
    val height: Int? = null,
    val durationMs: Long? = null,
    val preview: String? = null,
    /** A short round video recorded in the chat. */
    val round: Boolean = false,
    /** A voice message's sound as bars, base64. */
    val waveform: String? = null,
)

data class ChatMessage(
    val id: String,
    val peerUserId: String,
    val outgoing: Boolean,
    val body: String,
    val sentAt: Long,
    val serverTimestamp: Long?,
    val status: MsgStatus,
    val kind: MsgKind = MsgKind.TEXT,
    val attachment: MessageAttachment? = null,
    /** Who wrote it, for incoming messages in a group chat. Null in a one-to-one chat (it is the peer). */
    val senderUserId: String? = null,
    /** The message this one answers. */
    val replyTo: Quote? = null,
    val forwarded: Boolean = false,
    /** When its writer last changed the text; null if never. */
    val editedAt: Long? = null,
    /** Its writer deleted it for everyone: only the note that there was a message is left. */
    val deleted: Boolean = false,
    /** Starred on this phone (nobody else learns of it). */
    val starred: Boolean = false,
    /** Pinned to the top of the chat until then (see [pinned]); null: not pinned. */
    val pinnedUntil: Long? = null,
    /** When it was last pinned or unpinned: an older instruction that arrives late changes nothing. */
    val pinnedAt: Long? = null,
    /** What a web address in the words leads to, as the sender found it. Shown through [shownPreview]. */
    val preview: LinkPreview? = null,
    /** Who reacted with what: user id → emoji. */
    val reactions: Map<String, String> = emptyMap(),
    /** A place, contact, poll or event this message carries instead of words; [body] then says the same in plain text. */
    val share: Share? = null,
    /**
     * What people answered to a poll or an event: user id → the answers chosen, by their place in the poll and
     * joined by commas ([app.familychat.protocol.Content.Change.vote]), or whether they come to the event.
     */
    val answers: Map<String, String> = emptyMap(),
    /** In a group: the people the words call by name, by user id, or [app.familychat.protocol.MENTION_ALL]. */
    val mentions: List<String> = emptyList(),
    /** With [deleted]: the group admin who took it back. Null: its writer did. */
    val deletedBy: String? = null,
    /** Set on a message from before this person came to the group: who passed it on to them. Its writer is [senderUserId]. */
    val sharedBy: String? = null,
)

/** Whether this message calls [userId] by name (or everybody). */
fun ChatMessage.mentions(userId: String): Boolean = userId in mentions || app.familychat.protocol.MENTION_ALL in mentions

/** What [ChatMessage.answers] holds for someone who has listened to a voice message or watched a video note. */
const val PLAYED_MARK = "played"

/** Whether [userId] has listened to this voice message (or watched this video note). */
fun ChatMessage.played(userId: String): Boolean = attachment?.playable == true && answers[userId].let { it == PLAYED_MARK || playedTime(it) != null }

/** What is kept for someone who listened at [at]: the mark and the time. */
fun playedMark(at: Long): String = "$PLAYED_MARK@$at"

private fun playedTime(mark: String?): Long? = mark?.takeIf { it.startsWith("$PLAYED_MARK@") }?.substring(PLAYED_MARK.length + 1)?.toLongOrNull()

/** When [userId] listened to this voice message or watched this video note; null if not, or if the time was not kept. */
fun ChatMessage.playedAt(userId: String): Long? = if (attachment?.playable == true) playedTime(answers[userId]) else null

/** Who of [members] has listened, with the time: the latest first, those without a time last. */
fun ChatMessage.listeners(members: Collection<String>): List<Pair<String, Long?>> =
    members.filter { played(it) }.map { it to playedAt(it) }.sortedByDescending { it.second ?: Long.MIN_VALUE }

/**
 * Whether the microphone on this voice message shows "listened to": a received one once this phone has played it,
 * a sent one once the other person has — in a group, once everybody else in [groupMembers] has.
 */
/**
 * The voice message that plays by itself when the one with [afterId] has ended: the very next thing in [chat]
 * (oldest first), if that is a voice message too and its sound is on this phone.
 */
fun followingVoice(chat: List<ChatMessage>, afterId: String): ChatMessage? {
    val at = chat.indexOfFirst { it.id == afterId && it.attachment?.kind == AttachmentKind.VOICE }
    val next = chat.getOrNull(at + 1)?.takeIf { at >= 0 && !it.deleted && it.kind == MsgKind.TEXT } ?: return null
    val a = next.attachment?.takeIf { it.kind == AttachmentKind.VOICE } ?: return null
    return next.takeIf { a.localPath != null && (next.outgoing || a.transfer == TransferState.DONE) }
}

/** What describes this file when it is sent on as a new upload (forwarded): all but where it is stored. */
fun MessageAttachment.again(): OutgoingAttachment = OutgoingAttachment(kind, mime, fileName, width, height, durationMs, preview, round, waveform)

fun ChatMessage.heard(selfId: String, groupMembers: Collection<String>?): Boolean = when {
    !outgoing -> played(selfId)
    !peerUserId.startsWith("g:") -> played(peerUserId)
    else -> groupMembers.orEmpty().filter { it != selfId }.let { others -> others.isNotEmpty() && others.all { played(it) } }
}

/** Whether this message shows where its sender is right now. */
fun ChatMessage.live(now: Long): Boolean = !deleted && (share?.location?.liveUntil ?: 0) > now

/** Who wrote [this], seen from the phone of [selfUserId]. */
fun ChatMessage.author(selfUserId: String): String = if (outgoing) selfUserId else senderUserId ?: peerUserId

/** [this] as it is quoted above a reply to it. */
fun ChatMessage.quote(selfUserId: String): Quote =
    Quote(id, author(selfUserId), body.take(app.familychat.protocol.MAX_QUOTE_CHARS), attachment?.kind?.name)

/** [since]: the group revision at which this person was (last) added. */
data class GroupMember(val userId: String, val admin: Boolean = false, val since: Long = 0)

/** A group as this phone knows it. Its chat id is [chatId]; [peerUserId][ChatMessage.peerUserId] of its messages holds that. */
data class Group(
    val id: String,
    val name: String,
    val description: String = "",
    /** A small JPEG, base64. */
    val photo: String? = null,
    val members: List<GroupMember>,
    /** Counts up with every change; the newer state wins. */
    val revision: Long,
    /** Who made the latest change. */
    val lastEditor: String,
    val createdAt: Long,
    /** [GroupMember.since] of this phone's own latest membership, kept after leaving or being removed. */
    val selfSince: Long = 0,
    /** Who may do what. */
    val settings: app.familychat.protocol.GroupSettings = app.familychat.protocol.GroupSettings(),
) {
    val chatId: String get() = app.familychat.protocol.groupChatId(id)
    fun has(userId: String): Boolean = members.any { it.userId == userId }
    fun isAdmin(userId: String): Boolean = members.any { it.userId == userId && it.admin }
    private fun may(userId: String, who: String) = isAdmin(userId) || (who == app.familychat.protocol.GroupSettings.ALL && has(userId))
    /** Name, description, picture. */
    fun mayEdit(userId: String): Boolean = may(userId, settings.edit)
    fun maySend(userId: String): Boolean = may(userId, settings.send)
    /** Adding people directly. Where newcomers wait for an admin's yes, only admins add. */
    fun mayAdd(userId: String): Boolean = isAdmin(userId) || (!settings.approve && may(userId, settings.add))
}

/** The groups both [a] and [b] are in, by name. */
fun groupsInCommon(groups: List<Group>, a: String, b: String): List<Group> =
    if (a == b) emptyList() else groups.filter { it.has(a) && it.has(b) }.sortedBy { it.name.lowercase() }

/** How far ahead of what a phone knows a member's change may claim to be. Honest ones are one step ahead, or a few when messages cross. */
const val MAX_REVISION_JUMP = 1000L

/**
 * This group after a change by [senderId], a member who is not an admin — or null if it is not one a member may
 * make here. Only what the change names is taken from it: the name, the description or the picture, or the people
 * in [subjects] as plain members from this change on. Who else is in the group, as what and since when, and its
 * rules, stay as this phone has them, whatever the change lists ([announced]).
 */
fun Group.afterMemberChange(senderId: String, action: app.familychat.protocol.GroupAction, kind: String?, name: String, description: String, photo: String?,
                            announced: List<GroupMember>, subjects: List<String>, revision: Long): Group? {
    if (!has(senderId) || isAdmin(senderId) || kind != null) return null
    if (revision < this.revision || revision - this.revision > MAX_REVISION_JUMP) return null
    val changed = when (action) {
        app.familychat.protocol.GroupAction.RENAMED -> if (mayEdit(senderId)) copy(name = name) else null
        app.familychat.protocol.GroupAction.DESCRIPTION -> if (mayEdit(senderId)) copy(description = description) else null
        app.familychat.protocol.GroupAction.PHOTO -> if (mayEdit(senderId)) copy(photo = photo) else null
        app.familychat.protocol.GroupAction.ADDED -> {
            val fresh = announced.map { it.userId }.filter { it in subjects && !has(it) }.distinct()
            if (!mayAdd(senderId) || fresh.isEmpty() || members.size + fresh.size > app.familychat.protocol.MAX_GROUP_MEMBERS) null
            else copy(members = members + fresh.map { GroupMember(it, admin = false, since = revision) })
        }
        else -> null
    }
    return changed?.copy(revision = revision, lastEditor = senderId)
}

/** How far one outgoing group message has got with one member. FAILED: that person is no longer on the server. */
data class Delivery(val messageId: String, val userId: String, val status: MsgStatus)

/** An incoming message that has just been marked read, and who must be told. */
data class ReadMark(val senderUserId: String, val id: String)

data class PendingReceipt(val id: String, val peerUserId: String, val kind: ReceiptKind, val messageIds: List<String>)

sealed interface EngineEvent {
    data class MessageReceived(val message: ChatMessage) : EngineEvent
    data class StatusChanged(val messageId: String, val status: MsgStatus) : EngineEvent
    /** The file of a message moved on: upload or download started, finished or failed. */
    data class AttachmentChanged(val peerUserId: String, val outgoing: Boolean, val messageId: String) : EngineEvent
    /** A message was reacted to, edited, starred or deleted. [droppedFile]: a file on this phone that no message shows any more. */
    data class MessageChanged(val peerUserId: String, val messageId: String, val droppedFile: String? = null) : EngineEvent
    data class TypingChanged(val peerUserId: String, val typing: Boolean) : EngineEvent
    /** A group was created, changed, or this phone learned of it. */
    data class GroupChanged(val groupId: String) : EngineEvent
    /** This person asked to join [groupId] with a link that does not (or no longer) open it. */
    data class JoinRefused(val groupId: String) : EngineEvent
    data object MembersChanged : EngineEvent
    /** A status came, went, was looked at or moved on: what there is to show has changed. */
    data object StoriesChanged : EngineEvent
    data object Unauthorized : EngineEvent
}

/** Whether an outgoing status may replace another: ticks only ever move forward. */
internal fun MsgStatus.mayReplace(current: MsgStatus): Boolean = when (this) {
    MsgStatus.SENT -> current == MsgStatus.PENDING
    MsgStatus.DELIVERED -> current == MsgStatus.PENDING || current == MsgStatus.SENT
    MsgStatus.READ -> current == MsgStatus.PENDING || current == MsgStatus.SENT || current == MsgStatus.DELIVERED
    MsgStatus.FAILED -> current == MsgStatus.PENDING
    MsgStatus.PENDING -> current == MsgStatus.FAILED
    else -> false
}

fun outgoingStatusMayReplace(new: MsgStatus, current: MsgStatus): Boolean = new.mayReplace(current)

/**
 * The preview to show with this message: only while its address still stands in the words (an edit may have taken it
 * out), so that a preview can never speak for an address the message does not contain.
 */
fun ChatMessage.shownPreview(): LinkPreview? = preview?.takeIf { p -> !deleted && links(styled(body).text).any { it.url == p.url } }

/** The web address a message with these words gets its preview for: the first one in it. */
fun previewAddress(body: String): String? = links(styled(body).text).firstOrNull()?.url

/** How many messages a chat shows as pinned. One more takes the place of the oldest. */
const val MAX_PINS = 3

/** Whether this message is pinned to the top of its chat at [now]. A pin ends by itself. */
fun ChatMessage.pinned(now: Long): Boolean = kind == MsgKind.TEXT && !deleted && (pinnedUntil ?: 0) > now

/** The pinned messages among [messages] at [now]: the one pinned last comes first, [MAX_PINS] at most. */
fun pinnedMessages(messages: List<ChatMessage>, now: Long): List<ChatMessage> =
    messages.filter { it.pinned(now) }.sortedWith(compareByDescending<ChatMessage> { it.pinnedAt ?: 0 }.thenByDescending { it.sentAt }).take(MAX_PINS)

/** The pinned messages that have to make room: all but the [MAX_PINS] pinned last. */
fun pinnedMessagesBeyond(messages: List<ChatMessage>, now: Long): List<ChatMessage> =
    messages.filter { it.pinned(now) }.sortedWith(compareByDescending<ChatMessage> { it.pinnedAt ?: 0 }.thenByDescending { it.sentAt }).drop(MAX_PINS)
