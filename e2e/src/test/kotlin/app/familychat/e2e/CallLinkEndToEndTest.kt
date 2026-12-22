package app.familychat.e2e

import app.familychat.core.call.CallEnd
import app.familychat.core.call.CallOutcome
import app.familychat.core.call.CallPhase
import app.familychat.core.call.CallRecord
import app.familychat.core.call.RoomEntry
import app.familychat.core.msg.MsgKind
import app.familychat.core.net.ConnState
import app.familychat.protocol.CallLink
import app.familychat.protocol.groupChatId
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Call links: a call anyone with the link comes into, without a group and without anybody's phone ringing.
 * Real server, real encryption, several phones; only sound and picture are stood in for.
 */
class CallLinkEndToEndTest {
    private fun server(block: suspend TestServer.() -> Unit) = runBlocking { TestServer().use { it.block() } }
    private suspend fun TestClient.connected() = eventually { assertEquals(ConnState.CONNECTED, connection.state.value) }
    private suspend fun TestServer.people(vararg names: String): List<TestClient> = names.map { client(it) }.onEach { it.connected() }

    private val TestClient.call get() = calls.state.value
    private val TestClient.phase get() = call?.phase
    private fun TestClient.hears(): Set<String> = call?.takeUnless { it.over }?.members.orEmpty().filter { it.connected }.map { it.userId }.toSet()
    private suspend fun TestClient.inRoom(link: CallLink): List<String> = api.peekRoom(link.key()).members
    private suspend fun TestClient.lines(link: CallLink): List<CallRecord> =
        store.chat(groupChatId(link.roomId)).filter { it.kind == MsgKind.CALL }.map { assertNotNull(CallRecord.parse(it.body)) }
    private suspend fun together(vararg those: TestClient) = eventually {
        val ids = those.map { it.userId }.toSet()
        for (p in those) { assertEquals(CallPhase.ACTIVE, p.phase); assertEquals(ids - p.userId, p.hears()) }
        assertEquals(1, those.map { it.call?.callId }.toSet().size, "one call")
    }
    /** Something [from] sends to [to] after what is being checked: once it is there, everything before it is too. */
    private suspend fun arrived(from: TestClient, to: TestClient, mark: String) {
        from.engine.sendText(to.userId, mark)
        eventually { assertTrue(to.store.chat(from.userId).any { it.body == mark }) }
    }

    @Test fun `the first one in a room waits, and whoever comes with the link is in the call - nobody is rung`() = server {
        val (a, b, c) = people("Anna", "Ben", "Cleo")
        val link = CallLink.new(video = true)
        assertEquals(RoomEntry.IN, a.calls.joinRoom(link))
        val waiting = assertNotNull(a.call)
        assertEquals(CallPhase.CALLING, waiting.phase)
        assertTrue(waiting.room && waiting.video && waiting.camera)
        assertEquals(link.roomId, waiting.groupId)
        assertEquals(listOf(a.userId), b.inRoom(link))
        arrived(a, b, "nothing rang"); arrived(a, c, "nothing rang")
        assertNull(b.call); assertNull(c.call)
        assertTrue(b.calls.ongoing.value.isEmpty(), "and nothing is said to be running anywhere")

        assertEquals(RoomEntry.IN, b.calls.joinRoom(link, camera = false))
        together(a, b)
        assertTrue(b.call!!.room && !b.call!!.camera)
        assertEquals(a.call!!.callId, b.call!!.callId)
        assertTrue(b.callStates.none { it.phase == CallPhase.RINGING_HERE } && a.callStates.none { it.phase == CallPhase.RINGING_HERE })

        assertEquals(RoomEntry.IN, c.calls.joinRoom(link))
        together(a, b, c)
        assertEquals(setOf(a.userId, b.userId, c.userId), a.inRoom(link).toSet())
    }

    @Test fun `a call set for an event is the same call for everyone who got the event, also after it was called off`() = server {
        val (a, b) = people("Anna", "Ben")
        val link = CallLink.new(video = false)
        val m = a.engine.sendShare(b.userId, app.familychat.protocol.Share(event = app.familychat.protocol.Event("Family call",
            startsAt = System.currentTimeMillis() + 3_600_000, call = link.code())))
        eventually { assertEquals(link, b.store.chat(a.userId).firstOrNull { it.id == m.id }?.share?.event?.callLink()) }
        assertEquals(RoomEntry.IN, b.calls.joinRoom(b.store.chat(a.userId).first { it.id == m.id }.share!!.event!!.callLink()!!))
        assertEquals(RoomEntry.IN, a.calls.joinRoom(a.store.chat(b.userId).first { it.id == m.id }.share!!.event!!.callLink()!!))
        together(a, b)
        assertFalse(a.call!!.video)
        // calling the event off keeps its call in the event (the card no longer offers it)
        a.engine.cancelEvent(b.userId, m.id)
        eventually { assertEquals(true, b.store.chat(a.userId).first { it.id == m.id }.share?.event?.cancelled) }
        assertEquals(link, b.store.chat(a.userId).first { it.id == m.id }.share?.event?.callLink())
    }

