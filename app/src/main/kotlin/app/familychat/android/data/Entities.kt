package app.familychat.android.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/** This device's account: exactly one row ([id] = 0) once the user has joined. */
@Entity(tableName = "account")
class AccountEntity(
    val userId: String,
    val deviceId: Int,
    val token: String,
    val isAdmin: Boolean,
    val displayName: String,
    val about: String,
    val registrationId: Int,
    /** `IdentityKeyPair.serialize()` — the private identity key; protected by the database encryption. */
    val identityKeyPair: ByteArray,
    /** Next free id for one-time prekeys; ids 1..101 are used by `KeyMaterial.generateInitial`. */
    val nextPreKeyId: Int = FIRST_REPLENISH_PRE_KEY_ID,
    @PrimaryKey val id: Int = 0,
) {
    init {
        require(id == 0) { "the account table has a single row with id 0" }
    }

    fun copy(
        userId: String = this.userId,
        deviceId: Int = this.deviceId,
        token: String = this.token,
        isAdmin: Boolean = this.isAdmin,
        displayName: String = this.displayName,
        about: String = this.about,
        registrationId: Int = this.registrationId,
        identityKeyPair: ByteArray = this.identityKeyPair,
        nextPreKeyId: Int = this.nextPreKeyId,
    ) = AccountEntity(userId, deviceId, token, isAdmin, displayName, about, registrationId, identityKeyPair, nextPreKeyId)

    override fun equals(other: Any?): Boolean =
        this === other || (
            other is AccountEntity && userId == other.userId && deviceId == other.deviceId && token == other.token &&
                isAdmin == other.isAdmin && displayName == other.displayName && about == other.about &&
                registrationId == other.registrationId && identityKeyPair.contentEquals(other.identityKeyPair) &&
                nextPreKeyId == other.nextPreKeyId
            )

    override fun hashCode(): Int =
        java.util.Objects.hash(userId, deviceId, token, isAdmin, displayName, about, registrationId, nextPreKeyId) * 31 +
            identityKeyPair.contentHashCode()

    /** Never prints the token or the identity key, so an account can be logged safely. */
    override fun toString(): String = "AccountEntity(userId=$userId, deviceId=$deviceId, isAdmin=$isAdmin, displayName=$displayName)"

    companion object {
        const val FIRST_REPLENISH_PRE_KEY_ID = 102
    }
}

/** Cached family member. [removed]: no longer on the server, kept only because a chat with them exists. */
@Entity(tableName = "contacts")
data class ContactEntity(
    @PrimaryKey val userId: String,
    val displayName: String,
    val about: String,
    val avatarVersion: Int,
    val isAdmin: Boolean,
    val removed: Boolean = false,
)

