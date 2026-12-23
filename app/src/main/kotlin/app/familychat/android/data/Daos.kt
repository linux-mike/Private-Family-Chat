package app.familychat.android.data

import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
abstract class AccountDao {
    @Query("SELECT * FROM account WHERE id = 0")
    abstract suspend fun get(): AccountEntity?

    @Query("SELECT * FROM account WHERE id = 0")
    abstract fun flow(): Flow<AccountEntity?>

    /** Blocking read for [RoomSignalStore]; not for the main thread. */
    @Query("SELECT identityKeyPair, registrationId FROM account WHERE id = 0")
    abstract fun identityBlocking(): LocalIdentityRow?

    @Upsert
    abstract suspend fun upsert(account: AccountEntity)

    @Query("UPDATE account SET displayName = :displayName, about = :about WHERE id = 0")
    abstract suspend fun updateProfile(displayName: String, about: String): Int

    @Query("SELECT nextPreKeyId FROM account WHERE id = 0")
    protected abstract suspend fun nextPreKeyId(): Int?

    @Query("UPDATE account SET nextPreKeyId = nextPreKeyId + :count WHERE id = 0")
    protected abstract suspend fun advancePreKeyId(count: Int): Int

    /** Returns the current next id and moves it forward by [count], atomically. */
    @Transaction
    open suspend fun reservePreKeyIds(count: Int): Int {
        val start = checkNotNull(nextPreKeyId()) { "no account: prekey ids can only be reserved after joining" }
        advancePreKeyId(count)
        return start
    }
}

class LocalIdentityRow(val identityKeyPair: ByteArray, val registrationId: Int)

@Dao
abstract class ContactDao {
    @Query("SELECT * FROM contacts WHERE removed = 0")
    abstract fun activeFlow(): Flow<List<ContactEntity>>

    @Query("SELECT * FROM contacts")
    abstract fun allFlow(): Flow<List<ContactEntity>>

    @Query("SELECT * FROM contacts WHERE userId = :userId")
    abstract fun flow(userId: String): Flow<ContactEntity?>

    @Query("SELECT * FROM contacts WHERE userId = :userId")
    abstract suspend fun get(userId: String): ContactEntity?

    @Query("SELECT * FROM contacts")
    protected abstract suspend fun all(): List<ContactEntity>

    @Upsert
    protected abstract suspend fun upsert(contacts: List<ContactEntity>)

    @Query("UPDATE contacts SET removed = 1 WHERE userId = :userId")
    protected abstract suspend fun markRemoved(userId: String)

    @Query("DELETE FROM contacts WHERE userId = :userId")
    protected abstract suspend fun delete(userId: String)

    // also someone who wrote in a group or is listed in one: their name still has to show there
    @Query(
        "SELECT EXISTS(SELECT 1 FROM messages WHERE peerUserId = :userId OR sender = :userId) " +
            "OR EXISTS(SELECT 1 FROM group_members WHERE userId = :userId)",
    )
    protected abstract suspend fun hasMessages(userId: String): Boolean

    /**
     * [current] becomes the set of active contacts. Anyone else is kept as `removed` if a chat
     * with them exists, and forgotten otherwise.
     */
    @Transaction
    open suspend fun replaceAll(current: List<ContactEntity>) {
        val keep = current.mapTo(HashSet()) { it.userId }
        for (old in all()) {
            if (old.userId in keep) continue
            if (hasMessages(old.userId)) {
                if (!old.removed) markRemoved(old.userId)
            } else {
                delete(old.userId)
            }
        }
        upsert(current)
    }
}

/** Last message of a chat joined with what is known about the peer. */
class ChatSummaryRow(
    @Embedded val message: MessageEntity,
    val contactName: String?,
    val contactAvatarVersion: Int?,
    val contactRemoved: Boolean?,
    val unreadCount: Int,
    val groupName: String? = null,
    val groupPhoto: String? = null,
    /** Display name of who wrote the last message, for group chats. */
    val senderName: String? = null,
)

/**
 * What "clear chat" removes: everything of the chat but changes still on their way out, a group change this phone has
 * yet to announce, and, if asked, starred messages.
 */
