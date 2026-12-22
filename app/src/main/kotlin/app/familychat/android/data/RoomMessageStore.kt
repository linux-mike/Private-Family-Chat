package app.familychat.android.data

import app.familychat.protocol.LinkPreview
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withContext
import app.familychat.core.text.matches
import app.familychat.core.msg.ChatMessage
import app.familychat.core.msg.Delivery
import app.familychat.core.msg.ReadMark
import app.familychat.core.msg.MessageAttachment
import app.familychat.core.msg.TransferState
import app.familychat.protocol.AttachmentKind
import app.familychat.core.msg.MessageStore
import app.familychat.core.msg.MsgKind
import app.familychat.core.msg.MsgStatus
import app.familychat.core.msg.PendingReceipt
import app.familychat.core.msg.outgoingStatusMayReplace
import app.familychat.protocol.ReceiptKind
import app.familychat.protocol.WireJson
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import app.familychat.protocol.Quote
import app.familychat.protocol.Share
import kotlinx.serialization.builtins.serializer
import java.util.UUID

/** One row of the chat list. [lastMessage] may be a notice (see `MsgKind`), not only text. */
data class ChatSummary(
    val peerUserId: String,
    val displayName: String,
    val avatarVersion: Int,
    val removed: Boolean,
    val lastMessage: ChatMessage?,
    val unreadCount: Int,
    /** For a group chat [peerUserId] is the group's chat id and [displayName] its name. */
    val isGroup: Boolean = false,
    /** The group's small photo (JPEG, base64), if it has one. */
    val groupPhoto: String? = null,
    /** Who wrote [lastMessage], for a group chat; null for own messages and one-to-one chats. */
    val lastSenderName: String? = null,
)

/**
 * core's [MessageStore] on the encrypted Room database, plus the queries the screens observe.
 *
 * "Oldest first" and the order of [messages] are the order of insertion on this phone
 * (`localOrder`), not the senders' clocks.
 */
class RoomMessageStore(db: AppDb, private val clock: () -> Long = System::currentTimeMillis) : MessageStore {
    private val dao = db.messageDao()

    override suspend fun insert(m: ChatMessage): Boolean = dao.insertIfAbsent(m.toEntity())

    override suspend fun setBody(peerUserId: String, outgoing: Boolean, id: String, body: String): Boolean = dao.setBody(peerUserId, outgoing, id, body) > 0

    override suspend fun outgoing(id: String): ChatMessage? = dao.outgoing(id)?.toChatMessage()

    override suspend fun message(peerUserId: String, outgoing: Boolean, id: String): ChatMessage? =
        dao.message(peerUserId, outgoing, id)?.toChatMessage()

    override suspend fun updateAttachment(peerUserId: String, outgoing: Boolean, id: String, change: (MessageAttachment) -> MessageAttachment): Boolean =
        dao.change(peerUserId, outgoing, id) { row -> row.attachment()?.let { row.with(change(it)) } }

    override suspend fun update(peerUserId: String, outgoing: Boolean, id: String, change: (ChatMessage) -> ChatMessage): Boolean =
        dao.change(peerUserId, outgoing, id) { row ->
            change(row.toChatMessage()).copy(id = id, peerUserId = peerUserId, outgoing = outgoing).toEntity().copy(localOrder = row.localOrder, deliveredAt = row.deliveredAt, readAt = row.readAt)   // what the model does not carry stays
        }

    override suspend fun delete(peerUserId: String, outgoing: Boolean, id: String): Boolean = dao.deleteMessage(peerUserId, outgoing, id)

    /** Starred messages of every chat, newest first. */
    fun starred(): Flow<List<ChatMessage>> = dao.starredFlow().map { list -> list.map { it.toChatMessage() } }

    override suspend fun incompleteDownloads(): List<ChatMessage> = dao.incompleteDownloads().map { it.toChatMessage() }
    override suspend fun pinned(peerUserId: String): List<ChatMessage> = dao.pinned(peerUserId).map { it.toChatMessage() }

    /** The chat's messages that carry a file, newest first (for the media overview). */
    fun media(peerUserId: String): Flow<List<ChatMessage>> = dao.mediaFlow(peerUserId).map { list -> list.map { it.toChatMessage() } }

