package app.familychat.e2e

import app.familychat.core.net.ConnState
import app.familychat.core.presence.Seen
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** "Online" and "last seen" between two phones. */
class PresenceEndToEndTest {
    private fun server(block: suspend TestServer.() -> Unit) = runBlocking { TestServer().use { it.block() } }
    private suspend fun TestClient.connected() = eventually { assertEquals(ConnState.CONNECTED, connection.state.value) }
    private suspend fun TestServer.people(vararg names: String): List<TestClient> = names.map { client(it) }.onEach { it.connected() }
    private fun TestClient.sees(other: TestClient): Seen? = engine.presence.seen.value[other.userId]
    private fun recent(t: Long?) = t != null && System.currentTimeMillis() - t in -2000..15_000

    @Test fun `with the chat open one sees the other come online and when they left`() = server {
        val (a, b) = people("A", "B")
        a.engine.presence.setOpen(true)
        a.engine.presence.watch(b.userId)
        eventually { assertEquals(Seen(false, null), a.sees(b)) }
        b.engine.presence.setOpen(true)
        eventually { assertEquals(Seen(true, null), a.sees(b)) }
        b.engine.presence.setOpen(false)
        eventually { assertEquals(false, a.sees(b)?.online); assertTrue(recent(a.sees(b)?.lastSeen)) }
    }

    @Test fun `a phone that loses its connection is no longer online, and one that reconnects asks again`() = server {
        val (a, b) = people("A", "B")
        a.engine.presence.setOpen(true); a.engine.presence.watch(b.userId)
        b.engine.presence.setOpen(true)
        eventually { assertEquals(Seen(true, null), a.sees(b)) }
        b.connection.stop()
        eventually { assertTrue(recent(a.sees(b)?.lastSeen)) }
        b.connection.start()
        eventually { assertEquals(Seen(true, null), a.sees(b)) }
        a.connection.stop()
        eventually { assertEquals(null, a.sees(b)) }
        a.connection.start()
        eventually { assertEquals(Seen(true, null), a.sees(b)) }
    }

    @Test fun `someone who keeps it to themselves is not shown and sees nobody`() = server {
        val (a, b) = people("A", "B")
        a.engine.presence.setOpen(true); b.engine.presence.setOpen(true)
        a.engine.presence.watch(b.userId); b.engine.presence.watch(a.userId)
        eventually { assertEquals(Seen(true, null), a.sees(b)); assertEquals(Seen(true, null), b.sees(a)) }
        b.engine.presence.setSharing(false)
        eventually { assertEquals(Seen(false, null), a.sees(b)) }
        assertEquals(null, b.sees(a))
        b.engine.presence.setOpen(false); b.engine.presence.setOpen(true)
        delay(300)
        assertEquals(Seen(false, null), a.sees(b))
        assertEquals(null, b.sees(a))
        b.engine.presence.setSharing(true)
        eventually { assertEquals(Seen(true, null), a.sees(b)); assertEquals(Seen(true, null), b.sees(a)) }
    }

    @Test fun `messages go on as before for a phone that takes no part in this`() = server {
        val (a, b) = people("A", "B")
        b.engine.presence.setOpen(true)
        a.engine.sendText(b.userId, "hello")
        eventually { assertEquals(listOf("hello"), b.texts(a)) }
        assertEquals(emptyMap(), a.engine.presence.seen.value)
        assertNotNull(a.store.chat(b.userId).single())
    }
}