    @Test fun `whoever the server lists without anything to show for having the link is not gone to`() = server {
        val (a, x) = people("Anna", "Xaver")
        val link = CallLink.new(video = false)
        // Xaver knows only what the server knows the room by; he says he is in it, and makes up what he shows for it.
        x.api.enterRoom(link.key(), java.util.UUID.randomUUID().toString(), "0".repeat(64))
        assertEquals(listOf(x.userId), a.inRoom(link))
        a.calls.roomBeatMs = 200
        assertEquals(RoomEntry.IN, a.calls.joinRoom(link))
        assertEquals(CallPhase.CALLING, a.phase, "nobody she believes is there: she waits")
        assertTrue(a.call!!.members.isEmpty())
        kotlinx.coroutines.delay(700)   // and the server's next word changes nothing
        assertTrue(a.callStates.none { it.phase == CallPhase.CONNECTING }, "she did not try to reach him")
        // someone who has the link is believed as before
        val b = client("Ben").also { it.connected() }
        assertEquals(RoomEntry.IN, b.calls.joinRoom(link))
        together(a, b)
    }

    @Test fun `made-up names in the news of a room keep nobody out of it`() = server {
        val (a, b, c) = people("Anna", "Ben", "Cleo")
        val link = CallLink.new(video = false)
        assertEquals(RoomEntry.IN, a.calls.joinRoom(link)); assertEquals(RoomEntry.IN, b.calls.joinRoom(link))
        together(a, b)
        val callId = a.call!!.callId
        repeat(6) {
            b.forge(a, app.familychat.protocol.Content.GroupCall(java.util.UUID.randomUUID().toString(), callId, link.roomId, app.familychat.protocol.Content.GroupCall.JOIN,
                members = List(8) { java.util.UUID.randomUUID().toString() }, sentAt = System.currentTimeMillis()))
        }
        arrived(b, a, "all of that is there")
        assertEquals(RoomEntry.IN, c.calls.joinRoom(link))
        together(a, b, c)
    }

    @Test fun `whoever one has blocked is not met in a room`() = server {
        val (a, b) = people("Anna", "Ben")
        val link = CallLink.new(video = false)
        a.block(setOf(b.userId))
        a.calls.roomBeatMs = 200; b.calls.roomBeatMs = 200
        assertEquals(RoomEntry.IN, b.calls.joinRoom(link))
        assertEquals(RoomEntry.IN, a.calls.joinRoom(link))
        assertEquals(CallPhase.CALLING, a.phase, "to her the room is empty")
        kotlinx.coroutines.delay(700)   // several of the server's words later
        assertTrue(a.callStates.none { it.phase == CallPhase.CONNECTING } && b.callStates.none { it.phase == CallPhase.CONNECTING }, "neither phone went to the other")
        assertEquals(CallPhase.CALLING, b.phase)
        // a third person talks to both, as in a group
        val c = client("Cleo").also { it.connected() }
        assertEquals(RoomEntry.IN, c.calls.joinRoom(link))
        eventually { assertEquals(setOf(a.userId, b.userId), c.hears()); assertEquals(setOf(c.userId), a.hears()); assertEquals(setOf(c.userId), b.hears()) }
    }

    @Test fun `whoever leaves is out, the others talk on, and the last one out leaves the room empty`() = server {
        val (a, b, c) = people("Anna", "Ben", "Cleo")
        val link = CallLink.new(video = false)
        a.calls.joinRoom(link); b.calls.joinRoom(link); c.calls.joinRoom(link)
        together(a, b, c)
        c.calls.hangUp()
        together(a, b)
        assertEquals(CallEnd.HUNG_UP, c.call?.end)
        eventually { assertEquals(setOf(a.userId, b.userId), a.inRoom(link).toSet()) }
        b.calls.hangUp()
        eventually { assertEquals(CallPhase.ENDED, a.phase) }
        eventually { assertEquals(emptyList(), c.inRoom(link)) }
        // The same link, another day: a new call in the same room.
        val before = a.call!!.callId
        assertEquals(RoomEntry.IN, b.calls.joinRoom(link))
        assertEquals(CallPhase.CALLING, b.phase)
        assertNotEquals(before, b.call!!.callId)
        assertEquals(RoomEntry.IN, a.calls.joinRoom(link))
        together(a, b)
    }