private const val CLEARABLE = "peerUserId = :peerUserId AND kind != 'CHANGE' AND NOT (kind = 'GROUP_NOTE' AND outgoing = 1 AND status = 'PENDING') " +
    "AND (:keepStarred = 0 OR starred = 0)"

@Dao
abstract class MessageDao {
    @Query("SELECT EXISTS(SELECT 1 FROM messages WHERE peerUserId = :peerUserId AND outgoing = :outgoing AND id = :id)")
    protected abstract suspend fun exists(peerUserId: String, outgoing: Boolean, id: String): Boolean

    @Query("UPDATE messages SET body = :body WHERE peerUserId = :peerUserId AND outgoing = :outgoing AND id = :id")
    abstract suspend fun setBody(peerUserId: String, outgoing: Boolean, id: String, body: String): Int

    @Query("SELECT COALESCE(MAX(localOrder), 0) + 1 FROM messages")
    protected abstract suspend fun nextLocalOrder(): Long

    @Insert(onConflict = OnConflictStrategy.ABORT)
    protected abstract suspend fun insertRow(message: MessageEntity)

    /** Inserts with the next [MessageEntity.localOrder]; false (and no change) if the message is already stored. */
    @Transaction
    open suspend fun insertIfAbsent(message: MessageEntity): Boolean {
        if (exists(message.peerUserId, message.outgoing, message.id)) return false
        insertRow(message.copy(localOrder = nextLocalOrder()))
        return true
    }

    @Query("SELECT * FROM messages WHERE outgoing = 1 AND id = :id ORDER BY localOrder LIMIT 1")
    abstract suspend fun outgoing(id: String): MessageEntity?

    @Query("SELECT * FROM messages WHERE peerUserId = :peerUserId AND outgoing = :outgoing AND id = :id")
    abstract suspend fun message(peerUserId: String, outgoing: Boolean, id: String): MessageEntity?

    @Update
    protected abstract suspend fun updateRow(message: MessageEntity)

    @Query("DELETE FROM messages WHERE peerUserId = :peerUserId AND outgoing = :outgoing AND id = :id")
    protected abstract suspend fun deleteRow(peerUserId: String, outgoing: Boolean, id: String): Int

    @Query("DELETE FROM deliveries WHERE messageId = :messageId")
    protected abstract suspend fun deleteDeliveriesOf(messageId: String)

    /** Removes one message, and for a sent one the record of whom it reached; false if there was none. */
    @Transaction
    open suspend fun deleteMessage(peerUserId: String, outgoing: Boolean, id: String): Boolean {
        if (deleteRow(peerUserId, outgoing, id) == 0) return false
        if (outgoing) deleteDeliveriesOf(id)
        return true
    }

    /** Starred messages of every chat, newest first. */
    @Query("SELECT * FROM messages WHERE starred = 1 AND kind = 'TEXT' ORDER BY localOrder DESC")
    abstract fun starredFlow(): Flow<List<MessageEntity>>

    /** Rewrites one message's row with [change] of it; false if there is no such message or [change] returns null. */
    @Transaction
    open suspend fun change(peerUserId: String, outgoing: Boolean, id: String, change: (MessageEntity) -> MessageEntity?): Boolean {
        val current = message(peerUserId, outgoing, id) ?: return false
        updateRow(change(current) ?: return false)
        return true
    }

    @Query(
        "SELECT * FROM messages WHERE outgoing = 0 AND attKind IS NOT NULL AND attLocalPath IS NULL " +
            "AND attTransfer IN ('NONE', 'IN_PROGRESS') ORDER BY localOrder",
    )
    abstract suspend fun incompleteDownloads(): List<MessageEntity>

    @Query("SELECT * FROM messages WHERE peerUserId = :peerUserId AND pinnedUntil IS NOT NULL AND kind = 'TEXT'")
    abstract suspend fun pinned(peerUserId: String): List<MessageEntity>

    /** The chat's messages that carry a file, newest first. */
    @Query("SELECT * FROM messages WHERE peerUserId = :peerUserId AND attKind IS NOT NULL AND kind = 'TEXT' ORDER BY localOrder DESC")
    abstract fun mediaFlow(peerUserId: String): Flow<List<MessageEntity>>

