package app.familychat.core.msg

import app.familychat.protocol.ReceiptKind
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

/** Where messages live. Implemented in memory (tests, command-line peer) and with Room (the app). */
interface MessageStore {
    /** false if a message with the same (peer, direction, id) already exists — the caller drops the duplicate. */
    suspend fun insert(m: ChatMessage): Boolean
    suspend fun outgoing(id: String): ChatMessage?
    suspend fun message(peerUserId: String, outgoing: Boolean, id: String): ChatMessage?
    /** The message with this id in a chat, whoever wrote it. */
    suspend fun find(peerUserId: String, id: String): ChatMessage? = message(peerUserId, true, id) ?: message(peerUserId, false, id)
    /** Replaces one message with [change] of it (its chat, direction and id stay); false if there is no such message. */
    suspend fun update(peerUserId: String, outgoing: Boolean, id: String, change: (ChatMessage) -> ChatMessage): Boolean
    /** Removes one message from this phone; false if there was none. */
    suspend fun delete(peerUserId: String, outgoing: Boolean, id: String): Boolean
    /** Replaces the text of one message; false if there is no such message. */
    suspend fun setBody(peerUserId: String, outgoing: Boolean, id: String, body: String): Boolean
    /** Replaces the attachment of one message with [change] of it; false if there is no such message or it has no attachment. */
    suspend fun updateAttachment(peerUserId: String, outgoing: Boolean, id: String, change: (MessageAttachment) -> MessageAttachment): Boolean
    /** Incoming messages whose file is not on this phone yet and has not finally failed, oldest first. */
    suspend fun incompleteDownloads(): List<ChatMessage>
    /** The messages of a chat that carry a pin, also one that has run out. */
    suspend fun pinned(peerUserId: String): List<ChatMessage>
    /** Applies the status only if ticks move forward (see [outgoingStatusMayReplace]); true if it changed. */
    suspend fun setOutgoingStatus(id: String, status: MsgStatus): Boolean
    /** Outgoing messages (texts, group changes, changes to messages) still PENDING, oldest first. */
    suspend fun pendingOutgoing(): List<ChatMessage>
    /** Outgoing messages to this peer (texts, changes to messages) that are SENT but not yet confirmed delivered, oldest first. */
    suspend fun sentUnconfirmed(peerUserId: String, limit: Int = 50): List<ChatMessage>
    /** The last [limit] messages of a chat that are there to read (written ones, not taken back), sent after [since]; the oldest first. */
    suspend fun lastWritten(peerUserId: String, since: Long, limit: Int): List<ChatMessage>
    /** Marks every unread incoming TEXT message of the chat as read and returns them with their senders. */
    suspend fun markIncomingRead(peerUserId: String): List<ReadMark>

    // ---- group messages: one delivery per member ----
    suspend fun addDeliveries(messageId: String, userIds: List<String>)
    suspend fun deliveries(messageId: String): List<Delivery>
    /** Moves one delivery forward (never back); false if there is no such delivery or nothing changed. */
    suspend fun setDelivery(messageId: String, userId: String, status: MsgStatus): Boolean
    /** Outgoing group messages this member's phone has not confirmed yet (delivery SENT), oldest first. */
    suspend fun sentUnconfirmedTo(userId: String, limit: Int = 50): List<ChatMessage>
    /**
     * Forgets the deliveries to [userId] in the chat [peerUserId] that are not READ yet (the person is no longer in
     * the group) and returns the ids of the messages they belonged to. The message [except] keeps its delivery:
     * the news of a removal still has to reach the person removed.
     */
    suspend fun dropOpenDeliveries(peerUserId: String, userId: String, except: String? = null): List<String>
    /** Removes incoming messages of a chat that were not written by one of [senders]. */
    suspend fun dropIncomingNotFrom(peerUserId: String, senders: Set<String>)
    suspend fun enqueueReceipt(peerUserId: String, kind: ReceiptKind, messageIds: List<String>)
    suspend fun pendingReceipts(): List<PendingReceipt>
    suspend fun clearReceipt(id: String)
}

class InMemoryMessageStore : MessageStore {
    private val lock = Mutex()
    private val messages = ArrayList<ChatMessage>()
    private val receipts = LinkedHashMap<String, PendingReceipt>()
    private val deliveries = ArrayList<Delivery>()