    @Test fun `a call by link keeps a line among the calls that says so, and makes no chat`() = server {
        val (a, b) = people("Anna", "Ben")
        val link = CallLink.new(video = true)
        a.calls.joinRoom(link); b.calls.joinRoom(link)
        together(a, b)
        a.calls.hangUp()
        eventually { assertEquals(CallPhase.ENDED, b.phase) }
        eventually {
            for (p in listOf(a, b)) {
                val line = p.lines(link).single()
                assertTrue(line.link, "a call link's line")
                assertTrue(line.video)
                assertEquals(CallOutcome.ANSWERED, line.outcome)
            }
        }
        assertEquals(CallRecord(true, CallOutcome.ANSWERED, 12, link = true), CallRecord.parse(CallRecord(true, CallOutcome.ANSWERED, 12, link = true).encode()))
        assertFalse(assertNotNull(CallRecord.parse(CallRecord(false, CallOutcome.MISSED).encode())).link)
        // Waited, and nobody came:
        val other = CallLink.new(video = false)
        a.calls.joinRoom(other)
        a.calls.hangUp()
        eventually { assertEquals(listOf(CallOutcome.CANCELLED), a.lines(other).map { it.outcome }) }
        assertTrue(a.lines(other).single().link)
    }

    @Test fun `waiting alone ends by itself after a while`() = server {
        val (a, b) = people("Anna", "Ben")
        val link = CallLink.new(video = false)
        a.calls.roomWaitMs = 400
        a.calls.joinRoom(link)
        assertEquals(CallPhase.CALLING, a.phase)
        eventually { assertEquals(CallPhase.ENDED, a.phase) }
        assertEquals(CallEnd.NO_ANSWER, a.call?.end)
        eventually { assertEquals(emptyList(), b.inRoom(link)) }
        assertTrue(a.media.log.any { it.startsWith("close") }, "the microphone is given back: ${a.media.log}")
    }

    @Test fun `two who come into an empty room at the same moment are in one call`() = server {
        val (a, b) = people("Anna", "Ben")
        val link = CallLink.new(video = true)
        coroutineScope { listOf(async { a.calls.joinRoom(link) }, async { b.calls.joinRoom(link) }).awaitAll() }
        together(a, b)
    }

    @Test fun `someone whose phone died is still listed for a moment - whoever comes then waits and is found`() = server {
        val (a, b, c) = people("Anna", "Ben", "Cleo")
        val link = CallLink.new(video = false)
        // Anna's phone said it is in the room, and is gone without a word.
        val dead = java.util.UUID.randomUUID().toString()
        a.api.enterRoom(link.key(), dead)
        b.calls.connectMs = 500
        assertEquals(RoomEntry.IN, b.calls.joinRoom(link))
        assertEquals(dead, b.call!!.callId)
        // Nobody answers: Ben does not fail, he waits like the first one in a room.
        eventually { assertEquals(CallPhase.CALLING, b.phase); assertTrue(b.call!!.members.isEmpty()) }
        assertEquals(RoomEntry.IN, c.calls.joinRoom(link))
        together(b, c)
    }

    @Test fun `a full call is full, and whoever was turned away is not listed in the room`() = server {
        val (a, b, c) = people("Anna", "Ben", "Cleo")
        val link = CallLink.new(video = false)
        a.calls.joinRoom(link); b.calls.joinRoom(link)
        together(a, b)
        c.calls.groupCallMax = 2
        assertEquals(RoomEntry.FULL, c.calls.joinRoom(link))
        assertNull(c.call)
        eventually { assertEquals(setOf(a.userId, b.userId), a.inRoom(link).toSet()) }
        together(a, b)
    }

    @Test fun `a link does not take this phone out of the call it is in`() = server {
        val (a, b, c) = people("Anna", "Ben", "Cleo")
        assertTrue(a.calls.call(b.userId, false))
        eventually { assertEquals(CallPhase.RINGING_HERE, b.phase) }
        b.calls.accept()
        eventually { assertEquals(CallPhase.ACTIVE, a.phase) }
        val link = CallLink.new(video = false)
        assertEquals(RoomEntry.IN_A_CALL, a.calls.joinRoom(link))
        assertEquals(CallPhase.ACTIVE, a.phase)
        assertNull(a.call!!.groupId)
        assertEquals(emptyList(), c.inRoom(link))
    }