    @Query("SELECT attLocalPath FROM messages WHERE peerUserId = :peerUserId AND attLocalPath IS NOT NULL")
    abstract suspend fun localFiles(peerUserId: String): List<String>

    @Query("UPDATE messages SET status = :status WHERE peerUserId = :peerUserId AND outgoing = :outgoing AND id = :id")
    protected abstract suspend fun setStatus(peerUserId: String, outgoing: Boolean, id: String, status: String): Int

    @Query("UPDATE messages SET deliveredAt = COALESCE(deliveredAt, :at) WHERE outgoing = 1 AND id = :id")
    protected abstract suspend fun noteDelivered(id: String, at: Long)

    /** What was read has arrived, too. */
    @Query("UPDATE messages SET readAt = COALESCE(readAt, :at), deliveredAt = COALESCE(deliveredAt, :at) WHERE outgoing = 1 AND id = :id")
    protected abstract suspend fun noteRead(id: String, at: Long)

    /**
     * Sets the status of outgoing message [id] if [mayReplace] (new, current) allows it; true if it changed.
     * [at] is kept as the moment it was delivered or read, for "message info".
     */
    @Transaction
    open suspend fun updateOutgoingStatus(id: String, status: String, at: Long, mayReplace: (current: String) -> Boolean): Boolean {
        val current = outgoing(id) ?: return false
        if (!mayReplace(current.status)) return false
        if (setStatus(current.peerUserId, true, id, status) == 0) return false
        when (status) { "DELIVERED" -> noteDelivered(id, at); "READ" -> noteRead(id, at) }
        return true
    }

    @Query("SELECT * FROM messages WHERE outgoing = 1 AND kind IN ('TEXT', 'GROUP_NOTE', 'CHANGE') AND status = 'PENDING' ORDER BY localOrder")
    abstract suspend fun pendingOutgoing(): List<MessageEntity>

    /** The newest [limit] messages of a chat that are there to read, newest first. */
    @Query("SELECT * FROM messages WHERE peerUserId = :peerUserId AND kind = 'TEXT' AND deleted = 0 AND sentAt >= :since ORDER BY localOrder DESC LIMIT :limit")
    abstract suspend fun lastWrittenNewestFirst(peerUserId: String, since: Long, limit: Int): List<MessageEntity>

    /** The newest [limit] matching messages, newest first. */
    @Query(
        "SELECT * FROM messages WHERE peerUserId = :peerUserId AND outgoing = 1 AND kind IN ('TEXT', 'CHANGE') AND status = 'SENT' " +
            "ORDER BY localOrder DESC LIMIT :limit",
    )
    abstract suspend fun sentUnconfirmedNewestFirst(peerUserId: String, limit: Int): List<MessageEntity>

    @Query(
        "SELECT id, COALESCE(sender, peerUserId) AS senderUserId FROM messages " +
            "WHERE peerUserId = :peerUserId AND outgoing = 0 AND kind = 'TEXT' AND status = 'RECEIVED' ORDER BY localOrder",
    )
    protected abstract suspend fun unreadIncoming(peerUserId: String): List<ReadMarkRow>

    @Query(
        "UPDATE messages SET status = 'RECEIVED_READ' " +
            "WHERE peerUserId = :peerUserId AND outgoing = 0 AND kind = 'TEXT' AND status = 'RECEIVED'",
    )
    protected abstract suspend fun setIncomingRead(peerUserId: String)

    @Transaction
    open suspend fun markIncomingRead(peerUserId: String): List<ReadMarkRow> {
        val marks = unreadIncoming(peerUserId)
        if (marks.isNotEmpty()) setIncomingRead(peerUserId)
        return marks
    }

    // ---- group messages: one delivery per member

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun insertDeliveries(rows: List<DeliveryEntity>)

    @Query("SELECT * FROM deliveries WHERE messageId = :messageId")
    abstract suspend fun deliveries(messageId: String): List<DeliveryEntity>

    @Query("SELECT * FROM deliveries WHERE messageId = :messageId")
    abstract fun deliveriesFlow(messageId: String): Flow<List<DeliveryEntity>>

    @Query("SELECT * FROM messages WHERE outgoing = 1 AND id = :id ORDER BY localOrder LIMIT 1")
    abstract fun outgoingFlow(id: String): Flow<MessageEntity?>

