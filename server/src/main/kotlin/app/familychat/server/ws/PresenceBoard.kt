package app.familychat.server.ws

import app.familychat.protocol.MAX_BLOCKED
import app.familychat.server.repo.Blocks
import kotlinx.coroutines.sync.Mutex
import app.familychat.protocol.ClientFrame
import app.familychat.protocol.MAX_WATCHED
import app.familychat.protocol.ServerFrame
import app.familychat.server.http.io
import app.familychat.server.repo.Users
import kotlinx.coroutines.sync.withLock
import java.util.UUID

/**
 * "Online" and "last seen". A phone says when its owner has the app open; whoever has asked about that person is
 * told, and nobody else. The one thing kept is when a person was last seen — and only for those who share it:
 * someone who does not is never shown, and is told nothing about others. And between someone and a person they have
 * blocked, neither is shown to the other.
 */
class PresenceBoard(private val hub: Hub, private val users: Users, private val blocks: Blocks, private val now: () -> Long = System::currentTimeMillis) {
    /** Who has blocked whom, as the database has it; read once, then kept in step here. */
    @Volatile private var blockedBy: Map<UUID, Set<UUID>>? = null
    private val blockLock = Mutex()

    private suspend fun blockLists(): Map<UUID, Set<UUID>> = blockedBy ?: blockLock.withLock { blockedBy ?: io { blocks.all() }.also { blockedBy = it } }

    /** Everyone [user] has blocked, and everyone who has blocked [user]: none of them is told about [user]. */
    private suspend fun apartFrom(user: UUID): Set<UUID> = blockLists().let { all -> all[user].orEmpty() + all.filterValues { user in it }.keys }

    /** How things stand with [id], for someone who may know. */
    private suspend fun state(id: UUID): ServerFrame.Presence {
        val open = hub.isOpen(id)
        return ServerFrame.Presence(id.toString(), open, if (open) null else io { users.lastSeen(listOf(id)) }[id])
    }

    /** [frame] is now the whole list of the people this connection's owner has blocked. */
    suspend fun blocked(conn: Connection, frame: ClientFrame.Blocked) {
        val user = conn.device.userId
        val wanted = frame.userIds.asSequence().take(MAX_BLOCKED).mapNotNull { runCatching { UUID.fromString(it) }.getOrNull() }.toSet()
        val changed = blockLock.withLock {
            val all = blockedBy ?: io { blocks.all() }
            val before = all[user].orEmpty()
            val kept = io { blocks.replace(user, wanted) }
            blockedBy = if (kept.isEmpty()) all - user else all + (user to kept)
            (before - kept) + (kept - before)
        }
        // Each side learns at once how the other now looks to them: nothing to see, or, unblocked, as things stand.
        val apart = apartFrom(user)
        for (other in changed) {
            val hidden = other in apart
            hub.tellWatcher(other, user, if (hidden) ServerFrame.Presence(user.toString(), false, null) else state(user))
            hub.tellWatcher(user, other, if (hidden) ServerFrame.Presence(other.toString(), false, null) else state(other))
        }
    }

    suspend fun report(conn: Connection, frame: ClientFrame.Presence) {
        val user = conn.device.userId
        val wasOpen = conn.open
        conn.shares = frame.share
        conn.open = frame.online && frame.share
        if (frame.share) conn.hidden = false
        when {
            !frame.share -> if (!conn.hidden) {     // once: saying it again changes nothing
                conn.hidden = true
                io { users.setLastSeen(user, null) }
                hub.tellWatchers(user, ServerFrame.Presence(user.toString(), false, null), apartFrom(user))
            }
            conn.open && !wasOpen -> hub.tellWatchers(user, ServerFrame.Presence(user.toString(), true, null), apartFrom(user))
            !conn.open && wasOpen -> closed(user)
        }
    }

    /** The connection is gone: if the app was open on it, this is when its owner was last seen. */
    suspend fun left(conn: Connection) {
        if (!conn.open) return
        conn.open = false
        closed(conn.device.userId)
    }

    private suspend fun closed(user: UUID) {
        if (hub.isOpen(user)) return   // still open on another connection of theirs (a reconnect overlaps for a moment)
        val at = now()
        io { users.setLastSeen(user, at) }
        hub.tellWatchers(user, ServerFrame.Presence(user.toString(), false, at), apartFrom(user))
    }

    /** From now on this connection hears about [frame]'s people, and right away how things stand. */
    suspend fun watch(conn: Connection, frame: ClientFrame.Watch) {
        val wanted = frame.userIds.asSequence().take(MAX_WATCHED).mapNotNull { runCatching { UUID.fromString(it) }.getOrNull() }.toSet()
        conn.watching = wanted
        if (!conn.shares || wanted.isEmpty()) return
        val seen = io { users.lastSeen(wanted) }
        val apart = apartFrom(conn.device.userId)
        conn.lock.withLock {
            for (id in wanted) {
                if (id in apart) { conn.sendRaw(ServerFrame.Presence(id.toString(), false, null)); continue }
                val open = hub.isOpen(id)
                conn.sendRaw(ServerFrame.Presence(id.toString(), open, if (open) null else seen[id]))
            }
        }
    }
}
