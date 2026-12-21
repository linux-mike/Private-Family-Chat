package app.familychat.server

import app.familychat.protocol.ClientFrame
import app.familychat.protocol.EnvelopeType
import app.familychat.protocol.InviteKind
import app.familychat.protocol.RegisterResponse
import app.familychat.protocol.ServerFrame
import io.ktor.client.request.delete
import io.ktor.websocket.Frame
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WsTest {
    private fun send(id: String, to: RegisterResponse, body: String = "AAEC") =
        ClientFrame.Send(id, to.userId, to.deviceId, EnvelopeType.WHISPER, body)

    @Test fun `online recipient gets the message and sender gets an ack`() = withApp { h ->
        val a = h.join("A"); val b = h.join("B")
        h.socket(b.authToken) {
            val bs = this
            assertTrue(bs.backlog().isEmpty())
            h.socket(a.authToken) {
                backlog()
                sendFrame(send("m1", b, "aGVsbG8="))
                val ack = assertIs<ServerFrame.SendAck>(next())
                assertEquals("m1", ack.clientMsgId)
                val d = assertIs<ServerFrame.Deliver>(bs.next())
                assertEquals(ack.serverMsgId, d.serverMsgId)
                assertEquals(a.userId, d.fromUserId); assertEquals("aGVsbG8=", d.ciphertext); assertEquals(EnvelopeType.WHISPER, d.type)
            }
        }
    }

    @Test fun `offline recipient gets the backlog in order on connect, and acked messages are not redelivered`() = withApp { h ->
        val a = h.join("A"); val b = h.join("B")
        h.socket(a.authToken) { backlog(); (1..3).forEach { sendFrame(send("m$it", b)); assertIs<ServerFrame.SendAck>(next()) } }
        var ids = emptyList<Long>()
        h.socket(b.authToken) {
            val got = backlog(); ids = got.map { it.serverMsgId }
            assertEquals(3, got.size); assertEquals(ids.sorted(), ids)
            sendFrame(ClientFrame.Ack(ids[0])); sendFrame(ClientFrame.Ack(ids[1]))
            // Frames are handled in order: once this send is answered, both acks before it have been processed.
            sendFrame(send("marker", a)); assertIs<ServerFrame.SendAck>(next())
        }
        h.socket(b.authToken) { assertEquals(listOf(ids[2]), backlog().map { it.serverMsgId }) }
    }

    @Test fun `unacked message is redelivered with the same id`() = withApp { h ->
        val a = h.join("A"); val b = h.join("B")
        h.socket(a.authToken) { backlog(); sendFrame(send("m1", b)); next() }
        var first = 0L
        h.socket(b.authToken) { first = backlog().single().serverMsgId }
        h.socket(b.authToken) { assertEquals(first, backlog().single().serverMsgId) }
    }

    @Test fun `resending the same client message id stores one envelope`() = withApp { h ->
        val a = h.join("A"); val b = h.join("B")
        h.socket(a.authToken) {
            backlog()
            sendFrame(send("dup", b)); val ack1 = assertIs<ServerFrame.SendAck>(next())
            sendFrame(send("dup", b)); val ack2 = assertIs<ServerFrame.SendAck>(next())
            assertEquals(ack1.serverMsgId, ack2.serverMsgId)
        }
        h.socket(b.authToken) { assertEquals(1, backlog().size) }
    }

    @Test fun `oversized ciphertext fails with too_large`() = withApp { h ->
        val a = h.join("A"); val b = h.join("B")
        h.socket(a.authToken) {
            backlog()
            sendFrame(send("big", b, java.util.Base64.getEncoder().encodeToString(ByteArray(300 * 1024))))
            val f = assertIs<ServerFrame.SendFailed>(next())
            assertEquals("big", f.clientMsgId); assertEquals("too_large", f.reason)
            sendFrame(send("ok", b)); assertIs<ServerFrame.SendAck>(next())
        }
    }

    @Test fun `sending to a removed or unknown user fails with recipient_gone`() = withApp { h ->
        val admin = h.join("Mike", InviteKind.ADMIN_SETUP); val b = h.join("B")
        with(h) { http.delete("/v1/admin/members/${b.userId}") { auth(admin.authToken) } }
        h.socket(admin.authToken) {
            backlog()
            sendFrame(send("m1", b))
            assertEquals(ServerFrame.SendFailed("m1", "recipient_gone"), next())
            sendFrame(ClientFrame.Send("m2", "not-a-uuid", 1, EnvelopeType.WHISPER, "AAEC"))
            assertEquals(ServerFrame.SendFailed("m2", "recipient_gone"), next())
        }
    }

    @Test fun `removed member's open socket is closed with 4401 and others are told`() = withApp { h ->
        val admin = h.join("Mike", InviteKind.ADMIN_SETUP); val b = h.join("B")
        h.socket(admin.authToken) {
            val adminSocket = this
            backlog()
            h.socket(b.authToken) {
                backlog()
                with(h) { http.delete("/v1/admin/members/${b.userId}") { auth(admin.authToken) } }
                val reason = withTimeout(5000) { closeReason.await() }
                assertEquals(4401, reason?.code?.toInt())
            }
            assertEquals(ServerFrame.MembersChanged, adminSocket.next())
        }
    }

    @Test fun `socket with a bad token is closed with 4401`() = withApp { h ->
        h.socket("garbage") { assertEquals(4401, withTimeout(5000) { closeReason.await() }?.code?.toInt()) }
    }

    @Test fun `garbage frames are ignored and the socket keeps working`() = withApp { h ->
        val a = h.join("A"); val b = h.join("B")
        h.socket(a.authToken) {
            backlog()
            send(Frame.Text("this is not json"))
            send(Frame.Text("""{"t":"send","clientMsgId":"x"}"""))
            send(Frame.Text("""{"t":"send","clientMsgId":"bad64","toUserId":"${b.userId}","toDeviceId":1,"type":"WHISPER","ciphertext":"!!!"}"""))
            assertEquals(ServerFrame.SendFailed("bad64", "bad_request"), next())
            sendFrame(send("m1", b)); assertIs<ServerFrame.SendAck>(next())
        }
    }

    @Test fun `typing reaches an online recipient and is never stored`() = withApp { h ->
        val a = h.join("A"); val b = h.join("B")
        h.socket(a.authToken) { backlog(); sendFrame(ClientFrame.Typing(b.userId, true)); sendFrame(send("m1", b)); next() }
        h.socket(b.authToken) {
            val bs = this
            assertEquals(1, backlog().size)
            h.socket(a.authToken) {
                backlog(); sendFrame(ClientFrame.Typing(b.userId, true))
                assertEquals(ServerFrame.Typing(a.userId, true), bs.next())
            }
        }
    }

    @Test fun `a second connection of the same device replaces the first`() = withApp { h ->
        val a = h.join("A")
        h.socket(a.authToken) {
            backlog()
            h.socket(a.authToken) { backlog() }
            assertEquals(4000, withTimeout(5000) { closeReason.await() }?.code?.toInt())
        }
    }

    @Test fun `new members and profile changes are announced`() = withApp { h ->
        val a = h.join("A")
        h.socket(a.authToken) {
            backlog()
            h.join("B")
            assertEquals(ServerFrame.MembersChanged, next())
            assertNull(nextOrNull(200))
        }
    }
}