    /** Paths of every file this phone keeps for the chat (sent originals and received downloads). */
    suspend fun localFiles(peerUserId: String): List<String> = dao.localFiles(peerUserId)

    override suspend fun setOutgoingStatus(id: String, status: MsgStatus): Boolean =
        dao.updateOutgoingStatus(id, status.name, clock()) { current -> outgoingStatusMayReplace(status, MsgStatus.valueOf(current)) }

    override suspend fun pendingOutgoing(): List<ChatMessage> = dao.pendingOutgoing().map { it.toChatMessage() }

    override suspend fun lastWritten(peerUserId: String, since: Long, limit: Int): List<ChatMessage> =
        dao.lastWrittenNewestFirst(peerUserId, since, limit).asReversed().map { it.toChatMessage() }

    override suspend fun sentUnconfirmed(peerUserId: String, limit: Int): List<ChatMessage> =
        dao.sentUnconfirmedNewestFirst(peerUserId, limit).asReversed().map { it.toChatMessage() }

    override suspend fun markIncomingRead(peerUserId: String): List<ReadMark> = dao.markIncomingRead(peerUserId).map { ReadMark(it.senderUserId, it.id) }

    override suspend fun addDeliveries(messageId: String, userIds: List<String>) =
        dao.insertDeliveries(userIds.map { DeliveryEntity(messageId, it, MsgStatus.PENDING.name) })
    override suspend fun deliveries(messageId: String): List<Delivery> = dao.deliveries(messageId).map { Delivery(it.messageId, it.userId, MsgStatus.valueOf(it.status)) }
    override suspend fun setDelivery(messageId: String, userId: String, status: MsgStatus): Boolean =
        dao.updateDelivery(messageId, userId, status.name, clock()) { current -> outgoingStatusMayReplace(status, MsgStatus.valueOf(current)) }
    override suspend fun sentUnconfirmedTo(userId: String, limit: Int): List<ChatMessage> =
        dao.sentUnconfirmedToNewestFirst(userId, limit).asReversed().map { it.toChatMessage() }
    override suspend fun dropOpenDeliveries(peerUserId: String, userId: String, except: String?): List<String> = dao.dropOpenDeliveries(peerUserId, userId, except)
    override suspend fun dropIncomingNotFrom(peerUserId: String, senders: Set<String>) = dao.dropIncomingNotFrom(peerUserId, senders.toList())

    override suspend fun enqueueReceipt(peerUserId: String, kind: ReceiptKind, messageIds: List<String>) {
        dao.insertReceipt(
            ReceiptEntity(UUID.randomUUID().toString(), peerUserId, kind.name, WireJson.encodeToString(IDS, messageIds)),
        )
    }

    override suspend fun pendingReceipts(): List<PendingReceipt> = dao.receipts().map {
        PendingReceipt(it.id, it.peerUserId, ReceiptKind.valueOf(it.kind), WireJson.decodeFromString(IDS, it.messageIds))
    }

    override suspend fun clearReceipt(id: String) = dao.deleteReceipt(id)

    // ---- for the screens

    /**
     * One entry per peer with at least one stored message, most recent activity first.
     * `unreadCount` counts incoming text messages not yet marked read; the name comes from the
     * contact cache ("Unknown" if the peer is not in it).
     */
    fun chats(): Flow<List<ChatSummary>> = dao.chatsFlow().map { rows ->
        rows.map {
            ChatSummary(
                peerUserId = it.message.peerUserId,
                displayName = it.groupName ?: it.contactName ?: UNKNOWN_NAME,
                isGroup = it.groupName != null,
                groupPhoto = it.groupPhoto,
                lastSenderName = it.senderName.takeIf { _ -> it.groupName != null && !it.message.outgoing },
                avatarVersion = it.contactAvatarVersion ?: 0,
                removed = it.contactRemoved ?: false,
                lastMessage = it.message.toChatMessage(),
                unreadCount = it.unreadCount,
            )
        }
    }

