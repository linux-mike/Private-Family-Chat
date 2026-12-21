package app.familychat.server.ws

import app.familychat.protocol.ServerFrame
import app.familychat.protocol.WireJson
import app.familychat.server.repo.AuthedDevice
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.WebSocketSession
import io.ktor.websocket.close
import kotlinx.coroutines.cancel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.encodeToString
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

const val CLOSE_UNAUTHORIZED: Short = 4401
const val CLOSE_REPLACED: Short = 4000

/** One live socket. Sends are serialised; [live] turns true once the stored backlog has been flushed. */
class Connection(val device: AuthedDevice, private val session: WebSocketSession, private val sendTimeoutMs: Long = 5_000) {
    val lock = Mutex()
    @Volatile var live = false

    /**
     * Caller must hold [lock] when ordering against the backlog matters. A phone that takes no data for [sendTimeoutMs]
     * is dropped (it reconnects and reads its backlog), so one stalled socket cannot hold up the people sending to it.
     */
    suspend fun sendRaw(frame: ServerFrame) {
        val text = Frame.Text(WireJson.encodeToString<ServerFrame>(frame))
        if (withTimeoutOrNull(sendTimeoutMs) { session.send(text); true } == null) {
            session.cancel()
            throw IOException("client is not reading; connection dropped")
        }
    }

    suspend fun close(code: Short, reason: String) {
        runCatching { withTimeoutOrNull(sendTimeoutMs) { session.close(CloseReason(code, reason)); true } ?: session.cancel() }
    }
}

/** Registry of connected devices. */
class Hub {
    private val connections = ConcurrentHashMap<Pair<UUID, Int>, Connection>()

    suspend fun attach(conn: Connection) {
        connections.put(conn.device.userId to conn.device.deviceId, conn)?.close(CLOSE_REPLACED, "replaced by a newer connection")
    }

    fun detach(conn: Connection) {
        connections.remove(conn.device.userId to conn.device.deviceId, conn)
    }

    /** Pushes a frame if the device is connected and past its backlog; false means it will get it from the backlog. */
    suspend fun deliver(userId: UUID, deviceId: Int, frame: ServerFrame): Boolean {
        val conn = connections[userId to deviceId] ?: return false
        return conn.lock.withLock {
            if (!conn.live) false else runCatching { conn.sendRaw(frame) }.isSuccess
        }
    }

    suspend fun kick(userId: UUID) {
        connections.entries.filter { it.key.first == userId }.forEach { (k, conn) ->
            connections.remove(k, conn)
            conn.close(CLOSE_UNAUTHORIZED, "removed")
        }
    }

    suspend fun broadcast(frame: ServerFrame) {
        connections.values.toList().forEach { conn ->
            conn.lock.withLock { if (conn.live) runCatching { conn.sendRaw(frame) } }
        }
    }
}
