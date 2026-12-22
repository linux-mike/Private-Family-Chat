package app.familychat.android.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import app.familychat.core.chats.ChatPrefs
import app.familychat.core.chats.MAX_PINNED_CHATS
import app.familychat.core.chats.pinned
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.util.UUID

/** What the owner has set for one chat (schema version 10). A chat without a row has nothing set. */
@Entity(tableName = "chat_prefs")
data class ChatPrefsEntity(@PrimaryKey val chatId: String, val archived: Boolean, val pinnedAt: Long?, val mutedUntil: Long?, val markedUnread: Boolean)

/** A list the owner made to narrow the chat list to (schema version 10). Favourites needs no row: it always exists. */
@Entity(tableName = "chat_lists")
data class ChatListEntity(@PrimaryKey val id: String, val name: String, val position: Int)

@Entity(tableName = "chat_list_members", primaryKeys = ["listId", "chatId"], indices = [Index("chatId")])
data class ChatListMemberEntity(val listId: String, val chatId: String)

/** Someone whose messages and calls this phone no longer takes (schema version 10). */
@Entity(tableName = "blocked")
data class BlockedEntity(@PrimaryKey val userId: String, val at: Long)

@Dao
abstract class ChatListDao {
    @Query("SELECT * FROM chat_prefs") abstract fun prefsFlow(): Flow<List<ChatPrefsEntity>>
    @Query("SELECT * FROM chat_prefs") abstract suspend fun allPrefs(): List<ChatPrefsEntity>
    @Query("SELECT * FROM chat_prefs WHERE chatId = :chatId") abstract suspend fun prefs(chatId: String): ChatPrefsEntity?
    @Upsert abstract suspend fun put(prefs: ChatPrefsEntity)
    @Query("DELETE FROM chat_prefs WHERE chatId = :chatId") abstract suspend fun deletePrefs(chatId: String)

    /** Read, change, write as one step, so that two changes at once cannot lose one of them. */
    @Transaction open suspend fun change(chatIds: Collection<String>, change: (ChatPrefs) -> ChatPrefs) {
        for (id in chatIds) {
            val before = prefs(id)?.shown() ?: ChatPrefs()
            val now = change(before)
            if (now == before) continue
            if (now == ChatPrefs()) deletePrefs(id) else put(ChatPrefsEntity(id, now.archived, now.pinnedAt, now.mutedUntil, now.markedUnread))
        }
    }

    /** Pins all of them or none: only [MAX_PINNED_CHATS] chats can be on top. */
    @Transaction open suspend fun pin(chatIds: Collection<String>, at: Long): Boolean {
        val all = allPrefs().associate { it.chatId to it.shown() }
        val fresh = chatIds.filter { all[it]?.pinned != true }
        if (all.values.count { it.pinned } + fresh.size > MAX_PINNED_CHATS) return false
        fresh.forEachIndexed { i, id -> change(listOf(id)) { it.copy(pinnedAt = at + i, archived = false) } }
        return true
    }

    @Query("SELECT * FROM chat_lists ORDER BY position, name") abstract fun listsFlow(): Flow<List<ChatListEntity>>
    @Query("SELECT COALESCE(MAX(position), 0) FROM chat_lists") abstract suspend fun lastPosition(): Int
    @Upsert abstract suspend fun putList(list: ChatListEntity)
    @Query("UPDATE chat_lists SET name = :name WHERE id = :id") abstract suspend fun renameList(id: String, name: String)
    @Query("DELETE FROM chat_lists WHERE id = :id") protected abstract suspend fun deleteListRow(id: String)
    @Query("DELETE FROM chat_list_members WHERE listId = :id") protected abstract suspend fun deleteListMembers(id: String)
    @Transaction open suspend fun deleteList(id: String) { deleteListMembers(id); deleteListRow(id) }

    @Query("SELECT * FROM chat_list_members") abstract fun membersFlow(): Flow<List<ChatListMemberEntity>>
    @Upsert abstract suspend fun putMembers(members: List<ChatListMemberEntity>)
    @Query("DELETE FROM chat_list_members WHERE listId = :listId AND chatId IN (:chatIds)") abstract suspend fun removeMembers(listId: String, chatIds: Collection<String>)
    @Query("DELETE FROM chat_list_members WHERE chatId = :chatId") abstract suspend fun deleteMemberships(chatId: String)
    @Transaction open suspend fun setMembers(listId: String, chatIds: Collection<String>) {
        deleteListMembers(listId)
        putMembers(chatIds.map { ChatListMemberEntity(listId, it) })
    }