    /** All messages of one chat, oldest → newest in insertion order. */
    /** Calls made, taken and missed, newest first. */
    fun calls(): Flow<List<ChatMessage>> = dao.callsFlow().map { list -> list.map { it.toChatMessage() } }
    /** Messages with an event that has a call. */
    fun eventCalls(): Flow<List<ChatMessage>> = dao.eventCallsFlow().map { list -> list.map { it.toChatMessage() } }

    fun messages(peerUserId: String): Flow<List<ChatMessage>> =
        dao.messagesFlow(peerUserId).map { list -> list.map { it.toChatMessage() } }

    // ---- what is written but not sent yet

    /** Every chat's unsent words, by chat. */
    fun drafts(): Flow<Map<String, String>> = dao.draftsFlow().map { list -> list.associate { it.peerUserId to it.text } }
    suspend fun draft(peerUserId: String): String = dao.draft(peerUserId).orEmpty()
    /** Keeps [text] as the chat's unsent words; nothing but blanks means there are none. */
    suspend fun setDraft(peerUserId: String, text: String) {
        if (text.isBlank()) dao.deleteDraft(peerUserId) else dao.putDraft(DraftEntity(peerUserId, text.take(MAX_DRAFT_CHARS), clock()))
    }

    // ---- search

    /**
     * The newest [limit] messages of all chats whose words contain [query]. Compared here, not in the database: its
     * own comparison knows upper and lower case only for a–z, and this family writes ä, ç and ã. With [chatId], of that chat alone.
     */
    suspend fun search(query: String, limit: Int = 200, chatId: String? = null): List<ChatMessage> = withContext(Dispatchers.Default) {
        val hits = ArrayList<ChatMessage>()
        var before = Long.MAX_VALUE
        while (query.isNotBlank() && hits.size < limit) {
            val page = dao.textPage(before, SEARCH_PAGE)
            for (row in page) if (hits.size < limit && (chatId == null || row.peerUserId == chatId) && matches(row.body, query)) hits += row.toChatMessage()
            if (page.size < SEARCH_PAGE) break
            before = page.last().localOrder
        }
        hits
    }

    // ---- message info

    /** How far one's own message got, and when this phone learned of it; null if there is no such message. */
    suspend fun info(messageId: String): MessageInfo? = dao.outgoing(messageId)?.let { info(it, dao.deliveries(messageId)) }

    /** [info], again whenever a receipt comes in — for one member of a group too, which leaves the message itself as it was. */
    fun infoFlow(messageId: String): Flow<MessageInfo?> =
        combine(dao.outgoingFlow(messageId), dao.deliveriesFlow(messageId)) { m, deliveries -> m?.let { info(it, deliveries) } }.distinctUntilChanged()

    private fun info(m: MessageEntity, deliveries: List<DeliveryEntity>) =
        MessageInfo(m.deliveredAt, m.readAt, deliveries.map { MemberReceipt(it.userId, MsgStatus.valueOf(it.status), it.deliveredAt, it.readAt) })

    /** Deletes the chat's messages from this phone (queued receipts for the peer are still sent). */
    suspend fun deleteChat(peerUserId: String) = dao.deleteChat(peerUserId)

    /**
     * Empties the chat on this phone; the chat itself stays in the list. Starred messages stay if [keepStarred].
     * Returns the paths of the files that went with the removed messages and that nothing else refers to.
     */
    suspend fun clearChat(peerUserId: String, keepStarred: Boolean): List<String> = dao.clearChat(peerUserId, keepStarred,
        ChatMessage("cleared-${java.util.UUID.randomUUID()}", peerUserId, false, "", clock(), null, MsgStatus.RECEIVED_READ, MsgKind.CLEARED).toEntity())

    /** Whether a message of one's own with this id is in a chat. */
    suspend fun hasOutgoing(id: String): Boolean = dao.outgoing(id) != null

    companion object {
        const val UNKNOWN_NAME = "Unknown"
        const val MAX_DRAFT_CHARS = 16_000
        private const val SEARCH_PAGE = 1000
        private val IDS = ListSerializer(String.serializer())
    }
}

