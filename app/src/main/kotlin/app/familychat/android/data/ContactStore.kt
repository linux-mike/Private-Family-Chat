package app.familychat.android.data

import app.familychat.protocol.Member
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** Local copy of the family's member list. */
class ContactStore(db: AppDb) {
    private val dao = db.contactDao()

    /**
     * Makes the cache match the server's list: everyone in [members] except [selfUserId] is
     * stored (and no longer `removed`); a contact missing from the list is kept with
     * `removed = true` if a chat with them exists and deleted otherwise.
     */
    suspend fun replaceAll(members: List<Member>, selfUserId: String) {
        dao.replaceAll(
            members.filter { it.userId != selfUserId }.map {
                ContactEntity(it.userId, it.displayName, it.about, it.avatarVersion, it.isAdmin, removed = false)
            },
        )
    }

    /** Current members (not removed ones), sorted by name ignoring case. */
    fun contacts(): Flow<List<ContactEntity>> = dao.activeFlow().map { list ->
        list.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER, ContactEntity::displayName).thenBy(ContactEntity::userId))
    }

    fun contact(userId: String): Flow<ContactEntity?> = dao.flow(userId)
    fun flow(userId: String): Flow<ContactEntity?> = dao.flow(userId)

    /** Everyone this phone knows by id, people who are no longer on the server included (for names in group chats). */
    fun byId(): Flow<Map<String, ContactEntity>> = dao.allFlow().map { list -> list.associateBy { it.userId } }

    suspend fun get(userId: String): ContactEntity? = dao.get(userId)
}
