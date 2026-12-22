package app.familychat.e2e

import app.familychat.core.call.CallPhase
import app.familychat.core.msg.EngineEvent
import app.familychat.core.msg.MsgKind
import app.familychat.core.msg.MsgStatus
import app.familychat.core.net.ConnState
import app.familychat.core.presence.Seen
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Blocking someone: what they write and their calls no longer reach this phone, and neither sees the other online. */
class BlockEndToEndTest {
    private fun server(block: suspend TestServer.() -> Unit) = runBlocking { TestServer().use { it.block() } }
    private suspend fun TestClient.connected() = eventually { assertEquals(ConnState.CONNECTED, connection.state.value) }
    private suspend fun TestServer.people(vararg names: String): List<TestClient> = names.map { client(it) }.onEach { it.connected() }
    private suspend fun TestClient.heard(chatId: String): List<String> = store.chat(chatId).filter { !it.outgoing && it.kind == MsgKind.TEXT }.map { it.body }
    private suspend fun TestClient.statusOf(peer: TestClient, body: String) = store.chat(peer.userId).first { it.outgoing && it.body == body }.status
    private fun TestClient.sees(other: TestClient): Seen? = engine.presence.seen.value[other.userId]

    @Test fun `what a blocked person writes does not arrive, and for them it stays at one tick`() = server {
        val (a, b) = people("A", "B")
        b.engine.sendText(a.userId, "before"); eventually { assertEquals(listOf("before"), a.heard(b.userId)) }
        a.engine.setBlocked(setOf(b.userId))
        b.engine.sendText(a.userId, "while blocked")
        b.engine.sendText(a.userId, "after the first"); a.engine.setBlocked(setOf(b.userId))
        eventually { assertEquals(MsgStatus.SENT, b.statusOf(a, "after the first")) }
        delay(600)
        assertEquals(listOf("before"), a.heard(b.userId))
        assertEquals(MsgStatus.SENT, b.statusOf(a, "while blocked"), "never delivered: one tick")
        assertEquals(1, a.store.chat(b.userId).size, "nothing at all is kept of it, not even a line that something could not be read")
        // unblocked, new messages arrive again; what was written meanwhile stays lost
        a.engine.setBlocked(emptySet())
        b.engine.sendText(a.userId, "afterwards")
        eventually { assertEquals(listOf("before", "afterwards"), a.heard(b.userId)) }
        eventually { assertEquals(MsgStatus.DELIVERED, b.statusOf(a, "afterwards")) }
        assertEquals(MsgStatus.SENT, b.statusOf(a, "while blocked"))
    }

    @Test fun `the one who blocked can still write, and it is delivered`() = server {
        val (a, b) = people("A", "B")
        a.engine.setBlocked(setOf(b.userId))
        a.engine.sendText(b.userId, "one last thing")
        eventually { assertEquals(listOf("one last thing"), b.heard(a.userId)) }
        eventually { assertEquals(MsgStatus.DELIVERED, a.statusOf(b, "one last thing")) }
    }

    @Test fun `in a group they share, a blocked person is still heard`() = server {
        val (a, b, c) = people("A", "B", "C")
        a.engine.setBlocked(setOf(b.userId))
        val g = c.engine.createGroup("Family", listOf(a.userId, b.userId))
        eventually { assertTrue(a.groups.group(g.id) != null && b.groups.group(g.id) != null) }
        b.engine.sendText(g.chatId, "hello all")
        eventually { assertEquals(listOf("hello all"), a.heard(g.chatId)) }
        assertEquals(emptyList(), a.heard(b.userId))
    }

    @Test fun `a blocked person's reactions, edits and typing do not show either`() = server {
        val a = client("A"); val b = client("B"); a.connected(); b.connected()
        b.engine.sendText(a.userId, "original"); eventually { assertEquals(listOf("original"), a.heard(b.userId)) }
        val id = a.store.chat(b.userId).single().id
        a.engine.setBlocked(setOf(b.userId))
        b.engine.edit(a.userId, id, "changed afterwards")
        repeat(5) { b.engine.setTyping(a.userId, true); delay(120) }
        delay(400)
        assertEquals(listOf("original"), a.heard(b.userId))
        assertTrue(a.events.none { it is EngineEvent.TypingChanged && it.typing }, "typing of a blocked person is not shown")
    }