    @Query("SELECT status FROM deliveries WHERE messageId = :messageId AND userId = :userId")
    protected abstract suspend fun deliveryStatus(messageId: String, userId: String): String?

    @Query("UPDATE deliveries SET status = :status WHERE messageId = :messageId AND userId = :userId")
    protected abstract suspend fun setDeliveryStatus(messageId: String, userId: String, status: String)

    @Query("UPDATE deliveries SET deliveredAt = COALESCE(deliveredAt, :at) WHERE messageId = :messageId AND userId = :userId")
    protected abstract suspend fun noteDeliveredTo(messageId: String, userId: String, at: Long)

    @Query("UPDATE deliveries SET readAt = COALESCE(readAt, :at), deliveredAt = COALESCE(deliveredAt, :at) WHERE messageId = :messageId AND userId = :userId")
    protected abstract suspend fun noteReadBy(messageId: String, userId: String, at: Long)

    /** Sets one delivery's status if [mayReplace] (current) allows it; true if it changed. [at]: see [updateOutgoingStatus]. */
    @Transaction
    open suspend fun updateDelivery(messageId: String, userId: String, status: String, at: Long, mayReplace: (current: String) -> Boolean): Boolean {
        val current = deliveryStatus(messageId, userId) ?: return false
        if (!mayReplace(current)) return false
        setDeliveryStatus(messageId, userId, status)
        when (status) { "DELIVERED" -> noteDeliveredTo(messageId, userId, at); "READ" -> noteReadBy(messageId, userId, at) }
        return true
    }

    // ---- messages set for a later time

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun putScheduled(message: ScheduledEntity)

    @Query("SELECT * FROM scheduled WHERE id = :id")
    abstract suspend fun scheduled(id: String): ScheduledEntity?

    @Query("SELECT * FROM scheduled WHERE peerUserId = :peerUserId ORDER BY sendAt, createdAt")
    abstract fun scheduledFlow(peerUserId: String): Flow<List<ScheduledEntity>>

    /** Those whose time has come, the one waiting longest first. */
    @Query("SELECT * FROM scheduled WHERE failed = 0 AND sendAt <= :now ORDER BY sendAt, createdAt")
    abstract suspend fun dueScheduled(now: Long): List<ScheduledEntity>

    /** When the next one is due; null while none waits. */
    @Query("SELECT MIN(sendAt) FROM scheduled WHERE failed = 0")
    abstract fun nextScheduledFlow(): Flow<Long?>

    @Query("UPDATE scheduled SET failed = 1 WHERE id = :id")
    abstract suspend fun failScheduled(id: String)

    @Query("UPDATE scheduled SET sendAt = :sendAt, failed = 0 WHERE id = :id")
    abstract suspend fun moveScheduled(id: String, sendAt: Long): Int

    @Query("DELETE FROM scheduled WHERE id = :id")
    abstract suspend fun deleteScheduled(id: String): Int

    @Query("DELETE FROM scheduled WHERE peerUserId = :peerUserId")
    protected abstract suspend fun deleteScheduledOfChat(peerUserId: String)

    // ---- drafts

    @Query("SELECT * FROM drafts")
    abstract fun draftsFlow(): Flow<List<DraftEntity>>

    @Query("SELECT text FROM drafts WHERE peerUserId = :peerUserId")
    abstract suspend fun draft(peerUserId: String): String?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun putDraft(draft: DraftEntity)

    @Query("DELETE FROM drafts WHERE peerUserId = :peerUserId")
    abstract suspend fun deleteDraft(peerUserId: String)

    // ---- search

    /**
     * Messages with words older than [before] (a `localOrder`), newest first, a page at a time: the words are compared
     * outside the database (see the store). Paged by position, not by count, so that a message arriving meanwhile
     * cannot push one into two pages.
     */
    @Query("SELECT * FROM messages WHERE kind = 'TEXT' AND deleted = 0 AND body != '' AND localOrder < :before ORDER BY localOrder DESC LIMIT :limit")
    abstract suspend fun textPage(before: Long, limit: Int): List<MessageEntity>