    /** The chat as a screen shows it. */
    override suspend fun lastWritten(peerUserId: String, since: Long, limit: Int): List<ChatMessage> = lock.withLock {
        messages.filter { it.peerUserId == peerUserId && it.kind == MsgKind.TEXT && !it.deleted && it.sentAt >= since }.takeLast(limit)
    }
    suspend fun chat(peerUserId: String): List<ChatMessage> = lock.withLock { messages.filter { it.peerUserId == peerUserId && it.kind != MsgKind.CHANGE } }
    /** Every row kept for a chat, also what is never shown. */
    suspend fun everything(peerUserId: String): List<ChatMessage> = lock.withLock { messages.filter { it.peerUserId == peerUserId } }
    override suspend fun update(peerUserId: String, outgoing: Boolean, id: String, change: (ChatMessage) -> ChatMessage): Boolean = lock.withLock {
        val i = messages.indexOfFirst { it.id == id && it.peerUserId == peerUserId && it.outgoing == outgoing }
        if (i < 0) false else { messages[i] = change(messages[i]).copy(id = id, peerUserId = peerUserId, outgoing = outgoing); true }
    }
    override suspend fun delete(peerUserId: String, outgoing: Boolean, id: String): Boolean = lock.withLock {
        val gone = messages.removeAll { it.id == id && it.peerUserId == peerUserId && it.outgoing == outgoing }
        if (gone && outgoing) deliveries.removeAll { it.messageId == id }
        gone
    }

    override suspend fun insert(m: ChatMessage): Boolean = lock.withLock {
        if (messages.any { it.id == m.id && it.peerUserId == m.peerUserId && it.outgoing == m.outgoing }) false
        else { messages += m; true }
    }

    override suspend fun setBody(peerUserId: String, outgoing: Boolean, id: String, body: String): Boolean = lock.withLock {
        val i = messages.indexOfFirst { it.id == id && it.peerUserId == peerUserId && it.outgoing == outgoing }
        if (i < 0) false else { messages[i] = messages[i].copy(body = body); true }
    }

    override suspend fun outgoing(id: String): ChatMessage? = lock.withLock { messages.firstOrNull { it.outgoing && it.id == id } }

    override suspend fun message(peerUserId: String, outgoing: Boolean, id: String): ChatMessage? = lock.withLock {
        messages.firstOrNull { it.id == id && it.peerUserId == peerUserId && it.outgoing == outgoing }
    }

    override suspend fun updateAttachment(peerUserId: String, outgoing: Boolean, id: String, change: (MessageAttachment) -> MessageAttachment): Boolean = lock.withLock {
        val i = messages.indexOfFirst { it.id == id && it.peerUserId == peerUserId && it.outgoing == outgoing }
        val att = messages.getOrNull(i)?.attachment ?: return@withLock false
        messages[i] = messages[i].copy(attachment = change(att)); true
    }

    override suspend fun pinned(peerUserId: String): List<ChatMessage> = lock.withLock { messages.filter { it.peerUserId == peerUserId && it.pinnedUntil != null } }
    override suspend fun incompleteDownloads(): List<ChatMessage> = lock.withLock {
        messages.filter { m -> !m.outgoing && m.attachment?.let { it.localPath == null && it.transfer != TransferState.FAILED && it.transfer != TransferState.DONE } == true }
    }

    override suspend fun setOutgoingStatus(id: String, status: MsgStatus): Boolean = lock.withLock {
        val i = messages.indexOfFirst { it.outgoing && it.id == id }
        if (i < 0 || !outgoingStatusMayReplace(status, messages[i].status)) false
        else { messages[i] = messages[i].copy(status = status); true }
    }

    override suspend fun pendingOutgoing(): List<ChatMessage> = lock.withLock {
        messages.filter { it.outgoing && (it.kind == MsgKind.TEXT || it.kind == MsgKind.GROUP_NOTE || it.kind == MsgKind.CHANGE) && it.status == MsgStatus.PENDING }
    }

    override suspend fun sentUnconfirmed(peerUserId: String, limit: Int): List<ChatMessage> = lock.withLock {
        messages.filter { it.outgoing && (it.kind == MsgKind.TEXT || it.kind == MsgKind.CHANGE) && it.peerUserId == peerUserId && it.status == MsgStatus.SENT }.takeLast(limit)
    }