    @Test fun `a blocked person's call does not ring`() = server {
        val (a, b) = people("A", "B")
        a.engine.setBlocked(setOf(b.userId))
        assertTrue(b.calls.call(a.userId, video = false))
        delay(800)
        assertEquals(CallPhase.CALLING, b.calls.state.value?.phase, "for the caller it goes on calling: no phone ever says that it rings")
        assertNull(a.calls.state.value, "no call on the phone of the one who blocked")
        assertTrue(a.store.chat(b.userId).none { it.kind == MsgKind.CALL }, "and no missed call either")
        b.calls.hangUp()
    }

    @Test fun `neither sees whether the other is online, until the block is lifted`() = server {
        val (a, b) = people("A", "B")
        a.engine.presence.setOpen(true); b.engine.presence.setOpen(true)
        a.engine.presence.watch(b.userId); b.engine.presence.watch(a.userId)
        eventually { assertEquals(Seen(true, null), a.sees(b)); assertEquals(Seen(true, null), b.sees(a)) }
        a.engine.setBlocked(setOf(b.userId))
        eventually { assertEquals(Seen(false, null), b.sees(a)); assertEquals(Seen(false, null), a.sees(b)) }
        a.engine.presence.setOpen(false); a.engine.presence.setOpen(true)
        delay(400)
        assertEquals(Seen(false, null), b.sees(a), "comings and goings are not told")
        a.engine.setBlocked(emptySet())
        eventually { assertEquals(Seen(true, null), b.sees(a)); assertEquals(Seen(true, null), a.sees(b)) }
    }

    @Test fun `a block made without a connection is told to the server at the next connect`() = server {
        val (a, b) = people("A", "B")
        a.connection.stop()
        a.engine.setBlocked(setOf(b.userId))
        a.connection.start(); a.connected()
        a.engine.presence.setOpen(true); b.engine.presence.setOpen(true)
        b.engine.presence.watch(a.userId)
        eventually { assertEquals(Seen(false, null), b.sees(a)) }
        delay(400)
        assertEquals(Seen(false, null), b.sees(a))
    }

    @Test fun `a blocked person cannot pull the one who blocked them into a new group`() = server {
        val (a, b) = people("A", "B")
        a.engine.setBlocked(setOf(b.userId))
        val g = b.engine.createGroup("Just us", listOf(a.userId))
        b.engine.sendText(g.chatId, "now you have to listen")
        delay(900)
        assertNull(a.groups.group(g.id), "the group never comes into being on the phone of the one who blocked")
        assertEquals(emptyList(), a.store.chat(g.chatId).map { it.body })
        assertTrue(a.events.none { it is EngineEvent.MessageReceived }, "and nothing is announced")
    }

    @Test fun `someone else can still bring the two together in a group`() = server {
        val (a, b, c) = people("A", "B", "C")
        a.engine.setBlocked(setOf(b.userId))
        val g = c.engine.createGroup("Club", listOf(a.userId))
        eventually { assertTrue(a.groups.group(g.id) != null) }
        c.engine.addMembers(g.id, listOf(b.userId))
        eventually { assertTrue(b.groups.group(g.id) != null) }
        b.engine.sendText(g.chatId, "hello club")
        eventually { assertEquals(listOf("hello club"), a.heard(g.chatId)) }
    }

    @Test fun `looking at what a blocked person wrote earlier does not tell them that it was read`() = server {
        val (a, b) = people("A", "B")
        b.engine.sendText(a.userId, "from before"); eventually { assertEquals(MsgStatus.DELIVERED, b.statusOf(a, "from before")) }
        a.engine.setBlocked(setOf(b.userId))
        a.engine.markRead(b.userId)
        delay(800)
        assertEquals(MsgStatus.DELIVERED, b.statusOf(a, "from before"), "two grey ticks, not blue")
        assertEquals(MsgStatus.RECEIVED_READ, a.store.chat(b.userId).single().status, "on the own phone it counts as read")
    }
}
