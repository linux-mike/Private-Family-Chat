package app.familychat.e2e

import app.familychat.core.msg.ChatMessage
import app.familychat.core.msg.EngineEvent
import app.familychat.core.msg.Group
import app.familychat.core.msg.MsgKind
import app.familychat.core.msg.MsgStatus
import app.familychat.core.msg.quote
import app.familychat.core.net.ConnState
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Replying, reacting, editing, deleting, forwarding and starring: what each phone shows afterwards. */
class MessageActionsEndToEndTest {
    private fun server(block: suspend TestServer.() -> Unit) = runBlocking { TestServer().use { it.block() } }
    private suspend fun TestClient.connected() = eventually { assertEquals(ConnState.CONNECTED, connection.state.value) }
    private suspend fun TestServer.people(vararg names: String): List<TestClient> = names.map { client(it) }.onEach { it.connected() }
    private suspend fun TestServer.family(vararg names: String): Pair<Group, List<TestClient>> {
        val all = people(*names)
        val g = all[0].engine.createGroup("Family", all.drop(1).map { it.userId })
        eventually { for (p in all) assertEquals(all.size, p.groups.group(g.id)?.members?.size) }
        return g to all
    }
    /** The messages of a chat as the screen shows them: no notes about the group. */
    private suspend fun TestClient.shown(chatId: String): List<ChatMessage> = store.chat(chatId).filter { it.kind == MsgKind.TEXT }
    private suspend fun TestClient.one(chatId: String, id: String): ChatMessage = assertNotNull(store.chat(chatId).firstOrNull { it.id == id }, "message $id on ${userId.take(4)}")
    /** A sends [text] to B and both have it. */
    private suspend fun said(a: TestClient, b: TestClient, text: String): ChatMessage {
        val m = a.engine.sendText(b.userId, text)
        eventually { assertTrue(b.shown(a.userId).any { it.id == m.id }) }
        return m
    }

    @Test fun `a reply carries what it answers`() = server {
        val (a, b) = people("A", "B")
        val first = said(a, b, "Shall we eat at seven?")
        val answered = b.one(a.userId, first.id)
        val reply = b.engine.sendText(a.userId, "Yes!", replyTo = answered.quote(b.userId))
        eventually { assertTrue(a.shown(b.userId).any { it.id == reply.id }) }
        val got = assertNotNull(a.one(b.userId, reply.id).replyTo)
        assertEquals(first.id, got.id)
        assertEquals(a.userId, got.sender)
        assertEquals("Shall we eat at seven?", got.text)
        assertEquals(got, b.one(a.userId, reply.id).replyTo)
    }

    @Test fun `a forwarded message says so`() = server {
        val (a, b) = people("A", "B")
        val m = a.engine.sendText(b.userId, "Look at this", forwarded = true)
        eventually { assertEquals(true, b.shown(a.userId).firstOrNull { it.id == m.id }?.forwarded) }
        assertFalse(said(a, b, "my own words").let { b.one(a.userId, it.id).forwarded })
    }

    @Test fun `a reaction shows on both phones, can be changed, and taken back`() = server {
        val (a, b) = people("A", "B")
        val m = said(a, b, "We are having a baby!")
        b.engine.react(a.userId, m.id, "❤️")
        eventually { assertEquals(mapOf(b.userId to "❤️"), a.one(b.userId, m.id).reactions) }
        assertEquals(mapOf(b.userId to "❤️"), b.one(a.userId, m.id).reactions)
        assertTrue(a.events.any { it is EngineEvent.MessageChanged && it.messageId == m.id })
        a.engine.react(b.userId, m.id, "🎉")
        b.engine.react(a.userId, m.id, "😮")
        eventually { for ((p, chat) in listOf(a to b.userId, b to a.userId)) assertEquals(mapOf(a.userId to "🎉", b.userId to "😮"), p.one(chat, m.id).reactions) }
        b.engine.react(a.userId, m.id, "")
        eventually { assertEquals(mapOf(a.userId to "🎉"), a.one(b.userId, m.id).reactions) }
        assertEquals(mapOf(a.userId to "🎉"), b.one(a.userId, m.id).reactions)
    }

    @Test fun `what carries a reaction never shows as a message, and is cleared away once it has arrived`() = server {
        val (a, b) = people("A", "B")
        val m = said(a, b, "hello")
        b.engine.react(a.userId, m.id, "👍")
        eventually { assertEquals(mapOf(b.userId to "👍"), a.one(b.userId, m.id).reactions) }
        eventually { assertEquals(emptyList(), b.store.pendingOutgoing()) }
        eventually { assertEquals(listOf(m.id), b.store.everything(a.userId).map { it.id }, "nothing but the message is kept") }
        assertEquals(listOf(m.id), a.store.everything(b.userId).map { it.id })
    }

    @Test fun `a reaction made without a connection goes out when it is back`() = server {
        val (a, b) = people("A", "B")
        val m = said(a, b, "hello")
        b.connection.stop()
        b.engine.react(a.userId, m.id, "👍")
        assertEquals(mapOf(b.userId to "👍"), b.one(a.userId, m.id).reactions)
        delay(200)
        assertEquals(emptyMap(), a.one(b.userId, m.id).reactions)
        b.connection.start()
        eventually { assertEquals(mapOf(b.userId to "👍"), a.one(b.userId, m.id).reactions) }
    }

