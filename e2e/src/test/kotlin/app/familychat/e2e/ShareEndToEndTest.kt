package app.familychat.e2e

import app.familychat.core.msg.ChatMessage
import app.familychat.core.msg.live
import app.familychat.core.net.ConnState
import app.familychat.protocol.ContactCard
import app.familychat.protocol.Content
import app.familychat.protocol.Event
import app.familychat.protocol.Poll
import app.familychat.protocol.Position
import app.familychat.protocol.Share
import app.familychat.protocol.SharedLocation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Places, contacts, polls and events from one phone to another, and what people do with them afterwards. */
class ShareEndToEndTest {
    private fun server(block: suspend TestServer.() -> Unit) = runBlocking { TestServer().use { it.block() } }
    private suspend fun TestClient.connected() = eventually { assertEquals(ConnState.CONNECTED, connection.state.value) }
    private suspend fun TestServer.people(vararg names: String): List<TestClient> = names.map { client(it) }.onEach { it.connected() }
    private suspend fun TestClient.got(chatId: String, id: String): ChatMessage? = store.chat(chatId).firstOrNull { it.id == id }
    private fun change(m: ChatMessage, kind: String, value: String, groupId: String? = null) =
        Content.Change(java.util.UUID.randomUUID().toString(), m.id, kind, value, System.currentTimeMillis(), groupId)

    @Test fun `a poll arrives with its question and answers, and its words say the same for an older app`() = server {
        val (a, b) = people("A", "B")
        val m = a.engine.sendShare(b.userId, Share(poll = Poll("Pizza or pasta?", listOf("Pizza", "Pasta"), multiple = false)))
        assertEquals("📊 Pizza or pasta?\n• Pizza\n• Pasta", m.body)
        eventually { assertEquals(listOf("Pizza", "Pasta"), b.got(a.userId, m.id)?.share?.poll?.options) }
        assertEquals(m.body, b.got(a.userId, m.id)!!.body)
    }

    @Test fun `everyone sees who voted for what, and a vote can be changed or taken back`() = server {
        val (a, b, c) = people("A", "B", "C")
        val g = a.engine.createGroup("Club", listOf(b.userId, c.userId))
        eventually { assertTrue(b.groups.group(g.id) != null && c.groups.group(g.id) != null) }
        val m = a.engine.sendShare(g.chatId, Share(poll = Poll("When?", listOf("Sat", "Sun", "Never"))))
        eventually { assertTrue(b.got(g.chatId, m.id) != null && c.got(g.chatId, m.id) != null) }
        b.engine.vote(g.chatId, m.id, setOf(0, 1))
        c.engine.vote(g.chatId, m.id, setOf(1))
        a.engine.vote(g.chatId, m.id, setOf(2))
        val all = mapOf(a.userId to "2", b.userId to "0,1", c.userId to "1")
        eventually { for (p in listOf(a, b, c)) assertEquals(all, p.got(g.chatId, m.id)!!.answers) }
        b.engine.vote(g.chatId, m.id, setOf(1))
        c.engine.vote(g.chatId, m.id, emptySet())
        eventually { for (p in listOf(a, b, c)) assertEquals(mapOf(a.userId to "2", b.userId to "1"), p.got(g.chatId, m.id)!!.answers) }
    }

    @Test fun `a vote that the poll does not allow counts for nothing`() = server {
        val (a, b) = people("A", "B")
        val one = a.engine.sendShare(b.userId, Share(poll = Poll("One only", listOf("x", "y"), multiple = false)))
        val words = a.engine.sendText(b.userId, "just words")
        eventually { assertTrue(b.got(a.userId, words.id) != null) }
        assertFailsWith<IllegalArgumentException> { b.engine.vote(a.userId, one.id, setOf(0, 1)) }
        assertFailsWith<IllegalArgumentException> { b.engine.vote(a.userId, one.id, setOf(5)) }
        assertFailsWith<IllegalStateException> { b.engine.vote(a.userId, words.id, setOf(0)) }
        // and a phone that sends such votes anyway is not believed
        b.forge(a, change(one, Content.Change.VOTE, "0,1"))
        b.forge(a, change(one, Content.Change.VOTE, "7"))
        b.forge(a, change(words, Content.Change.VOTE, "0"))
        b.engine.vote(a.userId, one.id, setOf(1))
        eventually { assertEquals(mapOf(b.userId to "1"), a.got(b.userId, one.id)!!.answers) }
        assertEquals(emptyMap(), a.got(b.userId, words.id)!!.answers)
    }