/** One chat bubble (or notice). Mirrors core's `ChatMessage`; [status] and [kind] are the enum names. */
@Entity(
    tableName = "messages",
    primaryKeys = ["peerUserId", "outgoing", "id"],
    indices = [Index("peerUserId", "sentAt"), Index("peerUserId", "localOrder"), Index("localOrder")],
)
data class MessageEntity(
    val id: String,
    val peerUserId: String,
    val outgoing: Boolean,
    val body: String,
    val sentAt: Long,
    val serverTimestamp: Long?,
    val status: String,
    val kind: String,
    /** Insertion counter: the order in which this phone learned of the messages. Assigned by the DAO. */
    val localOrder: Long = 0,
    // The message's file, if it has one (mirrors core's `MessageAttachment`); all null for a plain message.
    // Added in schema version 2, so every column is nullable.
    val attKind: String? = null,
    val attMime: String? = null,
    val attFileName: String? = null,
    val attSize: Long? = null,
    val attWidth: Int? = null,
    val attHeight: Int? = null,
    val attDurationMs: Long? = null,
    val attPreview: String? = null,
    val attMediaId: String? = null,
    val attKey: String? = null,
    val attDigest: String? = null,
    val attLocalPath: String? = null,
    val attTransfer: String? = null,
    val attFailure: String? = null,
    /** True for a round video note; null for everything else. */
    val attRound: Boolean? = null,
    /** A voice message's sound as bars, base64. */
    val attWaveform: String? = null,
    /** Who wrote an incoming message of a group chat (schema version 3); null in a one-to-one chat. */
    val sender: String? = null,
    // What can happen to a message after it was sent (schema version 5).
    /** The message this one answers, as JSON (protocol's `Quote`). */
    val replyTo: String? = null,
    @ColumnInfo(defaultValue = "0") val forwarded: Boolean = false,
    val editedAt: Long? = null,
    @ColumnInfo(defaultValue = "0") val deleted: Boolean = false,
    @ColumnInfo(defaultValue = "0") val starred: Boolean = false,
    /** When this phone learned that an outgoing message arrived, and that it was read (schema version 6). */
    val deliveredAt: Long? = null,
    val readAt: Long? = null,
    /** What a web address in the words leads to (schema version 8), as JSON. */
    val preview: String? = null,
    /** Pinned to the top of the chat until then, and when that was decided (schema version 9). */
    val pinnedUntil: Long? = null,
    val pinnedAt: Long? = null,
    /** Who reacted with what, as a JSON object (user id → emoji); null for none. */
    val reactions: String? = null,
    /** A place, contact, poll or event the message carries (schema version 11), as JSON; null for none. */
    val share: String? = null,
    /** What people answered to a poll or an event, as a JSON object (user id → answer); null for none. */
    val answers: String? = null,
    /** Schema version 14. The people the words call by name, as a JSON list of user ids (or "all"); null for none. */
    val mentions: String? = null,
    /** Schema version 14. The group admin who took the message back; null: its writer, or it is not deleted. */
    val deletedBy: String? = null,
    /** A message from before this person came to the group: who passed it on. */
    val sharedBy: String? = null,
)

/** A group as this phone knows it (mirrors core's `Group`; its members are in [GroupMemberEntity]). */
@Entity(tableName = "chat_groups")
data class GroupEntity(
    @PrimaryKey val id: String,
    val name: String,
    val description: String,
    /** A small JPEG, base64. */
    val photo: String?,
    val revision: Long,
    val lastEditor: String,
    val createdAt: Long,
    /** Schema version 4. */
    @ColumnInfo(defaultValue = "0") val selfSince: Long = 0,
    /** Schema version 14. Who may do what, as JSON (protocol's `GroupSettings`); null: nothing was ever said (its admins decide). */
    val settings: String? = null,
)

/** [position] keeps the members in the order the group lists them; [since] is the revision at which the person was added. */
@Entity(tableName = "group_members", primaryKeys = ["groupId", "userId"])
data class GroupMemberEntity(val groupId: String, val userId: String, val admin: Boolean, val position: Int, @ColumnInfo(defaultValue = "0") val since: Long = 0)

/** How far one outgoing group message has got with one member; [status] is a `MsgStatus` name. */
@Entity(tableName = "deliveries", primaryKeys = ["messageId", "userId"], indices = [Index("userId", "status")])
data class DeliveryEntity(val messageId: String, val userId: String, val status: String,
                          /** When this phone learned of it (schema version 6). */
                          val deliveredAt: Long? = null, val readAt: Long? = null)

/** What someone has written in a chat but not sent yet (schema version 6). */
@Entity(tableName = "drafts")
data class DraftEntity(@PrimaryKey val peerUserId: String, val text: String, val updatedAt: Long)

/**
 * A message written now that is to go out at [sendAt] (schema version 7). It exists on this phone only until then;
 * when it goes out, the message is sent under the same [id]. [failed]: it could not be handed over when its time
 * came (the chat no longer takes messages) and waits for the person to decide.
 */
@Entity(tableName = "scheduled", indices = [Index("sendAt")])
data class ScheduledEntity(
    @PrimaryKey val id: String,
    val peerUserId: String,
    val body: String,
    val sendAt: Long,
    val createdAt: Long,
    @ColumnInfo(defaultValue = "0") val failed: Boolean = false,
)