    @Test fun `in a group everyone sees who reacted`() = server {
        val (g, all) = family("A", "B", "C"); val (a, b, c) = all
        val m = a.engine.sendText(g.chatId, "Sunday at grandma's?")
        eventually { for (p in listOf(b, c)) assertTrue(p.shown(g.chatId).any { it.id == m.id }) }
        b.engine.react(g.chatId, m.id, "👍")
        c.engine.react(g.chatId, m.id, "❤️")
        eventually { for (p in all) assertEquals(mapOf(b.userId to "👍", c.userId to "❤️"), p.one(g.chatId, m.id).reactions) }
    }

    @Test fun `an edit replaces the text on both phones and is marked`() = server {
        val (a, b) = people("A", "B")
        val m = said(a, b, "See you at 7")
        a.engine.edit(b.userId, m.id, "See you at 8")
        eventually { assertEquals("See you at 8", b.one(a.userId, m.id).body) }
        assertNotNull(b.one(a.userId, m.id).editedAt)
        assertEquals("See you at 8", a.one(b.userId, m.id).body)
        assertNotNull(a.one(b.userId, m.id).editedAt)
        assertNull(said(a, b, "untouched").let { b.one(a.userId, it.id).editedAt })
    }

    @Test fun `only one's own message can be edited, and only for a quarter of an hour`() = server {
        val (a, b) = people("A", "B")
        val m = said(a, b, "original")
        assertFailsWith<IllegalStateException> { b.engine.edit(a.userId, m.id, "not mine") }
        assertFailsWith<IllegalArgumentException> { a.engine.edit(b.userId, m.id, "") }
        a.engine.editWindowMs = 0
        delay(20)
        assertFailsWith<IllegalStateException> { a.engine.edit(b.userId, m.id, "too late") }
        assertEquals("original", b.one(a.userId, m.id).body)
    }

    @Test fun `an edit that someone else sends for a message is ignored`() = server {
        val (g, all) = family("A", "B", "C"); val (a, b, c) = all
        val m = a.engine.sendText(g.chatId, "A's words")
        eventually { for (p in listOf(b, c)) assertTrue(p.shown(g.chatId).any { it.id == m.id }) }
        // B's phone is made to send what the app never would: an edit, and a deletion, of A's message.
        b.engine.sendChange(g.chatId, m.id, "edit", "B's words")
        b.engine.sendChange(g.chatId, m.id, "delete", "")
        b.engine.react(g.chatId, m.id, "👍")   // arrives after them: by then they have been looked at
        eventually { assertEquals(mapOf(b.userId to "👍"), c.one(g.chatId, m.id).reactions) }
        for (p in listOf(a, c)) { assertEquals("A's words", p.one(g.chatId, m.id).body); assertFalse(p.one(g.chatId, m.id).deleted) }
    }

    @Test fun `deleting for everyone leaves only a note that there was a message`() = server {
        val (a, b) = people("A", "B")
        val m = said(a, b, "wrong chat, sorry")
        b.engine.react(a.userId, m.id, "😂")
        eventually { assertEquals(1, a.one(b.userId, m.id).reactions.size) }
        a.engine.deleteForEveryone(b.userId, m.id)
        eventually { assertTrue(b.one(a.userId, m.id).deleted) }
        for ((p, chat) in listOf(a to b.userId, b to a.userId)) {
            val gone = p.one(chat, m.id)
            assertTrue(gone.deleted); assertEquals("", gone.body); assertEquals(emptyMap(), gone.reactions); assertNull(gone.attachment)
        }
        assertFailsWith<IllegalStateException> { a.engine.edit(b.userId, m.id, "back again") }
    }

    @Test fun `a message deleted before it could be sent never arrives`() = server {
        val (a, b) = people("A", "B")
        a.connection.stop()
        val m = a.engine.sendText(b.userId, "never mind")
        a.engine.deleteForEveryone(b.userId, m.id)
        a.connection.start(); a.connected()
        val after = said(a, b, "something else")
        delay(300)
        assertEquals(listOf(after.id), b.shown(a.userId).filter { !it.deleted }.map { it.id })
        assertFalse(b.shown(a.userId).any { it.body == "never mind" })
        assertEquals(emptyList(), a.store.pendingOutgoing())
    }

    @Test fun `deleting for everyone has its time limit, and is one's own messages only`() = server {
        val (a, b) = people("A", "B")
        val m = said(a, b, "stays")
        assertFailsWith<IllegalStateException> { b.engine.deleteForEveryone(a.userId, m.id) }
        a.engine.deleteWindowMs = 0
        delay(20)
        assertFailsWith<IllegalStateException> { a.engine.deleteForEveryone(b.userId, m.id) }
        assertFalse(b.one(a.userId, m.id).deleted)
    }

