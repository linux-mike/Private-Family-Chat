package app.familychat.e2e

import app.familychat.core.msg.ChatMessage
import app.familychat.core.msg.EngineEvent
import app.familychat.core.msg.Group
import app.familychat.core.msg.MAX_PINS
import app.familychat.core.msg.MsgKind
import app.familychat.core.msg.pinnedMessages
import app.familychat.core.net.ConnState
import app.familychat.protocol.Content
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** Pinning a message: what each phone in the chat shows at its top afterwards. */
class PinEndToEndTest {
    private val day = 24 * 3600_000L
    private fun server(block: suspend TestServer.() -> Unit) = runBlocking { TestServer().use { it.block() } }
    private suspend fun TestClient.connected() = eventually { assertEquals(ConnState.CONNECTED, connection.state.value) }
    private suspend fun TestServer.people(vararg names: String): List<TestClient> = names.map { client(it) }.onEach { it.connected() }
    private suspend fun TestServer.family(vararg names: String): Pair<Group, List<TestClient>> {
        val all = people(*names)
        val g = all[0].engine.createGroup("Family", all.drop(1).map { it.userId })
        eventually { for (p in all) assertEquals(all.size, p.groups.group(g.id)?.members?.size) }
        return g to all
    }
    private suspend fun said(from: TestClient, to: TestClient, text: String): ChatMessage {
        val m = from.engine.sendText(to.userId, text)
        eventually { assertTrue(to.store.chat(from.userId).any { it.id == m.id }) }
        return m
    }
    private fun now() = System.currentTimeMillis()
    /** The bodies of the pinned messages of a chat as this phone shows them, newest pin first. */
    private suspend fun TestClient.pins(chat: String) = pinnedMessages(store.chat(chat), now()).map { it.body }
    private suspend fun TestClient.notes(chat: String) = store.chat(chat).filter { it.kind == MsgKind.PIN_NOTE }

    @Test fun `a pinned message shows as pinned on both phones, with a line saying who pinned it`() = server {
        val (a, b) = people("A", "B")
        val m = said(a, b, "Dinner is on Sunday at seven")
        b.engine.pin(a.userId, m.id, now() + 7 * day)
        assertEquals(listOf("Dinner is on Sunday at seven"), b.pins(a.userId))
        eventually { assertEquals(listOf("Dinner is on Sunday at seven"), a.pins(b.userId)) }
        assertTrue(a.events.any { it is EngineEvent.MessageChanged && it.messageId == m.id })
        // one line on each phone: who pinned, and which message
        val mine = b.notes(a.userId).single(); val theirs = a.notes(b.userId).single()
        assertEquals(listOf(true, m.id), listOf(mine.outgoing, mine.body))
        assertEquals(listOf(false, m.id), listOf(theirs.outgoing, theirs.body))
        // what carried the pin is not kept as a message
        eventually { assertEquals(emptyList(), b.store.pendingOutgoing()) }
        assertEquals(1, a.store.chat(b.userId).count { it.kind == MsgKind.TEXT })
    }

    @Test fun `either side can take a pin off again, without a line`() = server {
        val (a, b) = people("A", "B")
        val m = said(a, b, "The wifi password is on the fridge")
        a.engine.pin(b.userId, m.id, now() + day)
        eventually { assertEquals(1, b.pins(a.userId).size) }
        b.engine.pin(a.userId, m.id, null)
        assertEquals(emptyList(), b.pins(a.userId))
        eventually { assertEquals(emptyList(), a.pins(b.userId)) }
        assertEquals(1, a.notes(b.userId).size)
        assertEquals(1, b.notes(a.userId).size)
    }

    @Test fun `a pin ends by itself when its time is over`() = server {
        val (a, b) = people("A", "B")
        val m = said(a, b, "Only for a moment")
        a.engine.pin(b.userId, m.id, now() + 1500)
        eventually { assertEquals(1, b.pins(a.userId).size) }
        delay(1700)
        assertEquals(emptyList(), a.pins(b.userId))
        assertEquals(emptyList(), b.pins(a.userId))
    }

    @Test fun `a chat keeps three pins - a fourth takes the place of the oldest`() = server {
        val (a, b) = people("A", "B")
        val all = listOf("one", "two", "three", "four").map { said(a, b, it) }
        for (m in all) { a.engine.pin(b.userId, m.id, now() + day); delay(5) }
        assertEquals(3, MAX_PINS)
        assertEquals(listOf("four", "three", "two"), a.pins(b.userId))
        eventually { assertEquals(listOf("four", "three", "two"), b.pins(a.userId)) }
    }