    /** The newest [limit] outgoing messages whose delivery to [userId] is SENT, newest first. */
    @Query(
        "SELECT m.* FROM messages m JOIN deliveries d ON d.messageId = m.id " +
            "WHERE m.outgoing = 1 AND d.userId = :userId AND d.status = 'SENT' ORDER BY m.localOrder DESC LIMIT :limit",
    )
    abstract suspend fun sentUnconfirmedToNewestFirst(userId: String, limit: Int): List<MessageEntity>

    @Query(
        "SELECT d.messageId FROM deliveries d JOIN messages m ON m.id = d.messageId AND m.outgoing = 1 " +
            "WHERE m.peerUserId = :peerUserId AND d.userId = :userId AND d.status != 'READ' AND (:except IS NULL OR d.messageId != :except)",
    )
    protected abstract suspend fun openDeliveries(peerUserId: String, userId: String, except: String?): List<String>

    @Query("DELETE FROM deliveries WHERE userId = :userId AND messageId IN (:messageIds)")
    protected abstract suspend fun deleteDeliveries(userId: String, messageIds: List<String>)

    /** Forgets the not-yet-read deliveries to [userId] in one chat; returns the messages they belonged to. */
    @Transaction
    open suspend fun dropOpenDeliveries(peerUserId: String, userId: String, except: String?): List<String> {
        val ids = openDeliveries(peerUserId, userId, except)
        ids.chunked(500).forEach { deleteDeliveries(userId, it) }
        return ids
    }

    @Query("DELETE FROM messages WHERE peerUserId = :peerUserId AND outgoing = 0 AND (sender IS NULL OR sender NOT IN (:senders))")
    abstract suspend fun dropIncomingNotFrom(peerUserId: String, senders: List<String>)

    // What carries a reaction, an edit or a deletion to the other phones (kind CHANGE) is never shown.
    @Query("SELECT * FROM messages WHERE peerUserId = :peerUserId AND kind NOT IN ('CHANGE', 'CLEARED') ORDER BY localOrder")
    abstract fun messagesFlow(peerUserId: String): Flow<List<MessageEntity>>

    @Query("SELECT * FROM messages WHERE kind = 'CALL' ORDER BY localOrder DESC LIMIT 300")
    abstract fun callsFlow(): Flow<List<MessageEntity>>

    /** Messages whose event carries a call (what is not one is sorted out by whoever reads the list). */
    @Query("SELECT * FROM messages WHERE deleted = 0 AND share LIKE '%\"call\":\"%' ORDER BY localOrder DESC LIMIT 500")
    abstract fun eventCallsFlow(): Flow<List<MessageEntity>>

    @Query(
        "SELECT m.*, c.displayName AS contactName, c.avatarVersion AS contactAvatarVersion, c.removed AS contactRemoved, " +
            "(SELECT COUNT(*) FROM messages u WHERE u.peerUserId = m.peerUserId AND u.outgoing = 0 " +
            "AND u.kind = 'TEXT' AND u.status = 'RECEIVED') AS unreadCount, " +
            "g.name AS groupName, g.photo AS groupPhoto, s.displayName AS senderName " +
            "FROM messages m LEFT JOIN contacts c ON c.userId = m.peerUserId " +
            "LEFT JOIN chat_groups g ON m.peerUserId = 'g:' || g.id " +
            "LEFT JOIN contacts s ON s.userId = m.sender " +
            "WHERE m.localOrder = (SELECT MAX(x.localOrder) FROM messages x WHERE x.peerUserId = m.peerUserId AND x.kind != 'CHANGE') " +
            // a chat whose group has not been announced to this phone yet stays out of sight
            "AND (m.peerUserId NOT LIKE 'g:%' OR g.id IS NOT NULL) " +
            "ORDER BY m.localOrder DESC",
    )
    abstract fun chatsFlow(): Flow<List<ChatSummaryRow>>

    @Query("DELETE FROM messages WHERE peerUserId = :peerUserId")
    protected abstract suspend fun deleteMessages(peerUserId: String)

    @Query(
        "DELETE FROM contacts WHERE userId = :peerUserId AND removed = 1 " +
            "AND NOT EXISTS(SELECT 1 FROM messages WHERE sender = :peerUserId) AND NOT EXISTS(SELECT 1 FROM group_members WHERE userId = :peerUserId)",
    )
    protected abstract suspend fun deleteRemovedContact(peerUserId: String)