    /** A chat that is deleted takes what was set for it along. */
    @Transaction open suspend fun forget(chatId: String) { deletePrefs(chatId); deleteMemberships(chatId) }

    @Query("SELECT userId FROM blocked ORDER BY at DESC") abstract fun blockedFlow(): Flow<List<String>>
    @Query("SELECT userId FROM blocked") abstract suspend fun blocked(): List<String>
    @Upsert abstract suspend fun block(row: BlockedEntity)
    @Query("DELETE FROM blocked WHERE userId = :userId") abstract suspend fun unblock(userId: String)
}

private fun ChatPrefsEntity.shown() = ChatPrefs(archived, pinnedAt, mutedUntil, markedUnread)

/** One of the owner's own lists. */
data class ChatListInfo(val id: String, val name: String)

/**
 * What the owner set for their chats — archived, pinned, muted, marked unread — and the lists they sort them into.
 * All of it is this phone's own business: nothing of it leaves the phone.
 */
class ChatPrefsStore(db: AppDb, private val clock: () -> Long = System::currentTimeMillis) {
    private val dao = db.chatListDao()

    /** By chat; a chat that is not in it has nothing set. */
    fun prefs(): Flow<Map<String, ChatPrefs>> = dao.prefsFlow().map { rows -> rows.associate { it.chatId to it.shown() } }.distinctUntilChanged()
    suspend fun of(chatId: String): ChatPrefs = dao.prefs(chatId)?.shown() ?: ChatPrefs()

    /** Into the archive or back. A chat that goes into the archive is no longer pinned. */
    suspend fun archive(chatIds: Collection<String>, archived: Boolean) = dao.change(chatIds) { it.copy(archived = archived, pinnedAt = if (archived) null else it.pinnedAt) }
    /** False, and nothing changed, if that would be more than [MAX_PINNED_CHATS] pinned chats. */
    suspend fun pin(chatIds: Collection<String>): Boolean = dao.pin(chatIds, clock())
    suspend fun unpin(chatIds: Collection<String>) = dao.change(chatIds) { it.copy(pinnedAt = null) }
    /** [until]: see `muteUntil`; null takes the mute off. */
    suspend fun mute(chatIds: Collection<String>, until: Long?) = dao.change(chatIds) { it.copy(mutedUntil = until) }
    suspend fun markUnread(chatIds: Collection<String>, unread: Boolean) = dao.change(chatIds) { it.copy(markedUnread = unread) }

    // ---- lists

    fun lists(): Flow<List<ChatListInfo>> = dao.listsFlow().map { rows -> rows.map { ChatListInfo(it.id, it.name) } }.distinctUntilChanged()
    /** By chat: the lists it is in (the id of Favourites among them, if it is one). */
    fun memberships(): Flow<Map<String, Set<String>>> =
        dao.membersFlow().map { rows -> rows.groupBy({ it.chatId }, { it.listId }).mapValues { it.value.toSet() } }.distinctUntilChanged()

    suspend fun createList(name: String, chatIds: Collection<String> = emptyList()): String {
        val id = UUID.randomUUID().toString()
        dao.putList(ChatListEntity(id, cleanName(name), dao.lastPosition() + 1))
        dao.putMembers(chatIds.map { ChatListMemberEntity(id, it) })
        return id
    }
    suspend fun renameList(id: String, name: String) = dao.renameList(id, cleanName(name))
    suspend fun deleteList(id: String) = dao.deleteList(id)
    suspend fun addToList(listId: String, chatIds: Collection<String>) = dao.putMembers(chatIds.map { ChatListMemberEntity(listId, it) })
    suspend fun removeFromList(listId: String, chatIds: Collection<String>) = dao.removeMembers(listId, chatIds)
    suspend fun setListChats(listId: String, chatIds: Collection<String>) = dao.setMembers(listId, chatIds)

    /** The chat was deleted. */
    suspend fun forget(chatId: String) = dao.forget(chatId)

    // ---- blocked people

    /** Newest first. */
    fun blocked(): Flow<List<String>> = dao.blockedFlow().distinctUntilChanged()
    suspend fun blockedNow(): Set<String> = dao.blocked().toSet()
    suspend fun block(userId: String) = dao.block(BlockedEntity(userId, clock()))
    suspend fun unblock(userId: String) = dao.unblock(userId)

    private fun cleanName(name: String): String {
        val clean = name.trim().replace(Regex("\\s+"), " ")
        require(clean.isNotEmpty() && clean.length <= MAX_LIST_NAME) { "a list needs a name of 1 to $MAX_LIST_NAME characters" }
        return clean
    }

    companion object { const val MAX_LIST_NAME = 30 }
}
