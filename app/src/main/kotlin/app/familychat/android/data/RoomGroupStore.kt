package app.familychat.android.data

import kotlinx.coroutines.flow.map
import app.familychat.core.msg.JoinRequest
import app.familychat.protocol.GroupSettings
import app.familychat.protocol.WireJson
import app.familychat.core.msg.Group
import app.familychat.core.msg.GroupMember
import app.familychat.core.msg.GroupStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine

/** core's [GroupStore] on the encrypted Room database, plus what the screens observe. */
class RoomGroupStore(db: AppDb) : GroupStore {
    private val dao = db.groupDao()

    override suspend fun group(id: String): Group? = dao.group(id)?.toGroup(dao.members(id))
    override suspend fun groups(): List<Group> = dao.groups().map { it.toGroup(dao.members(it.id)) }
    override suspend fun save(group: Group) = dao.save(
        GroupEntity(group.id, group.name, group.description, group.photo, group.revision, group.lastEditor, group.createdAt, group.selfSince,
            settings = group.settings.takeIf { it != GroupSettings() }?.let { WireJson.encodeToString(GroupSettings.serializer(), it) }),
        group.members.mapIndexed { i, m -> GroupMemberEntity(group.id, m.userId, m.admin, i, m.since) },
    )

    override suspend fun requests(groupId: String): List<JoinRequest> = dao.requests(groupId).map { JoinRequest(it.groupId, it.userId, it.at) }
    override suspend fun addRequest(request: JoinRequest) = dao.addRequest(JoinRequestEntity(request.groupId, request.userId, request.at))
    override suspend fun dropRequest(groupId: String, userId: String) = dao.dropRequest(groupId, userId)

    /** Who waits to be let into the group, following every change. */
    fun requestsFlow(groupId: String): Flow<List<JoinRequest>> = dao.requestsFlow(groupId).map { all -> all.map { JoinRequest(it.groupId, it.userId, it.at) } }

    /** The group, following every change; null while this phone does not know it. */
    fun groupFlow(id: String): Flow<Group?> = combine(dao.groupFlow(id), dao.membersFlow(id)) { g, members -> g?.toGroup(members) }

    /** Every group this phone knows, by name. */
    fun groupsFlow(): Flow<List<Group>> = combine(dao.groupsFlow(), dao.allMembersFlow()) { groups, members ->
        val byGroup = members.groupBy { it.groupId }
        groups.map { it.toGroup(byGroup[it.id].orEmpty()) }
    }

    private fun GroupEntity.toGroup(members: List<GroupMemberEntity>) =
        Group(id, name, description, photo, members.map { GroupMember(it.userId, it.admin, it.since) }, revision, lastEditor, createdAt, selfSince,
            // what cannot be read (written by a later version of the app) counts as never said
            settings = settings?.let { runCatching { WireJson.decodeFromString(GroupSettings.serializer(), it).sanitized() }.getOrNull() } ?: GroupSettings())
}