    /** Deletes the chat's messages; a contact that only existed for this chat (removed member) goes too. */
    @Query("DELETE FROM deliveries WHERE messageId IN (SELECT id FROM messages WHERE peerUserId = :peerUserId AND outgoing = 1)")
    protected abstract suspend fun deleteChatDeliveries(peerUserId: String)

    @Query("SELECT attLocalPath FROM messages WHERE attLocalPath IS NOT NULL AND $CLEARABLE")
    protected abstract suspend fun clearableFiles(peerUserId: String, keepStarred: Boolean): List<String>

    @Query("DELETE FROM deliveries WHERE messageId IN (SELECT id FROM messages WHERE outgoing = 1 AND $CLEARABLE)")
    protected abstract suspend fun clearDeliveries(peerUserId: String, keepStarred: Boolean)

    @Query("DELETE FROM messages WHERE $CLEARABLE")
    protected abstract suspend fun clearMessages(peerUserId: String, keepStarred: Boolean)

    @Query("SELECT * FROM messages WHERE peerUserId = :peerUserId AND kind != 'CHANGE' ORDER BY localOrder DESC LIMIT 1")
    protected abstract suspend fun lastOfChat(peerUserId: String): MessageEntity?

    @Query("SELECT DISTINCT attLocalPath FROM messages WHERE attLocalPath IN (:paths)")
    protected abstract suspend fun stillUsed(paths: List<String>): List<String>

    /**
     * Empties the chat and leaves [marker] in it, so that the chat stays in the list. With [keepStarred] starred
     * messages stay. Returns the files of the removed messages that no other message refers to.
     */
    @Transaction
    open suspend fun clearChat(peerUserId: String, keepStarred: Boolean, marker: MessageEntity): List<String> {
        val files = clearableFiles(peerUserId, keepStarred)
        val last = lastOfChat(peerUserId)
        clearDeliveries(peerUserId, keepStarred)
        clearMessages(peerUserId, keepStarred)
        // If something stays (a starred message, say), the chat is in the list anyway, with that. Otherwise the
        // line takes the place and the time of what was last in the chat: emptying a chat is no news in it.
        if (lastOfChat(peerUserId) == null) {
            insertRow(if (last == null) marker.copy(localOrder = nextLocalOrder())
                      else marker.copy(localOrder = last.localOrder, sentAt = last.sentAt, serverTimestamp = last.serverTimestamp))
        }
        val used = files.chunked(500).flatMap { stillUsed(it) }.toSet()
        return files.filter { it !in used }.distinct()
    }

    @Query("UPDATE chat_groups SET name = '', description = '', photo = NULL WHERE 'g:' || id = :peerUserId")
    protected abstract suspend fun forgetGroupOfChat(peerUserId: String)

    @Query("DELETE FROM group_members WHERE 'g:' || groupId = :peerUserId")
    protected abstract suspend fun deleteGroupMembersOfChat(peerUserId: String)

    /**
     * For a group chat the group goes too — the screens only offer this once this person is out of it. Its id, and
     * since when this phone was in it, stay: a late message or change for the group must be recognised as one for a
     * group this phone has left, not taken for a new group (which would bring the chat back with an input bar that
     * writes to nobody).
     */
    @Transaction
    open suspend fun deleteChat(peerUserId: String) {
        deleteChatDeliveries(peerUserId)
        deleteMessages(peerUserId)
        deleteDraft(peerUserId)
        deleteScheduledOfChat(peerUserId)
        deleteRemovedContact(peerUserId)
        forgetGroupOfChat(peerUserId)
        deleteGroupMembersOfChat(peerUserId)
    }

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun insertReceipt(receipt: ReceiptEntity)

    @Query("SELECT * FROM receipts ORDER BY rowid")
    abstract suspend fun receipts(): List<ReceiptEntity>

    @Query("DELETE FROM receipts WHERE id = :id")
    abstract suspend fun deleteReceipt(id: String)
}

class ReadMarkRow(val id: String, val senderUserId: String)

