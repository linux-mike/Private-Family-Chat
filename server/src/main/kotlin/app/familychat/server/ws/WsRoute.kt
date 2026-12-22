package app.familychat.server.ws

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import app.familychat.protocol.ClientFrame
import app.familychat.protocol.MAX_CIPHERTEXT_BYTES
import app.familychat.protocol.ServerFrame
import app.familychat.protocol.WireJson
import app.familychat.server.Deps
import app.familychat.server.http.deviceOrNull
import app.familychat.server.http.io
import io.ktor.server.routing.Route
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.util.UUID

private const val MAX_B64_CHARS = (MAX_CIPHERTEXT_BYTES + 2) / 3 * 4

fun Route.wsRoute(deps: Deps) {
    webSocket("/v1/ws") {
        val device = call.deviceOrNull(deps)
        if (device == null) {
            close(CloseReason(CLOSE_UNAUTHORIZED, "unauthorized"))
            return@webSocket
        }
        val conn = Connection(device, this)
        deps.hub.attach(conn)
        try {
            // Flush the stored backlog. The final "nothing left" check and going live happen under the lock,
            // so a message stored meanwhile is either in this backlog or pushed right after it — never lost.
            var after = 0L
            while (true) {
                val done = conn.lock.withLock {
                    val batch = io { deps.envelopes.pending(device.userId, device.deviceId, after) }
                    batch.forEach { conn.sendRaw(it) }
                    if (batch.isEmpty()) {
                        conn.sendRaw(ServerFrame.QueueEmpty)
                        conn.live = true
                        true
                    } else {
                        after = batch.last().serverMsgId
                        false
                    }
                }
                if (done) break
            }

            for (frame in incoming) {
                if (frame !is Frame.Text) continue
                val parsed = runCatching { WireJson.decodeFromString<ClientFrame>(frame.readText()) }.getOrNull() ?: continue
                when (parsed) {
                    is ClientFrame.Send -> handleSend(deps, conn, parsed)
                    is ClientFrame.Ack -> io { deps.envelopes.ack(device.userId, device.deviceId, parsed.serverMsgId) }
                    is ClientFrame.Typing -> {
                        val to = runCatching { UUID.fromString(parsed.toUserId) }.getOrNull() ?: continue
                        deps.hub.deliver(to, 1, ServerFrame.Typing(device.userId.toString(), parsed.typing))
                    }
                    is ClientFrame.Presence -> deps.presence.report(conn, parsed)
                    is ClientFrame.Watch -> deps.presence.watch(conn, parsed)
                    is ClientFrame.Blocked -> deps.presence.blocked(conn, parsed)
                }
            }
        } catch (e: IOException) {
            // the phone stopped reading and was dropped; what it has not acknowledged stays stored for its next connect
        } finally {
            deps.hub.detach(conn)
            // not cut short by the connection's own end: this is when its owner was last seen
            withContext(NonCancellable) { runCatching { deps.presence.left(conn) } }
        }
    }
}

private suspend fun handleSend(deps: Deps, conn: Connection, send: ClientFrame.Send) {
    suspend fun reply(f: ServerFrame) = conn.lock.withLock { conn.sendRaw(f) }
    if (send.clientMsgId.isEmpty() || send.clientMsgId.length > 64) return
    if (send.ciphertext.length > MAX_B64_CHARS) return reply(ServerFrame.SendFailed(send.clientMsgId, "too_large"))
    val stored = try {
        io { deps.envelopes.store(conn.device, send) }
    } catch (e: IllegalArgumentException) {
        return reply(ServerFrame.SendFailed(send.clientMsgId, "bad_request"))
    } ?: return reply(ServerFrame.SendFailed(send.clientMsgId, "recipient_gone"))

    reply(ServerFrame.SendAck(send.clientMsgId, stored.serverMsgId, stored.serverTimestamp))
    if (stored.isNew) {
        deps.hub.deliver(
            stored.toUser, stored.toDevice,
            ServerFrame.Deliver(stored.serverMsgId, conn.device.userId.toString(), conn.device.deviceId, send.type, send.ciphertext, stored.serverTimestamp),
        )
    }
}