    @Test fun `a link that names one of this phone's groups as its room is not followed`() = server {
        val (a, b) = people("Anna", "Ben")
        val g = a.engine.createGroup("Family", listOf(b.userId))
        eventually { assertNotNull(b.groups.group(g.id)) }
        assertEquals(RoomEntry.NOT_A_ROOM, b.calls.joinRoom(CallLink(g.id, video = false)))
        assertNull(b.call)
        assertEquals(emptyList(), a.inRoom(CallLink(g.id, false)))
        arrived(b, a, "after")
        assertTrue(a.calls.ongoing.value.isEmpty() && a.call == null, "and the group hears of no call")
    }

    @Test fun `without the server nobody can be found - the link says so and leaves no call behind`() = server {
        val (a) = people("Anna")
        val link = CallLink.new(video = true)
        val lonely = app.familychat.core.call.CallEngine(a.userId, { _, _ -> true }, FakeCallMedia(), { }, kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default))
        assertEquals(RoomEntry.NO_SERVER, lonely.joinRoom(link))
        assertNull(lonely.state.value)
    }

    @Test fun `emoji and raised hands reach the others in a call by link`() = server {
        val (a, b) = people("Anna", "Ben")
        val link = CallLink.new(video = true)
        a.calls.joinRoom(link); b.calls.joinRoom(link)
        together(a, b)
        assertTrue(a.calls.react("👍"))
        eventually { assertTrue(b.reactions.any { it.userId == a.userId && it.emoji == "👍" }) }
        b.calls.setHand(true)
        eventually { assertTrue(a.call!!.members.single { it.userId == b.userId }.hand) }
    }

    @Test fun `someone not in the room says nothing in it - news that names the room come only from those who have the link`() = server {
        val (a, b, c) = people("Anna", "Ben", "Cleo")
        val link = CallLink.new(video = false)
        a.calls.joinRoom(link); b.calls.joinRoom(link)
        together(a, b)
        // Cleo does not have the link. She guesses nothing: a call of her own to Anna simply waits, as any call would.
        assertTrue(c.calls.call(a.userId, false))
        eventually { assertNotNull(a.calls.callWaiting.value) }
        assertEquals(setOf(b.userId), a.hears())
        assertEquals(1, a.call!!.members.size)
    }

    @Test fun `whoever the others did not hear of is found when this phone says again that it is there`() = server {
        val (a, b, c) = people("Anna", "Ben", "Cleo")
        val link = CallLink.new(video = false)
        a.calls.roomBeatMs = 600_000   // Anna's phone says "I am here" only when the test makes it
        a.calls.joinRoom(link); c.calls.joinRoom(link)
        together(a, c)
        // The server lost sight of Anna (her phone was not heard from for a while), and Ben comes: he is told of Cleo only.
        a.api.leaveRoom(link.key())
        assertEquals(RoomEntry.IN, b.calls.joinRoom(link))
        eventually {
            assertEquals(CallPhase.ACTIVE, b.phase)
            assertEquals(setOf(c.userId), b.hears(), "Ben reaches whom he was told of")
            assertEquals(setOf(a.userId, b.userId), c.hears())
        }
        arrived(b, a, "nothing of Ben's coming reached Anna")
        assertEquals(setOf(c.userId), a.hears())
        // Anna's connection to the server is back: her phone says that it is in the room, hears of Ben, and reaches him.
        a.connection.stop()
        a.connection.start(); a.connected()
        together(a, b, c)
        assertEquals(setOf(a.userId, b.userId, c.userId), b.inRoom(link).toSet())
    }

    @Test fun `two who each wait in the room without knowing of the other end up in one call`() = server {
        val (a, b) = people("Anna", "Ben")
        val link = CallLink.new(video = false)
        a.calls.roomBeatMs = 300
        a.calls.joinRoom(link)
        val first = a.call!!.callId
        // The server lost sight of Anna, and Ben finds the room empty: he waits in a call of his own.
        a.api.leaveRoom(link.key())
        b.calls.joinRoom(link)
        assertNotEquals(first, b.call!!.callId)
        // Anna's phone says again that it is there, hears that the room's call is Ben's now, and goes into it.
        together(a, b)
        assertEquals(b.call!!.callId, a.call!!.callId)
        // The call Anna gave up leaves no line of its own.
        a.calls.hangUp()
        eventually { assertEquals(listOf(CallOutcome.ANSWERED), a.lines(link).map { it.outcome }) }
    }
}