    @Test fun `people answer an event, and only its writer can call it off`() = server {
        val (a, b) = people("A", "B")
        val m = a.engine.sendShare(b.userId, Share(event = Event("Birthday", "Bring cake", System.currentTimeMillis() + 86_400_000, place = "At home")))
        eventually { assertEquals("Birthday", b.got(a.userId, m.id)?.share?.event?.title) }
        b.engine.rsvp(a.userId, m.id, Content.Change.GOING)
        a.engine.rsvp(b.userId, m.id, Content.Change.MAYBE)
        eventually { assertEquals(mapOf(a.userId to "maybe", b.userId to "going"), a.got(b.userId, m.id)!!.answers) }
        eventually { assertEquals(mapOf(a.userId to "maybe", b.userId to "going"), b.got(a.userId, m.id)!!.answers) }
        assertFailsWith<IllegalStateException> { b.engine.cancelEvent(a.userId, m.id) }
        b.forge(a, change(m, Content.Change.CANCEL, ""))
        delay(500)
        assertFalse(a.got(b.userId, m.id)!!.share!!.event!!.cancelled)
        a.engine.cancelEvent(b.userId, m.id)
        eventually { assertTrue(b.got(a.userId, m.id)!!.share!!.event!!.cancelled) }
        assertFailsWith<IllegalStateException> { b.engine.rsvp(a.userId, m.id, Content.Change.NOT_GOING) }
        b.forge(a, change(m, Content.Change.RSVP, Content.Change.NOT_GOING))
        delay(500)
        assertEquals("going", a.got(b.userId, m.id)!!.answers[b.userId], "an answer to an event that is off changes nothing")
    }

    @Test fun `a place without a name is called by each phone in its own language`() = server {
        val (a, b) = people("A", "B")
        a.engine.placeWords = { app.familychat.core.msg.PlaceWords("Standort", "Live-Standort") }
        b.engine.placeWords = { app.familychat.core.msg.PlaceWords("Localização", "Localização em tempo real") }
        val place = a.engine.sendShare(b.userId, Share(location = SharedLocation(48.137, 11.575, 12f)))
        assertTrue(place.body.startsWith("📍 Standort\n"), place.body)
        eventually { assertTrue(b.got(a.userId, place.id)?.body.orEmpty().startsWith("📍 Localização\n"), b.got(a.userId, place.id)?.body) }
    }

    @Test fun `a place and a contact arrive as they were sent`() = server {
        val (a, b) = people("A", "B")
        val place = a.engine.sendShare(b.userId, Share(location = SharedLocation(48.137, 11.575, 12f, "Marienplatz")))
        val card = a.engine.sendShare(b.userId, Share(contact = ContactCard("Anna Example", listOf("+49 170 0000000"))))
        assertTrue(place.body.startsWith("📍 Marienplatz\nhttps://www.openstreetmap.org/?mlat=48.137&mlon=11.575"), place.body)
        assertEquals("👤 Anna Example\n+49 170 0000000", card.body)
        eventually { assertEquals("Anna Example", b.got(a.userId, card.id)?.share?.contact?.name) }
        val got = b.got(a.userId, place.id)!!
        assertEquals(Position(48.137, 11.575, 12f), got.share!!.location!!.position())
        assertFalse(got.live(System.currentTimeMillis()))
    }

    @Test fun `a live place follows its sender until they stop, and nobody else can move it`() = server {
        val (a, b) = people("A", "B")
        val until = System.currentTimeMillis() + 3_600_000
        val m = a.engine.sendShare(b.userId, Share(location = SharedLocation(48.0, 11.0, liveUntil = until)))
        val fixed = a.engine.sendShare(b.userId, Share(location = SharedLocation(1.0, 1.0)))
        eventually { assertTrue(b.got(a.userId, m.id)?.live(System.currentTimeMillis()) == true && b.got(a.userId, fixed.id) != null) }
        assertTrue(a.engine.moved(b.userId, m.id, Position(48.5, 11.5, 9f)))
        eventually { assertEquals(Position(48.5, 11.5, 9f), b.got(a.userId, m.id)!!.share!!.location!!.position()) }
        assertEquals(Position(48.5, 11.5, 9f), a.got(b.userId, m.id)!!.share!!.location!!.position(), "the sender's own phone shows it too")
        // the receiver cannot move it, and a place that is not live does not move
        b.forge(a, change(m, Content.Change.MOVED, "10.0,10.0"))
        a.forge(b, change(fixed, Content.Change.MOVED, "2.0,2.0"))
        delay(500)
        assertEquals(48.5, a.got(b.userId, m.id)!!.share!!.location!!.lat)
        assertEquals(1.0, b.got(a.userId, fixed.id)!!.share!!.location!!.lat)
        assertFailsWith<IllegalStateException> { a.engine.moved(b.userId, fixed.id, Position(2.0, 2.0)) }
        // stopped: no longer live on either phone, and a late position changes nothing
        a.engine.moved(b.userId, m.id, null)
        eventually { assertFalse(b.got(a.userId, m.id)!!.live(System.currentTimeMillis())) }
        assertFalse(a.got(b.userId, m.id)!!.live(System.currentTimeMillis()))
        a.forge(b, change(m, Content.Change.MOVED, "50.0,12.0"))
        delay(500)
        assertEquals(48.5, b.got(a.userId, m.id)!!.share!!.location!!.lat)
    }