    override suspend fun markIncomingRead(peerUserId: String): List<ReadMark> = lock.withLock {
        val marks = ArrayList<ReadMark>()
        for (i in messages.indices) {
            val m = messages[i]
            if (!m.outgoing && m.peerUserId == peerUserId && m.kind == MsgKind.TEXT && m.status == MsgStatus.RECEIVED) {
                messages[i] = m.copy(status = MsgStatus.RECEIVED_READ); marks += ReadMark(m.senderUserId ?: m.peerUserId, m.id)
            }
        }
        marks
    }
    override suspend fun addDeliveries(messageId: String, userIds: List<String>) = lock.withLock {
        for (u in userIds) if (deliveries.none { it.messageId == messageId && it.userId == u }) deliveries += Delivery(messageId, u, MsgStatus.PENDING)
    }
    override suspend fun deliveries(messageId: String): List<Delivery> = lock.withLock { deliveries.filter { it.messageId == messageId } }
    override suspend fun setDelivery(messageId: String, userId: String, status: MsgStatus): Boolean = lock.withLock {
        val i = deliveries.indexOfFirst { it.messageId == messageId && it.userId == userId }
        if (i < 0 || !outgoingStatusMayReplace(status, deliveries[i].status)) false
        else { deliveries[i] = deliveries[i].copy(status = status); true }
    }
    override suspend fun sentUnconfirmedTo(userId: String, limit: Int): List<ChatMessage> = lock.withLock {
        val ids = deliveries.filter { it.userId == userId && it.status == MsgStatus.SENT }.map { it.messageId }.toSet()
        messages.filter { it.outgoing && it.id in ids }.takeLast(limit)
    }
    override suspend fun dropOpenDeliveries(peerUserId: String, userId: String, except: String?): List<String> = lock.withLock {
        val inChat = messages.filter { it.outgoing && it.peerUserId == peerUserId && it.id != except }.map { it.id }.toSet()
        val open = deliveries.filter { it.userId == userId && it.status != MsgStatus.READ && it.messageId in inChat }
        deliveries.removeAll(open)
        open.map { it.messageId }
    }
    override suspend fun dropIncomingNotFrom(peerUserId: String, senders: Set<String>) {
        lock.withLock { messages.removeAll { !it.outgoing && it.peerUserId == peerUserId && it.senderUserId !in senders } }
    }
    override suspend fun enqueueReceipt(peerUserId: String, kind: ReceiptKind, messageIds: List<String>) {
        lock.withLock { val id = UUID.randomUUID().toString(); receipts[id] = PendingReceipt(id, peerUserId, kind, messageIds) }
    }

    override suspend fun pendingReceipts(): List<PendingReceipt> = lock.withLock { receipts.values.toList() }
    override suspend fun clearReceipt(id: String) { lock.withLock { receipts.remove(id) } }
}

/** Where groups live. Implemented in memory (tests, command-line peer) and with Room (the app). */
interface GroupStore {
    suspend fun group(id: String): Group?
    suspend fun groups(): List<Group>
    suspend fun save(group: Group)
    /** Who waits to be let into [groupId], the one who asked first at the top. Kept on an admin's phone only. */
    suspend fun requests(groupId: String): List<JoinRequest> = emptyList()
    /** Remembers that someone asks to be let in; asking again changes nothing. */
    suspend fun addRequest(request: JoinRequest) {}
    suspend fun dropRequest(groupId: String, userId: String) {}
}

class InMemoryGroupStore : GroupStore {
    private val all = java.util.concurrent.ConcurrentHashMap<String, Group>()
    override suspend fun group(id: String): Group? = all[id]
    override suspend fun groups(): List<Group> = all.values.sortedBy { it.createdAt }
    override suspend fun save(group: Group) { all[group.id] = group }
    private val waiting = java.util.concurrent.CopyOnWriteArrayList<JoinRequest>()
    override suspend fun requests(groupId: String): List<JoinRequest> = waiting.filter { it.groupId == groupId }.sortedBy { it.at }
    override suspend fun addRequest(request: JoinRequest) { if (waiting.none { it.groupId == request.groupId && it.userId == request.userId }) waiting += request }
    override suspend fun dropRequest(groupId: String, userId: String) { waiting.removeIf { it.groupId == groupId && it.userId == userId } }
}