@Dao
abstract class GroupDao {
    @Query("SELECT * FROM join_requests WHERE groupId = :groupId ORDER BY at, userId")
    abstract suspend fun requests(groupId: String): List<JoinRequestEntity>

    @Query("SELECT * FROM join_requests WHERE groupId = :groupId ORDER BY at, userId")
    abstract fun requestsFlow(groupId: String): Flow<List<JoinRequestEntity>>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun addRequest(request: JoinRequestEntity)

    @Query("DELETE FROM join_requests WHERE groupId = :groupId AND userId = :userId")
    abstract suspend fun dropRequest(groupId: String, userId: String)

    @Query("SELECT * FROM chat_groups WHERE id = :id")
    abstract suspend fun group(id: String): GroupEntity?

    @Query("SELECT * FROM chat_groups ORDER BY createdAt, id")
    abstract suspend fun groups(): List<GroupEntity>

    @Query("SELECT * FROM group_members WHERE groupId = :groupId ORDER BY position")
    abstract suspend fun members(groupId: String): List<GroupMemberEntity>

    @Query("SELECT * FROM chat_groups WHERE id = :id")
    abstract fun groupFlow(id: String): Flow<GroupEntity?>

    @Query("SELECT * FROM group_members WHERE groupId = :groupId ORDER BY position")
    abstract fun membersFlow(groupId: String): Flow<List<GroupMemberEntity>>

    @Query("SELECT * FROM chat_groups ORDER BY name COLLATE NOCASE")
    abstract fun groupsFlow(): Flow<List<GroupEntity>>

    @Query("SELECT * FROM group_members ORDER BY groupId, position")
    abstract fun allMembersFlow(): Flow<List<GroupMemberEntity>>

    @Upsert
    protected abstract suspend fun put(group: GroupEntity)

    @Query("DELETE FROM group_members WHERE groupId = :groupId")
    protected abstract suspend fun clearMembers(groupId: String)

    @Insert
    protected abstract suspend fun putMembers(members: List<GroupMemberEntity>)

    @Transaction
    open suspend fun save(group: GroupEntity, members: List<GroupMemberEntity>) {
        put(group)
        clearMembers(group.id)
        putMembers(members)
    }
}

/**
 * Blocking access to the Signal protocol tables for [RoomSignalStore] (libsignal's store
 * interfaces are synchronous). Never call on the main thread.
 */
@Dao
abstract class SignalDao {
    // sessions
    @Query("SELECT record FROM sessions WHERE name = :name AND deviceId = :deviceId")
    abstract fun session(name: String, deviceId: Int): ByteArray?

    @Upsert
    abstract fun putSession(session: SessionEntity)

    @Query("SELECT deviceId FROM sessions WHERE name = :name AND deviceId != 1")
    abstract fun subDeviceSessions(name: String): List<Int>

    @Query("DELETE FROM sessions WHERE name = :name AND deviceId = :deviceId")
    abstract fun deleteSession(name: String, deviceId: Int)

    @Query("DELETE FROM sessions WHERE name = :name")
    abstract fun deleteSessions(name: String)

    // one-time EC prekeys
    @Query("SELECT record FROM prekeys WHERE id = :id")
    abstract fun preKey(id: Int): ByteArray?

    @Upsert
    abstract fun putPreKey(preKey: PreKeyEntity)

    @Query("DELETE FROM prekeys WHERE id = :id")
    abstract fun deletePreKey(id: Int)

    // signed prekeys
    @Query("SELECT record FROM signed_prekeys WHERE id = :id")
    abstract fun signedPreKey(id: Int): ByteArray?

    @Query("SELECT record FROM signed_prekeys ORDER BY id")
    abstract fun signedPreKeys(): List<ByteArray>

    @Upsert
    abstract fun putSignedPreKey(signedPreKey: SignedPreKeyEntity)

    @Query("DELETE FROM signed_prekeys WHERE id = :id")
    abstract fun deleteSignedPreKey(id: Int)

    // Kyber prekeys
    @Query("SELECT record FROM kyber_prekeys WHERE id = :id")
    abstract fun kyberPreKey(id: Int): ByteArray?

    @Query("SELECT record FROM kyber_prekeys ORDER BY id")
    abstract fun kyberPreKeys(): List<ByteArray>

