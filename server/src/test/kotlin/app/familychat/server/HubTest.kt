package app.familychat.server

import app.familychat.protocol.ServerFrame
import app.familychat.server.repo.AuthedDevice
import app.familychat.server.ws.Connection
import app.familychat.server.ws.Hub
import io.ktor.websocket.Frame
import io.ktor.websocket.WebSocketExtension
import io.ktor.websocket.WebSocketSession
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.UUID
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertFalse

class HubTest {
    /** A phone whose connection is open but takes no more data: every send waits for ever. */
    private class StalledSession : WebSocketSession {
        override val coroutineContext: CoroutineContext = Job()
        override var masking = false
        override var maxFrameSize = Long.MAX_VALUE
        override val incoming = Channel<Frame>()
        override val outgoing = Channel<Frame>()
        override val extensions: List<WebSocketExtension<*>> = emptyList()
        override suspend fun flush() {}
        @Deprecated("Use cancel() instead.", replaceWith = ReplaceWith("cancel()"), level = DeprecationLevel.ERROR)
        override fun terminate() {}
    }

    @Test fun `a phone that stopped reading is dropped instead of holding up whoever sends to it`() = runBlocking {
        val hub = Hub()
        val user = UUID.randomUUID()
        val session = StalledSession()
        hub.attach(Connection(AuthedDevice(user, 1, false), session, sendTimeoutMs = 150).apply { live = true })

        val delivered = withTimeout(3000) { hub.deliver(user, 1, ServerFrame.QueueEmpty) }

        assertFalse(delivered, "the message stays stored for the next connect")
        assertFalse(session.isActive, "the stalled connection is closed")
    }

    @Test fun `a notice to everyone is not held up by one stalled phone`() = runBlocking {
        val hub = Hub()
        hub.attach(Connection(AuthedDevice(UUID.randomUUID(), 1, false), StalledSession(), sendTimeoutMs = 150).apply { live = true })
        withTimeout(3000) { hub.broadcast(ServerFrame.MembersChanged) }
    }
}