internal fun ChatMessage.toEntity(): MessageEntity =
    MessageEntity(id, peerUserId, outgoing, body, sentAt, serverTimestamp, status.name, kind.name, sender = senderUserId,
        replyTo = replyTo?.let { WireJson.encodeToString(Quote.serializer(), it) }, forwarded = forwarded, editedAt = editedAt, deleted = deleted,
        starred = starred, reactions = reactions.takeIf { it.isNotEmpty() }?.let { WireJson.encodeToString(REACTIONS, it) },
        preview = preview?.let { WireJson.encodeToString(LinkPreview.serializer(), it) }, pinnedUntil = pinnedUntil, pinnedAt = pinnedAt,
        share = share?.let { WireJson.encodeToString(Share.serializer(), it) },
        answers = answers.takeIf { it.isNotEmpty() }?.let { WireJson.encodeToString(REACTIONS, it) },
        mentions = mentions.takeIf { it.isNotEmpty() }?.let { WireJson.encodeToString(NAMES, it) }, deletedBy = deletedBy, sharedBy = sharedBy).with(attachment)

private val REACTIONS = MapSerializer(String.serializer(), String.serializer())
private val NAMES = ListSerializer(String.serializer())

/** A copy with the attachment columns set from [a] (all null for no attachment). */
internal fun MessageEntity.with(a: MessageAttachment?): MessageEntity = copy(
    attKind = a?.kind?.name, attMime = a?.mime, attFileName = a?.fileName, attSize = a?.size, attWidth = a?.width, attHeight = a?.height,
    attDurationMs = a?.durationMs, attPreview = a?.preview, attMediaId = a?.mediaId, attKey = a?.key, attDigest = a?.digest,
    attLocalPath = a?.localPath, attTransfer = a?.transfer?.name, attFailure = a?.failure, attRound = a?.round?.takeIf { it }, attWaveform = a?.waveform,
)

/** The row's attachment, or null if the message has none. A kind this version does not know is shown as a plain file. */
internal fun MessageEntity.attachment(): MessageAttachment? {
    val kind = attKind ?: return null
    return MessageAttachment(
        kind = AttachmentKind.entries.firstOrNull { it.name == kind } ?: AttachmentKind.FILE,
        mime = attMime ?: "application/octet-stream", fileName = attFileName, size = attSize ?: 0, width = attWidth, height = attHeight,
        durationMs = attDurationMs, preview = attPreview, mediaId = attMediaId, key = attKey, digest = attDigest, localPath = attLocalPath,
        transfer = TransferState.entries.firstOrNull { it.name == attTransfer } ?: TransferState.NONE, failure = attFailure,
        round = attRound == true, waveform = attWaveform,
    )
}

internal fun MessageEntity.toChatMessage() =
    ChatMessage(id, peerUserId, outgoing, body, sentAt, serverTimestamp, MsgStatus.valueOf(status), MsgKind.valueOf(kind), attachment(), sender,
        // what cannot be read (written by a later version of the app) counts as not there
        replyTo = replyTo?.let { runCatching { WireJson.decodeFromString(Quote.serializer(), it) }.getOrNull() }, forwarded = forwarded,
        editedAt = editedAt, deleted = deleted, starred = starred,
        reactions = reactions?.let { runCatching { WireJson.decodeFromString(REACTIONS, it) }.getOrNull() } ?: emptyMap(),
        preview = preview?.let { runCatching { WireJson.decodeFromString(LinkPreview.serializer(), it) }.getOrNull() },
        pinnedUntil = pinnedUntil, pinnedAt = pinnedAt,
        share = share?.let { runCatching { WireJson.decodeFromString(Share.serializer(), it) }.getOrNull() },
        answers = answers?.let { runCatching { WireJson.decodeFromString(REACTIONS, it) }.getOrNull() } ?: emptyMap(),
        mentions = mentions?.let { runCatching { WireJson.decodeFromString(NAMES, it) }.getOrNull() } ?: emptyList(), deletedBy = deletedBy, sharedBy = sharedBy)

/** When one's own message was delivered and read. In a group: [members], one entry for everyone it went to. */
data class MessageInfo(val deliveredAt: Long?, val readAt: Long?, val members: List<MemberReceipt>)
data class MemberReceipt(val userId: String, val status: MsgStatus, val deliveredAt: Long?, val readAt: Long?)