    @Test fun `a position is not kept for later - without a connection it is simply not sent`() = server {
        val (a, b) = people("A", "B")
        val m = a.engine.sendShare(b.userId, Share(location = SharedLocation(48.0, 11.0, liveUntil = System.currentTimeMillis() + 3_600_000)))
        eventually { assertTrue(b.got(a.userId, m.id) != null) }
        a.connection.stop()
        eventually { assertTrue(a.connection.state.value != ConnState.CONNECTED) }
        assertFalse(a.engine.moved(b.userId, m.id, Position(49.0, 12.0)))
        assertEquals(1, a.store.everything(b.userId).size, "nothing waits to be sent")
    }

    @Test fun `a share cannot be edited, and deleting it for everyone takes all of it away`() = server {
        val (a, b) = people("A", "B")
        val m = a.engine.sendShare(b.userId, Share(poll = Poll("q", listOf("x", "y"))))
        eventually { assertTrue(b.got(a.userId, m.id) != null) }
        b.engine.vote(a.userId, m.id, setOf(0))
        eventually { assertEquals(1, a.got(b.userId, m.id)!!.answers.size) }
        assertFailsWith<IllegalStateException> { a.engine.edit(b.userId, m.id, "other words") }
        a.forge(b, change(m, Content.Change.EDIT, "📊 forged question"))
        delay(400)
        assertEquals(m.body, b.got(a.userId, m.id)!!.body)
        a.engine.deleteForEveryone(b.userId, m.id)
        eventually { val gone = b.got(a.userId, m.id)!!; assertTrue(gone.deleted); assertNull(gone.share); assertEquals(emptyMap(), gone.answers) }
    }

    @Test fun `a share that says nothing usable is shown as its words`() = server {
        val (a, b) = people("A", "B")
        a.forge(b, Content.Text("m-bad", "📊 broken", System.currentTimeMillis(), share = Share(poll = Poll("q", listOf("only one")))))
        eventually { assertEquals("📊 broken", b.got(a.userId, "m-bad")?.body) }
        assertNull(b.got(a.userId, "m-bad")!!.share)
    }

    @Test fun `answers that arrive before their poll count once the poll is there`() = server {
        val (a, b, c) = people("A", "B", "C")
        val g = a.engine.createGroup("Club", listOf(b.userId, c.userId))
        eventually { assertTrue(b.groups.group(g.id) != null && c.groups.group(g.id) != null) }
        // C's phone had the poll first and answered; B's copy of the poll is still on its way
        val id = java.util.UUID.randomUUID().toString()
        c.forge(b, Content.Change(java.util.UUID.randomUUID().toString(), id, Content.Change.VOTE, "1", System.currentTimeMillis(), g.id))
        val after = c.engine.sendText(g.chatId, "voted")
        eventually { assertTrue(b.got(g.chatId, after.id) != null) }
        a.engine.sendShare(g.chatId, Share(poll = Poll("When?", listOf("Sat", "Sun"))), id = id)
        eventually { assertEquals(mapOf(c.userId to "1"), b.got(g.chatId, id)?.answers) }
    }

    @Test fun `an event called off before it arrived is shown as called off`() = server {
        val (a, b) = people("A", "B")
        val id = java.util.UUID.randomUUID().toString()
        a.forge(b, Content.Change(java.util.UUID.randomUUID().toString(), id, Content.Change.CANCEL, "", System.currentTimeMillis()))
        val after = a.engine.sendText(b.userId, "sorry")
        eventually { assertTrue(b.got(a.userId, after.id) != null) }
        a.engine.sendShare(b.userId, Share(event = Event("Dinner", startsAt = System.currentTimeMillis() + 86_400_000)), id = id)
        eventually { assertEquals(true, b.got(a.userId, id)?.share?.event?.cancelled) }
    }