    @Upsert
    abstract fun putKyberPreKey(kyberPreKey: KyberPreKeyEntity)

    @Query("DELETE FROM kyber_prekeys WHERE id = :id")
    abstract fun deleteKyberPreKey(id: Int)

    @Query("SELECT EXISTS(SELECT 1 FROM kyber_base_keys WHERE kyberPreKeyId = :kyberPreKeyId AND signedPreKeyId = :signedPreKeyId AND baseKey = :baseKey)")
    protected abstract fun kyberBaseKeySeen(kyberPreKeyId: Int, signedPreKeyId: Int, baseKey: String): Boolean

    @Insert(onConflict = OnConflictStrategy.ABORT)
    protected abstract fun insertKyberBaseKey(row: KyberBaseKeyEntity)

    /** Remembers the base key; false if it was already recorded for this pair of prekeys. */
    @Transaction
    open fun recordKyberBaseKey(kyberPreKeyId: Int, signedPreKeyId: Int, baseKey: String): Boolean {
        if (kyberBaseKeySeen(kyberPreKeyId, signedPreKeyId, baseKey)) return false
        insertKyberBaseKey(KyberBaseKeyEntity(kyberPreKeyId, signedPreKeyId, baseKey))
        return true
    }

    // identities of peers
    @Query("SELECT identityKey FROM identities WHERE name = :name AND deviceId = :deviceId")
    abstract fun identity(name: String, deviceId: Int): ByteArray?

    @Upsert
    protected abstract fun putIdentity(identity: IdentityEntity)

    /** Stores the key and returns the one that was stored before, if any. */
    @Transaction
    open fun replaceIdentity(name: String, deviceId: Int, identityKey: ByteArray): ByteArray? {
        val previous = identity(name, deviceId)
        if (previous == null || !previous.contentEquals(identityKey)) putIdentity(IdentityEntity(name, deviceId, identityKey))
        return previous
    }

    // sender keys
    @Query("SELECT record FROM sender_keys WHERE name = :name AND deviceId = :deviceId AND distributionId = :distributionId")
    abstract fun senderKey(name: String, deviceId: Int, distributionId: String): ByteArray?

    @Upsert
    abstract fun putSenderKey(senderKey: SenderKeyEntity)

    @Query("DELETE FROM sessions") protected abstract fun clearSessions()
    @Query("DELETE FROM prekeys") protected abstract fun clearPreKeys()
    @Query("DELETE FROM signed_prekeys") protected abstract fun clearSignedPreKeys()
    @Query("DELETE FROM kyber_prekeys") protected abstract fun clearKyberPreKeys()
    @Query("DELETE FROM kyber_base_keys") protected abstract fun clearKyberBaseKeys()
    @Query("DELETE FROM identities") protected abstract fun clearIdentities()
    @Query("DELETE FROM sender_keys") protected abstract fun clearSenderKeys()
    @Query("SELECT EXISTS(SELECT 1 FROM account)") protected abstract fun hasAccount(): Boolean

    /**
     * Empties every Signal table, for a new identity. Refuses (returns false, nothing deleted)
     * when an account exists, because its keys are live.
     */
    @Transaction
    open fun clearForNewIdentity(): Boolean {
        if (hasAccount()) return false
        clearSessions(); clearPreKeys(); clearSignedPreKeys(); clearKyberPreKeys()
        clearKyberBaseKeys(); clearIdentities(); clearSenderKeys()
        return true
    }
}

@Dao
interface StoryDao {
    @Query("SELECT * FROM stories") suspend fun all(): List<StoryEntity>
    @Query("SELECT * FROM stories") fun flow(): Flow<List<StoryEntity>>
    @Query("SELECT * FROM stories WHERE id = :id") suspend fun story(id: String): StoryEntity?
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun put(story: StoryEntity)
    @Query("DELETE FROM stories WHERE id = :id") suspend fun remove(id: String)
    @Query("SELECT userId FROM story_muted") fun mutedFlow(): Flow<List<String>>
    @Query("SELECT userId FROM story_muted") suspend fun muted(): List<String>
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun mute(row: StoryMutedEntity)
    @Query("DELETE FROM story_muted WHERE userId = :userId") suspend fun unmute(userId: String)
}