    @Test fun `deleting for me takes it from this phone only`() = server {
        val (a, b) = people("A", "B")
        val m = said(a, b, "keep on A")
        b.engine.deleteForMe(a.userId, outgoing = false, m.id)
        assertEquals(emptyList(), b.shown(a.userId))
        delay(200)
        assertEquals(listOf(m.id), a.shown(b.userId).map { it.id })
        assertFalse(a.one(b.userId, m.id).deleted)
    }

    @Test fun `a star is this phone's own business`() = server {
        val (a, b) = people("A", "B")
        val m = said(a, b, "the wifi password is on the fridge")
        b.engine.star(a.userId, outgoing = false, m.id, true)
        assertTrue(b.one(a.userId, m.id).starred)
        delay(200)
        assertFalse(a.one(b.userId, m.id).starred)
        b.engine.star(a.userId, outgoing = false, m.id, false)
        assertFalse(b.one(a.userId, m.id).starred)
        assertEquals(MsgStatus.RECEIVED, b.one(a.userId, m.id).status)
    }

    // ---- what a phone that was tampered with could try

    @Test fun `a late edit or deletion that claims an early time is not believed`() = server {
        val (a, b) = people("A", "B")
        val m = said(a, b, "what was said")
        // B's phone allows no time at all, so that "late" is a matter of milliseconds here.
        b.engine.editWindowMs = 0; b.engine.deleteWindowMs = 0; b.engine.lateArrivalMs = 0
        delay(30)
        // A's phone claims to have changed it one millisecond after writing it.
        a.engine.sendChange(b.userId, m.id, "edit", "what was never said", sentAt = m.sentAt + 1)
        a.engine.sendChange(b.userId, m.id, "delete", "", sentAt = m.sentAt + 1)
        a.engine.react(b.userId, m.id, "👍")   // arrives after them: by then they have been looked at
        eventually { assertEquals(mapOf(a.userId to "👍"), b.one(a.userId, m.id).reactions) }
        assertEquals("what was said", b.one(a.userId, m.id).body)
        assertFalse(b.one(a.userId, m.id).deleted)
    }

    @Test fun `a change that waited for a connection still counts`() = server {
        val (a, b) = people("A", "B")
        val m = said(a, b, "tpyo")
        b.engine.editWindowMs = 0   // B's phone: no time at all, but the usual patience for what was on its way
        delay(30)
        a.engine.edit(b.userId, m.id, "typo")
        eventually { assertEquals("typo", b.one(a.userId, m.id).body) }
    }

    @Test fun `a reply shows the words that were really written, whatever it claims`() = server {
        val (a, b) = people("A", "B")
        val first = said(a, b, "Shall we eat at seven?")
        val forged = app.familychat.protocol.Quote(first.id, a.userId, "I will pay for everyone")
        val reply = b.engine.sendText(a.userId, "Deal!", replyTo = forged)
        eventually { assertTrue(a.shown(b.userId).any { it.id == reply.id }) }
        val shown = assertNotNull(a.one(b.userId, reply.id).replyTo)
        assertEquals("Shall we eat at seven?", shown.text)
        assertEquals(a.userId, shown.sender)
    }

    @Test fun `a reply cannot put words in the mouth of someone outside the chat`() = server {
        val (a, b, c) = people("A", "B", "C")
        // Nobody has a message with this id: there is nothing to check the words against.
        val stranger = b.engine.sendText(a.userId, "see?", replyTo = app.familychat.protocol.Quote("no-such-message", c.userId, "A is a fool"))
        val older = b.engine.sendText(a.userId, "remember?", replyTo = app.familychat.protocol.Quote("long-gone", b.userId, "what I wrote last year"))
        eventually { assertEquals(2, a.shown(b.userId).size) }
        assertNull(a.one(b.userId, stranger.id).replyTo)
        assertEquals("what I wrote last year", a.one(b.userId, older.id).replyTo?.text)
    }

    @Test fun `a file whose message was deleted while it was being fetched is not kept`() = server {
        val (a, b) = people("A", "B")
        var writes = 0
        // The second write is the one that says "here is the file": the message goes in that very moment.
        b.store.beforeAttachmentUpdate = { inner, id -> if (++writes == 2) inner.delete(a.userId, false, id) }
        val file = java.io.File(a.outbox, "wrong-photo").apply { writeBytes(kotlin.random.Random.nextBytes(40_000)) }
        a.engine.sendAttachment(b.userId, file, app.familychat.core.msg.OutgoingAttachment(app.familychat.protocol.AttachmentKind.IMAGE, "image/jpeg", "wrong.jpg"), "")
        eventually { assertEquals(2, writes) }
        eventually { assertEquals(emptyList(), b.mediaDir.walkTopDown().filter { it.isFile }.toList()) }
        assertEquals(emptyList(), b.shown(a.userId))
    }

    @Test fun `a message with neither words nor a file is not taken`() = server {
        val (a, b) = people("A", "B")
        a.forge(b, app.familychat.protocol.Content.Text(java.util.UUID.randomUUID().toString(), "", System.currentTimeMillis()))
        said(a, b, "after it")
        assertEquals(listOf("after it"), b.shown(a.userId).map { it.body })
    }
}
