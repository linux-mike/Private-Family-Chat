package app.familychat.server.ws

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
 * someone who does not is never shown, and is told nothing about others.
 */
class PresenceBoard(private val hub: Hub, private val users: Users, private val now: () -> Long = System::currentTimeMillis) {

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
                hub.tellWatchers(user, ServerFrame.Presence(user.toString(), false, null))
            }
            conn.open && !wasOpen -> hub.tellWatchers(user, ServerFrame.Presence(user.toString(), true, null))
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
        hub.tellWatchers(user, ServerFrame.Presence(user.toString(), false, at))
    }

    /** From now on this connection hears about [frame]'s people, and right away how things stand. */
    suspend fun watch(conn: Connection, frame: ClientFrame.Watch) {
        val wanted = frame.userIds.asSequence().take(MAX_WATCHED).mapNotNull { runCatching { UUID.fromString(it) }.getOrNull() }.toSet()
        conn.watching = wanted
        if (!conn.shares || wanted.isEmpty()) return
        val seen = io { users.lastSeen(wanted) }
        conn.lock.withLock {
            for (id in wanted) {
                val open = hub.isOpen(id)
                conn.sendRaw(ServerFrame.Presence(id.toString(), open, if (open) null else seen[id]))
            }
        }
    }
}