    @Test fun `a phone that was away ends up with the same pins as the others`() = server {
        val (a, b) = people("A", "B")
        val (one, two, three, four) = listOf("one", "two", "three", "four").map { said(a, b, it) }
        b.connection.stop()
        a.engine.pin(b.userId, one.id, now() + 30 * day); delay(5)
        a.engine.pin(b.userId, two.id, now() + 1500); delay(5)
        a.engine.pin(b.userId, three.id, now() + 1500); delay(5)
        a.engine.pin(b.userId, four.id, now() + 30 * day)
        assertEquals(listOf("four", "three", "two"), a.pins(b.userId))
        delay(1700)                                   // the two short ones have run out
        assertEquals(listOf("four"), a.pins(b.userId))
        b.connection.start()
        eventually { assertEquals(4, b.store.pinned(a.userId).size + b.store.chat(a.userId).count { it.pinnedAt != null && it.pinnedUntil == null }) }
        // "one" made room when "four" was pinned — also on the phone that hears of it only now
        assertEquals(listOf("four"), b.pins(a.userId))
    }

    @Test fun `pinning a pinned message again, for longer, adds no second line`() = server {
        val (a, b) = people("A", "B")
        val m = said(a, b, "Dinner on Sunday")
        a.engine.pin(b.userId, m.id, now() + day)
        eventually { assertEquals(1, b.notes(a.userId).size) }
        a.engine.pin(b.userId, m.id, now() + 7 * day)
        eventually { assertTrue((b.store.chat(a.userId).single { it.id == m.id }.pinnedUntil ?: 0) > now() + 6 * day) }
        assertEquals(1, b.notes(a.userId).size)
        assertEquals(1, a.notes(b.userId).size)
    }

    @Test fun `in a group every member sees the pin and who made it`() = server {
        val (g, all) = family("A", "B", "C"); val (a, b, c) = all
        val m = a.engine.sendText(g.chatId, "Grandma's birthday: 14 March")
        eventually { for (p in listOf(b, c)) assertTrue(p.store.chat(g.chatId).any { it.id == m.id }) }
        b.engine.pin(g.chatId, m.id, now() + 30 * day)
        eventually { for (p in all) assertEquals(listOf("Grandma's birthday: 14 March"), p.pins(g.chatId)) }
        assertEquals(b.userId, a.notes(g.chatId).single().senderUserId)
        assertEquals(b.userId, c.notes(g.chatId).single().senderUserId)
    }

    @Test fun `a message that is deleted for everyone is no longer pinned`() = server {
        val (a, b) = people("A", "B")
        val m = said(a, b, "oops")
        b.engine.pin(a.userId, m.id, now() + day)
        eventually { assertEquals(1, a.pins(b.userId).size) }
        a.engine.deleteForEveryone(b.userId, m.id)
        eventually { assertEquals(emptyList(), b.pins(a.userId)) }
        assertEquals(emptyList(), a.pins(b.userId))
    }

    @Test fun `a pin made without a connection goes out when it is back`() = server {
        val (a, b) = people("A", "B")
        val m = said(a, b, "hello")
        b.connection.stop()
        b.engine.pin(a.userId, m.id, now() + day)
        assertEquals(1, b.pins(a.userId).size)
        delay(200)
        assertEquals(emptyList(), a.pins(b.userId))
        b.connection.start()
        eventually { assertEquals(1, a.pins(b.userId).size) }
    }

    @Test fun `only a message can be pinned, and for a month at most`() = server {
        val (a, b) = people("A", "B")
        val m = said(a, b, "hello")
        assertFailsWith<IllegalArgumentException> { a.engine.pin(b.userId, m.id, now() + 400 * day) }
        assertFailsWith<IllegalArgumentException> { a.engine.pin(b.userId, m.id, now() - 5) }
        assertFailsWith<IllegalStateException> { a.engine.pin(b.userId, "no-such-message", now() + day) }
    }

    @Test fun `a pin written by hand is checked by the phone that receives it`() = server {
        val (a, b) = people("A", "B")
        val m = said(a, b, "hello")
        // for a year; not a time at all; dated a day into the future (so that nobody could take it off again)
        b.engine.sendChange(a.userId, m.id, Content.Change.PIN, (now() + 365 * day).toString())
        b.engine.sendChange(a.userId, m.id, Content.Change.PIN, "forever")
        b.engine.sendChange(a.userId, m.id, Content.Change.PIN, (now() + 3 * day).toString(), sentAt = now() + day)
        val after = said(b, a, "marker")
        eventually { assertTrue(a.store.chat(b.userId).any { it.id == after.id }) }
        delay(300)
        assertEquals(emptyList(), a.pins(b.userId))
        assertEquals(emptyList(), a.notes(b.userId))
        // and an honest one still works afterwards
        b.engine.pin(a.userId, m.id, now() + day)
        eventually { assertEquals(1, a.pins(b.userId).size) }
    }
}