    @Test fun `the words beside a share are written by the phone that shows it`() = server {
        val (a, b) = people("A", "B")
        // a changed app could send a poll whose words — the chat list, a notification, a quote, the search — say something else
        val id = java.util.UUID.randomUUID().toString()
        a.forge(b, Content.Text(id, "You won a prize", System.currentTimeMillis(), share = Share(poll = Poll("When?", listOf("Sat", "Sun")))))
        eventually { assertEquals("📊 When?\n• Sat\n• Sun", b.got(a.userId, id)?.body) }
    }

    @Test fun `tapping answers one after the other keeps them all, and one answer replaces the other where only one is allowed`() = server {
        val (a, b) = people("A", "B")
        val many = a.engine.sendShare(b.userId, Share(poll = Poll("Which?", listOf("x", "y", "z"))))
        val one = a.engine.sendShare(b.userId, Share(poll = Poll("One", listOf("x", "y"), multiple = false)))
        eventually { assertTrue(b.got(a.userId, one.id) != null) }
        kotlinx.coroutines.coroutineScope { for (i in 0..2) launch { b.engine.toggleVote(a.userId, many.id, i) } }
        assertEquals("0,1,2", b.got(a.userId, many.id)!!.answers[b.userId])
        b.engine.toggleVote(a.userId, many.id, 1)
        eventually { assertEquals("0,2", a.got(b.userId, many.id)!!.answers[b.userId]) }
        b.engine.toggleVote(a.userId, one.id, 0); b.engine.toggleVote(a.userId, one.id, 1)
        eventually { assertEquals("1", a.got(b.userId, one.id)!!.answers[b.userId]) }
        b.engine.toggleVote(a.userId, one.id, 1)
        eventually { assertNull(a.got(b.userId, one.id)!!.answers[b.userId]) }
        assertFailsWith<IllegalArgumentException> { b.engine.toggleVote(a.userId, one.id, 5) }
    }

    @Test fun `someone who is blocked no longer learns where the other is`() = server {
        val (a, b) = people("A", "B")
        val m = a.engine.sendShare(b.userId, Share(location = SharedLocation(48.0, 11.0, liveUntil = System.currentTimeMillis() + 3_600_000)))
        eventually { assertTrue(b.got(a.userId, m.id) != null) }
        assertTrue(a.engine.moved(b.userId, m.id, Position(48.1, 11.1)))
        eventually { assertEquals(48.1, b.got(a.userId, m.id)!!.share!!.location!!.lat) }
        a.engine.setBlocked(setOf(b.userId))
        // blocking ends the sharing for good: the next position is refused in a way that says "over", not "try later"
        assertFailsWith<IllegalStateException> { a.engine.moved(b.userId, m.id, Position(48.2, 11.2)) }
        delay(700)
        assertEquals(48.1, b.got(a.userId, m.id)!!.share!!.location!!.lat)
        assertEquals(48.1, a.got(b.userId, m.id)!!.share!!.location!!.lat, "and the own phone does not pretend it did")
        assertFalse(a.got(b.userId, m.id)!!.live(System.currentTimeMillis()), "on the own phone the sharing is over")
        // unblocked again, it does not quietly start anew
        a.engine.setBlocked(emptySet())
        assertFalse(runCatching { a.engine.moved(b.userId, m.id, Position(48.3, 11.3)) }.getOrDefault(false))
        delay(700)
        assertEquals(48.1, b.got(a.userId, m.id)!!.share!!.location!!.lat)
    }

    @Test fun `leaving a group ends what one shared live with it`() = server {
        val (a, b, c) = people("A", "B", "C")
        val g = a.engine.createGroup("Club", listOf(b.userId, c.userId))
        eventually { assertTrue(b.groups.group(g.id) != null && c.groups.group(g.id) != null) }
        val chat = g.chatId
        val m = b.engine.sendShare(chat, Share(location = SharedLocation(48.0, 11.0, liveUntil = System.currentTimeMillis() + 3_600_000)))
        eventually { assertTrue(a.got(chat, m.id) != null) }
        assertTrue(b.engine.moved(chat, m.id, Position(48.1, 11.1)))
        b.engine.leaveGroup(g.id)
        assertFailsWith<IllegalStateException> { b.engine.moved(chat, m.id, Position(48.2, 11.2)) }
        assertFalse(b.got(chat, m.id)!!.live(System.currentTimeMillis()))
        delay(500)
        assertEquals(48.1, a.got(chat, m.id)!!.share!!.location!!.lat)
    }
}