/** A delivered/read receipt that still has to be sent. [messageIds] is a JSON array of strings. */
@Entity(tableName = "receipts")
data class ReceiptEntity(
    @PrimaryKey val id: String,
    val peerUserId: String,
    val kind: String,
    val messageIds: String,
)

// ---- Signal protocol state. Every `record` is libsignal's own serialize() output.

@Entity(tableName = "sessions", primaryKeys = ["name", "deviceId"])
class SessionEntity(val name: String, val deviceId: Int, @ColumnInfo(typeAffinity = ColumnInfo.BLOB) val record: ByteArray)

@Entity(tableName = "prekeys")
class PreKeyEntity(@PrimaryKey val id: Int, @ColumnInfo(typeAffinity = ColumnInfo.BLOB) val record: ByteArray)

@Entity(tableName = "signed_prekeys")
class SignedPreKeyEntity(@PrimaryKey val id: Int, @ColumnInfo(typeAffinity = ColumnInfo.BLOB) val record: ByteArray)

@Entity(tableName = "kyber_prekeys")
class KyberPreKeyEntity(@PrimaryKey val id: Int, @ColumnInfo(typeAffinity = ColumnInfo.BLOB) val record: ByteArray)

/**
 * Base keys the last-resort Kyber prekey has already been used with (base64 of the public key),
 * so a replayed first message can be rejected.
 */
@Entity(tableName = "kyber_base_keys", primaryKeys = ["kyberPreKeyId", "signedPreKeyId", "baseKey"])
data class KyberBaseKeyEntity(val kyberPreKeyId: Int, val signedPreKeyId: Int, val baseKey: String)

/** Last identity key seen for a peer device (trust on first use). */
@Entity(tableName = "identities", primaryKeys = ["name", "deviceId"])
class IdentityEntity(val name: String, val deviceId: Int, @ColumnInfo(typeAffinity = ColumnInfo.BLOB) val identityKey: ByteArray)

@Entity(tableName = "sender_keys", primaryKeys = ["name", "deviceId", "distributionId"])
class SenderKeyEntity(
    val name: String,
    val deviceId: Int,
    val distributionId: String,
    @ColumnInfo(typeAffinity = ColumnInfo.BLOB) val record: ByteArray,
)

/** Someone with a group's invitation link who waits for an admin's yes. Kept on an admin's phone. */
@Entity(tableName = "join_requests", primaryKeys = ["groupId", "userId"])
data class JoinRequestEntity(val groupId: String, val userId: String, val at: Long)

/**
 * A status (mirrors core's `Story`): one's own or one that someone sent, kept for the day it is shown. Schema
 * version 16. [state] is the enum name; [audience] and [views] are JSON; the `att…` columns are its photo or video
 * (all null for a status of words alone).
 */
@Entity(tableName = "stories", indices = [Index("authorId")])
data class StoryEntity(
    @PrimaryKey val id: String,
    val authorId: String,
    val mine: Boolean,
    val text: String,
    val background: Int,
    val postedAt: Long,
    val seenAt: Long? = null,
    val liked: Boolean = false,
    val state: String,
    val failure: String? = null,
    /** One's own: the user ids it was sent to, as a JSON list. */
    val audience: String? = null,
    /** One's own: who looked at it, as a JSON list of `{"u": user id, "at": when, "l": liked}`. */
    val views: String? = null,
    val attKind: String? = null,
    val attMime: String? = null,
    val attSize: Long? = null,
    val attWidth: Int? = null,
    val attHeight: Int? = null,
    val attDurationMs: Long? = null,
    val attPreview: String? = null,
    val attMediaId: String? = null,
    val attKey: String? = null,
    val attDigest: String? = null,
    val attLocalPath: String? = null,
    val attTransfer: String? = null,
    val attFailure: String? = null,
)

/** Someone whose statuses this phone's owner does not want to be shown among the others. Schema version 16. */
@Entity(tableName = "story_muted")
data class StoryMutedEntity(@PrimaryKey val userId: String)
