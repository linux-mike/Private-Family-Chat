package app.familychat.e2e

import app.familychat.core.call.CallEnd
import app.familychat.core.call.CallOutcome
import app.familychat.core.call.CallPhase
import app.familychat.core.call.CallRecord
import app.familychat.core.msg.Group
import app.familychat.core.msg.MsgKind
import app.familychat.core.net.ConnState
import app.familychat.protocol.CallSignal
import app.familychat.protocol.Content
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Calls of a whole group: real server, real encryption, several phones; only sound and picture are stood in for.
 * Every two phones that are in the call have one connection to each other, and nobody is in charge of the call.
 */
class GroupCallEndToEndTest {
    private fun server(block: suspend TestServer.() -> Unit) = runBlocking { TestServer().use { it.block() } }
    private suspend fun TestClient.connected() = eventually { assertEquals(ConnState.CONNECTED, connection.state.value) }
    private suspend fun TestServer.people(vararg names: String): List<TestClient> = names.map { client(it) }.onEach { it.connected() }

    /** People in one group; the first made it. */
    private suspend fun TestServer.family(vararg names: String): Pair<Group, List<TestClient>> {
        val all = people(*names)
        val g = all[0].engine.createGroup("Family", all.drop(1).map { it.userId })
        eventually { for (p in all) assertEquals(all.size, p.groups.group(g.id)?.members?.size) }
        return g to all
    }

    private val TestClient.call get() = calls.state.value
    private val TestClient.phase get() = call?.phase
    /** Who this phone hears right now. */
    private fun TestClient.hears(): Set<String> = call?.takeUnless { it.over }?.members.orEmpty().filter { it.connected }.map { it.userId }.toSet()
    private fun TestClient.running(g: Group) = calls.ongoing.value[g.id]
    private suspend fun TestClient.callLines(g: Group): List<Pair<Boolean, CallOutcome>> =
        store.chat(g.chatId).filter { it.kind == MsgKind.CALL }.map { it.outgoing to assertNotNull(CallRecord.parse(it.body)).outcome }

    /** All of [those] are in one call and each hears all the others; every two of them have exactly one connection. */
    private suspend fun together(vararg those: TestClient) = eventually {
        val ids = those.map { it.userId }.toSet()
        for (p in those) {
            assertEquals(CallPhase.ACTIVE, p.phase, "phase of ${p.userId.take(4)}")
            assertEquals(ids - p.userId, p.hears(), "whom ${p.userId.take(4)} hears")
        }
        assertEquals(1, those.map { it.call?.callId }.toSet().size, "one call")
        for (x in those) for (y in those) if (x.userId < y.userId) {
            assertEquals(1, x.media.offered.count { it == y.userId }, "the one with the smaller id makes the connection, once")
            assertEquals(0, y.media.offered.count { it == x.userId }, "… and the other one does not")
        }
    }

    private suspend fun TestServer.inACall(g: Group, starter: TestClient, vararg others: TestClient) {
        assertTrue(starter.calls.callGroup(g.id, video = false))
        for (o in others) { eventually { assertEquals(CallPhase.RINGING_HERE, o.phase) }; o.calls.accept() }
        together(starter, *others)
    }

    @Test fun `a group call rings everyone, and whoever answers hears all who are in`() = server {
        val (g, all) = family("A", "B", "C"); val (a, b, c) = all
        assertTrue(a.calls.callGroup(g.id, video = false))
        eventually { assertEquals(CallPhase.RINGING_HERE, b.phase); assertEquals(CallPhase.RINGING_HERE, c.phase) }
        assertEquals(CallPhase.CALLING, a.phase)
        assertEquals(g.id, b.call?.groupId); assertEquals(a.userId, b.call?.peerUserId); assertEquals(false, b.call?.outgoing)
        assertEquals(1, a.media.locals.size, "the one who calls opens the microphone")
        assertEquals(0, b.media.locals.size, "a ringing phone opens nothing")
        b.calls.accept()
        together(a, b)
        assertEquals(CallPhase.RINGING_HERE, c.phase, "the third phone goes on ringing")
        c.calls.accept()
        together(a, b, c)
        eventually { for (p in all) assertEquals(all.map { it.userId }.toSet(), p.running(g)?.members) }
    }

    @Test fun `two answering at the same moment still get exactly one connection to each other`() = server {
        val (g, all) = family("A", "B", "C", "D"); val (a, b, c, d) = all
        assertTrue(a.calls.callGroup(g.id, video = false))
        eventually { for (p in listOf(b, c, d)) assertEquals(CallPhase.RINGING_HERE, p.phase) }
        coroutineScope { listOf(b, c, d).map { async { it.calls.accept() } }.awaitAll() }
        together(a, b, c, d)
    }

    @Test fun `one leaving does not end the call for the others, and it is over when one is left`() = server {
        val (g, all) = family("A", "B", "C"); val (a, b, c) = all
        inACall(g, a, b, c)
        delay(1100)
        c.calls.hangUp()
        eventually { assertEquals(CallEnd.HUNG_UP, c.call?.end) }
        together(a, b)
        eventually { assertEquals(setOf(a.userId, b.userId), c.running(g)?.members, "the one who left sees that the call goes on") }
        assertTrue("close" in c.media.log)
        b.calls.hangUp()
        eventually { assertEquals(CallPhase.ENDED, a.phase); assertEquals(CallEnd.HUNG_UP, a.call?.end) }
        eventually { for (p in all) assertNull(p.running(g), "the call is over on every phone") }
        eventually {
            assertEquals(listOf(true to CallOutcome.ANSWERED), a.callLines(g))
            assertEquals(listOf(false to CallOutcome.ANSWERED), b.callLines(g))
            assertEquals(listOf(false to CallOutcome.ANSWERED), c.callLines(g))
        }
        val line = c.store.chat(g.chatId).single { it.kind == MsgKind.CALL }
        assertEquals(a.userId, line.senderUserId, "the line names who called")
        assertTrue(assertNotNull(CallRecord.parse(line.body)).seconds >= 1)
    }

    @Test fun `a call nobody answers ends as not answered and stops ringing everywhere`() = server {
        val (g, all) = family("A", "B", "C"); val (a, b, c) = all
        a.calls.ringMs = 600
        assertTrue(a.calls.callGroup(g.id, video = true))
        eventually { assertEquals(CallPhase.RINGING_HERE, b.phase); assertEquals(CallPhase.RINGING_HERE, c.phase) }
        eventually { assertEquals(CallEnd.NO_ANSWER, a.call?.end) }
        eventually { assertEquals(CallEnd.MISSED, b.call?.end); assertEquals(CallEnd.MISSED, c.call?.end) }
        eventually {
            assertEquals(listOf(true to CallOutcome.NO_ANSWER), a.callLines(g))
            assertEquals(listOf(false to CallOutcome.MISSED), b.callLines(g))
        }
        for (p in all) assertNull(p.running(g))
        assertTrue("close" in a.media.log)
    }

    @Test fun `declining tells nobody, and the call can be joined later - the line then says so`() = server {
        val (g, all) = family("A", "B", "C"); val (a, b, c) = all
        assertTrue(a.calls.callGroup(g.id, video = false))
        eventually { assertEquals(CallPhase.RINGING_HERE, b.phase); assertEquals(CallPhase.RINGING_HERE, c.phase) }
        b.calls.accept(); together(a, b)
        c.calls.decline()
        eventually { assertEquals(CallEnd.DECLINED, c.call?.end) }
        eventually { assertEquals(listOf(false to CallOutcome.DECLINED), c.callLines(g)) }
        delay(300)
        together(a, b)
        eventually { assertEquals(setOf(a.userId, b.userId), c.running(g)?.members) }
        assertTrue(c.calls.joinGroup(g.id))
        together(a, b, c)
        delay(1100)
        c.calls.hangUp()
        eventually { assertEquals(listOf(false to CallOutcome.ANSWERED), c.callLines(g), "one line for the call, and it says the call was taken") }
    }

    @Test fun `joining needs a call that is running`() = server {
        val (g, all) = family("A", "B"); val (a, b) = all
        assertEquals(false, b.calls.joinGroup(g.id))
        assertNull(b.call)
        inACall(g, a, b)
        a.calls.hangUp()
        eventually { assertEquals(CallPhase.ENDED, b.phase) }
        assertEquals(false, b.calls.joinGroup(g.id), "the call is over: nothing to join")
    }

    @Test fun `a ring that waited on the server too long does not ring - the call shows as running and can be joined`() = server {
        val (g, all) = family("A", "B", "C"); val (a, b, c) = all
        c.connection.stop()
        assertTrue(a.calls.callGroup(g.id, video = false))
        eventually { assertEquals(CallPhase.RINGING_HERE, b.phase) }
        b.calls.accept(); together(a, b)
        c.calls.freshRingMs = 400
        delay(900)
        c.connection.start()
        eventually { assertEquals(listOf(false to CallOutcome.MISSED), c.callLines(g)) }
        assertTrue(c.callStates.none { it.phase == CallPhase.RINGING_HERE }, "it must not ring: ${c.callStates.map { it.phase }}")
        eventually { assertEquals(setOf(a.userId, b.userId), c.running(g)?.members) }
        assertTrue(c.calls.joinGroup(g.id))
        together(a, b, c)
    }

    @Test fun `a ring that waited only a moment does ring`() = server {
        val (g, all) = family("A", "B", "C"); val (a, b, c) = all
        c.connection.stop()
        assertTrue(a.calls.callGroup(g.id, video = false))
        eventually { assertEquals(CallPhase.RINGING_HERE, b.phase) }
        delay(300)
        c.connection.start()
        eventually { assertEquals(CallPhase.RINGING_HERE, c.phase) }
        c.calls.accept(); together(a, c)
    }

    @Test fun `news about a group's call from someone outside the group changes nothing`() = server {
        val (g, all) = family("A", "B", "C"); val (a, b, c) = all
        val (x) = people("X")
        fun news(kind: String, callId: String, members: List<String> = emptyList()) =
            Content.GroupCall(UUID.randomUUID().toString(), callId, g.id, kind, members = members, sentAt = System.currentTimeMillis())
        // No call yet: a stranger cannot make the group's phones ring or show a call.
        val fake = UUID.randomUUID().toString()
        x.forge(b, news(Content.GroupCall.RING, fake, listOf(x.userId)))
        x.forge(b, news(Content.GroupCall.JOIN, fake, listOf(x.userId)))
        delay(500)
        assertNull(b.call); assertNull(b.running(g))
        // In a call: a stranger cannot end it, be let in, or be heard.
        inACall(g, a, b)
        val id = assertNotNull(b.call).callId
        x.forge(b, news(Content.GroupCall.LEAVE, id))
        x.forge(b, news(Content.GroupCall.JOIN, id, listOf(x.userId, b.userId)))
        x.forge(b, Content.Call(UUID.randomUUID().toString(), id, CallSignal.OFFER, sdp = "evil", sentAt = System.currentTimeMillis(), groupId = g.id))
        delay(500)
        together(a, b)
        assertEquals(setOf(a.userId, b.userId), b.running(g)?.members)
        assertTrue(b.media.accepted.none { it == x.userId }); assertTrue(b.media.log.none { "evil" in it })
        // … and a member who is not in the call cannot be made part of it by a signal alone.
        eventually { assertEquals(CallPhase.RINGING_HERE, c.phase) }
        a.forge(c, Content.Call(UUID.randomUUID().toString(), id, CallSignal.OFFER, sdp = "offer-sdp", sentAt = System.currentTimeMillis(), groupId = g.id))
        delay(400)
        assertEquals(CallPhase.RINGING_HERE, c.phase); assertEquals(0, c.media.locals.size)
    }

    @Test fun `someone listed in the call who never connects is dropped, and one left alone is out of the call`() = server {
        val (g, all) = family("A", "B", "C"); val (a, b, c) = all
        assertTrue(a.calls.callGroup(g.id, video = false))
        eventually { assertEquals(CallPhase.RINGING_HERE, b.phase); assertEquals(CallPhase.RINGING_HERE, c.phase) }
        b.calls.accept(); together(a, b)
        a.close()   // that phone dies without a word
        c.calls.connectMs = 600
        c.calls.accept()
        eventually { assertEquals(setOf(b.userId), c.hears()) }
        eventually { assertEquals(listOf(b.userId), c.call?.members?.map { it.userId }, "the dead phone is not kept as part of the call") }
        assertEquals(CallPhase.ACTIVE, c.phase)
        // … and when the last connection breaks, the call is over for the one who is left.
        c.media.fail(assertNotNull(c.call).callId, b.userId)
        eventually { assertEquals(CallPhase.ENDED, c.phase) }
        assertTrue("close" in c.media.log)
        // B is still in it, as far as B can tell: for the others the call stays one that can be joined.
        eventually { assertEquals(true, c.running(g)?.members?.contains(b.userId)) }
    }

    @Test fun `one who loses every connection is out, but the call goes on and can still be joined by all`() = server {
        val (g, all) = family("A", "B", "C", "D"); val (a, b, c, d) = all
        for (p in all) p.calls.stillOnMs = 200
        assertTrue(a.calls.callGroup(g.id, video = false))
        eventually { for (p in listOf(b, c, d)) assertEquals(CallPhase.RINGING_HERE, p.phase) }
        b.calls.accept(); c.calls.accept(); together(a, b, c)
        d.calls.decline(); eventually { assertEquals(CallPhase.ENDED, d.phase) }
        val id = assertNotNull(c.call).callId
        c.media.fail(id, a.userId); c.media.fail(id, b.userId)   // C's network is gone; A and B go on talking
        eventually { assertEquals(CallPhase.ENDED, c.phase) }
        together(a, b)
        eventually {
            for (p in listOf(c, d)) assertEquals(setOf(a.userId, b.userId), p.running(g)?.members, "what ${p.userId.take(4)} knows of the call that goes on")
        }
        delay(600)
        for (p in listOf(c, d)) assertEquals(setOf(a.userId, b.userId), p.running(g)?.members, "… and it stays that way")
        assertTrue(c.calls.joinGroup(g.id), "the one who dropped out can come back")
        eventually { assertEquals(setOf(a.userId, b.userId), c.hears()) }
    }

    @Test fun `joining can be done with the camera on, whatever kind of call it is`() = server {
        val (g, all) = family("A", "B", "C"); val (a, b, c) = all
        assertTrue(a.calls.callGroup(g.id, video = false))
        eventually { assertEquals(CallPhase.RINGING_HERE, b.phase); assertEquals(CallPhase.RINGING_HERE, c.phase) }
        b.calls.accept(); together(a, b)
        c.calls.decline(); eventually { assertEquals(CallPhase.ENDED, c.phase) }
        assertTrue(c.calls.joinGroup(g.id, video = true))
        together(a, b, c)
        assertEquals(true, c.call?.camera)
        eventually { assertEquals(true, a.call?.members?.firstOrNull { it.userId == c.userId }?.camera) }
    }

    @Test fun `in a one-to-one call a group call does not ring but is missed, and in a group call a caller waits`() = server {
        val (g, all) = family("A", "B", "C"); val (a, b, c) = all
        val (x) = people("X")
        assertTrue(x.calls.call(c.userId, video = false))
        eventually { assertEquals(CallPhase.RINGING_HERE, c.phase) }
        c.calls.accept()
        eventually { assertEquals(CallPhase.ACTIVE, c.phase) }
        assertTrue(a.calls.callGroup(g.id, video = false))
        eventually { assertEquals(CallPhase.RINGING_HERE, b.phase) }
        b.calls.accept(); together(a, b)
        eventually { assertEquals(listOf(false to CallOutcome.MISSED), c.callLines(g)) }
        assertEquals(CallPhase.ACTIVE, c.phase); assertNull(c.call?.groupId, "the one-to-one call goes on untouched")
        eventually { assertEquals(setOf(a.userId, b.userId), c.running(g)?.members) }
        // the group's call has waited there: with the other call over, it rings
        x.calls.hangUp(); eventually { assertEquals(CallPhase.RINGING_HERE, c.phase); assertEquals(g.id, c.call?.groupId) }
        c.calls.decline()
        // the other way round
        assertTrue(x.calls.call(a.userId, video = false))
        eventually { assertEquals(x.userId, a.calls.callWaiting.value?.peerUserId); assertEquals(CallPhase.RINGING_THERE, x.phase) }
        together(a, b)
        a.calls.acceptWaiting()
        eventually { assertEquals(CallPhase.ACTIVE, a.phase); assertEquals(x.userId, a.call?.peerUserId); assertNull(a.call?.groupId) }
        eventually { assertEquals(CallPhase.ENDED, b.phase) }
    }

    @Test fun `each person's camera shows on the others`() = server {
        val (g, all) = family("A", "B", "C"); val (a, b, c) = all
        assertTrue(a.calls.callGroup(g.id, video = true))
        eventually { assertEquals(true, b.call?.video); assertEquals(CallPhase.RINGING_HERE, c.phase) }
        b.calls.accept(); c.calls.accept(); together(a, b, c)
        fun TestClient.sees(other: TestClient) = call?.members?.firstOrNull { it.userId == other.userId }?.camera
        eventually { assertEquals(true, a.sees(b)); assertEquals(true, b.sees(a)); assertEquals(true, c.sees(a)) }
        b.calls.setCamera(false)
        eventually { assertEquals(false, a.sees(b)); assertEquals(false, c.sees(b)); assertEquals(true, c.sees(a)) }
        assertEquals(false, b.call?.camera)
    }

    @Test fun `two people starting a call in the same group at the same moment end up in one call`() = server {
        val (g, all) = family("A", "B", "C"); val (a, b, c) = all
        coroutineScope { listOf(a, b).map { async { it.calls.callGroup(g.id, video = false) } }.awaitAll() }
        together(a, b)
        eventually { assertEquals(CallPhase.RINGING_HERE, c.phase); assertEquals(a.call?.callId, c.call?.callId) }
        c.calls.accept(); together(a, b, c)
        a.calls.hangUp(); b.calls.hangUp()
        eventually { assertEquals(1, c.callLines(g).size, "… and keeps one line") }
    }

    @Test fun `a call that is full cannot be joined`() = server {
        val (g, all) = family("A", "B", "C"); val (a, b, c) = all
        for (p in all) p.calls.groupCallMax = 2
        assertTrue(a.calls.callGroup(g.id, video = false))
        eventually { assertEquals(CallPhase.RINGING_HERE, b.phase); assertEquals(CallPhase.RINGING_HERE, c.phase) }
        b.calls.accept(); together(a, b)
        c.calls.accept()
        eventually { assertEquals(CallEnd.BUSY, c.call?.end) }
        delay(300)
        together(a, b)
        assertEquals(0, c.media.locals.size)
        eventually { assertEquals(listOf(false to CallOutcome.FAILED), c.callLines(g), "tried and could not get in: not a missed call") }
    }

    @Test fun `starting a call in a group whose call is running joins that call`() = server {
        val (g, all) = family("A", "B", "C"); val (a, b, c) = all
        assertTrue(a.calls.callGroup(g.id, video = false))
        eventually { assertEquals(CallPhase.RINGING_HERE, b.phase); assertEquals(CallPhase.RINGING_HERE, c.phase) }
        b.calls.accept(); together(a, b)
        c.calls.decline(); eventually { assertEquals(CallPhase.ENDED, c.phase) }
        assertTrue(c.calls.callGroup(g.id, video = false))
        together(a, b, c)
    }

    @Test fun `joining a running call does not ring on the phone that joins`() = server {
        val (g, all) = family("A", "B", "C"); val (a, b, c) = all
        assertTrue(a.calls.callGroup(g.id, video = false))
        eventually { assertEquals(CallPhase.RINGING_HERE, b.phase); assertEquals(CallPhase.RINGING_HERE, c.phase) }
        b.calls.accept(); together(a, b)
        c.calls.decline(); eventually { assertEquals(CallPhase.ENDED, c.phase) }
        val seen = java.util.concurrent.CopyOnWriteArrayList<CallPhase?>()
        val watch = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined).launch { c.calls.state.collect { seen += it?.phase } }
        assertTrue(c.calls.joinGroup(g.id))
        together(a, b, c)
        watch.cancel()
        assertEquals(false, CallPhase.RINGING_HERE in seen, "the phases the joining phone went through: $seen")
    }

    @Test fun `starting a call without knowing of the one that is running leads into the running one`() = server {
        val (g, two) = family("A", "B"); val (a, b) = two
        val c = people("C").single()
        inACall(g, a, b)
        // C comes into the group while the call runs: its phone has heard nothing of it.
        a.engine.addMembers(g.id, listOf(c.userId))
        eventually { for (p in listOf(a, b, c)) assertEquals(3, p.groups.group(g.id)?.members?.size) }
        assertNull(c.running(g))
        assertTrue(c.calls.callGroup(g.id, video = false))
        together(a, b, c)
        delay(300)
        for (p in listOf(a, b, c)) assertEquals(emptyList(), p.callLines(g), "the call C gave up left no trace on ${p.userId.take(4)}")
    }

    @Test fun `someone whose phone dropped out without a word and comes back is connected anew at once`() = server {
        val (g, all) = family("A", "B", "C"); val (a, b, c) = all
        assertTrue(a.calls.callGroup(g.id, video = false))
        eventually { assertEquals(CallPhase.RINGING_HERE, b.phase); assertEquals(CallPhase.RINGING_HERE, c.phase) }
        b.calls.accept(); c.calls.accept(); together(a, b, c)
        // C is gone and nobody hears of it: A and B still hold their connections to C.
        c.connection.stop()
        c.calls.hangUp()
        eventually { assertEquals(CallPhase.ENDED, c.phase) }
        assertEquals(setOf(b.userId, c.userId), a.hears())
        c.connection.start(); c.connected()
        for (p in all) p.calls.connectMs = 60_000   // waiting for the old connections to die must not be what saves it
        assertTrue(c.calls.joinGroup(g.id))
        eventually {
            assertEquals(CallPhase.ACTIVE, c.phase)
            assertEquals(setOf(a.userId, b.userId), c.hears())
        }
        for (p in listOf(a, b)) {
            assertEquals(1, p.media.dropped.count { it == c.userId }, "the old connection to C was closed on ${p.userId.take(4)}")
            eventually { assertEquals(setOf(a.userId, b.userId, c.userId) - p.userId, p.hears()) }
        }
    }

    @Test fun `accepting and hanging up before anyone is heard is not a missed call`() = server {
        val (g, all) = family("A", "B"); val (a, b) = all
        a.media.connects = false; b.media.connects = false
        assertTrue(a.calls.callGroup(g.id, video = false))
        eventually { assertEquals(CallPhase.RINGING_HERE, b.phase) }
        b.calls.accept()
        eventually { assertEquals(CallPhase.CONNECTING, b.phase) }
        b.calls.hangUp()
        eventually { assertEquals(CallPhase.ENDED, b.phase) }
        assertEquals(listOf(false to CallOutcome.ANSWERED), b.callLines(g))
    }

    @Test fun `someone taken out of the group during a call is out of the call`() = server {
        val (g, all) = family("A", "B", "C"); val (a, b, c) = all
        assertTrue(a.calls.callGroup(g.id, video = false))
        eventually { assertEquals(CallPhase.RINGING_HERE, b.phase); assertEquals(CallPhase.RINGING_HERE, c.phase) }
        b.calls.accept(); c.calls.accept(); together(a, b, c)
        a.engine.removeMember(g.id, c.userId)
        eventually { assertEquals(CallPhase.ENDED, c.phase) }
        together(a, b)
        for (p in listOf(a, b)) assertTrue(c.userId in p.media.dropped, "the connection to C was closed on ${p.userId.take(4)}")
        assertTrue("close" in c.media.log, "C's microphone is off")
        eventually { assertEquals(setOf(a.userId, b.userId), a.running(g)?.members) }
    }

    @Test fun `leaving the group during its call leaves the call`() = server {
        val (g, all) = family("A", "B", "C"); val (a, b, c) = all
        assertTrue(a.calls.callGroup(g.id, video = false))
        eventually { assertEquals(CallPhase.RINGING_HERE, b.phase); assertEquals(CallPhase.RINGING_HERE, c.phase) }
        b.calls.accept(); c.calls.accept(); together(a, b, c)
        c.engine.leaveGroup(g.id)
        eventually { assertEquals(CallPhase.ENDED, c.phase) }
        together(a, b)
        assertNull(c.running(g), "who left the group no longer sees its call")
    }

    @Test fun `old news of a call that is long over does not take away a call just started`() = server {
        val (g, all) = family("A", "B", "C"); val (a, b, c) = all
        assertTrue(c.calls.callGroup(g.id, video = false))
        eventually { assertEquals(CallPhase.RINGING_HERE, a.phase); assertEquals(CallPhase.RINGING_HERE, b.phase) }
        val mine = c.call?.callId
        // What had waited on the server while C's phone was off: A and B talked, ten minutes ago.
        val longAgo = System.currentTimeMillis() - 600_000
        val old = Content.GroupCall(java.util.UUID.randomUUID().toString(), java.util.UUID.randomUUID().toString(), g.id, Content.GroupCall.JOIN,
            members = listOf(a.userId, b.userId), sentAt = longAgo, entering = true)
        c.calls.onGroupSignal(a.userId, old, serverTimestamp = longAgo, backlog = true)
        delay(300)
        assertEquals(CallPhase.CALLING, c.phase)
        assertEquals(mine, c.call?.callId)
        assertEquals(CallPhase.RINGING_HERE, a.phase, "A's phone still rings")
        assertEquals(CallPhase.RINGING_HERE, b.phase, "B's phone still rings")
    }

    @Test fun `when the one who rings the group goes out of the group, the ringing stops`() = server {
        val (g, all) = family("A", "B", "C"); val (a, b, c) = all
        assertTrue(a.calls.callGroup(g.id, video = false))
        eventually { assertEquals(CallPhase.RINGING_HERE, b.phase); assertEquals(CallPhase.RINGING_HERE, c.phase) }
        a.engine.leaveGroup(g.id)
        eventually { for (p in all) assertEquals(CallPhase.ENDED, p.phase, "phase of ${p.userId.take(4)}") }
        for (p in listOf(b, c)) assertEquals(listOf(false to CallOutcome.MISSED), p.callLines(g))
    }

    @Test fun `a failure reported for a connection that is not made yet does not end it`() = server {
        val (g, all) = family("A", "B")
        val (first, second) = all.sortedBy { it.userId }   // the smaller id makes the connection, the other waits for it
        first.media.offerDelayMs = 1500
        assertTrue(first.calls.callGroup(g.id, video = false))
        eventually { assertEquals(CallPhase.RINGING_HERE, second.phase) }
        second.calls.accept()
        eventually { assertEquals(CallPhase.CONNECTING, second.phase) }
        // Left over from a connection to the same person that was closed a moment ago.
        second.media.fail(assertNotNull(second.call).callId, first.userId)
        together(first, second)
        assertEquals(0, second.media.dropped.count { it == first.userId })
    }

    @Test fun `the only other one in the call can drop out without a word and come back, and the call goes on`() = server {
        val (g, all) = family("A", "B"); val (a, b) = all
        inACall(g, a, b)
        b.connection.stop()
        b.calls.hangUp()
        eventually { assertEquals(CallPhase.ENDED, b.phase) }
        assertEquals(setOf(b.userId), a.hears())
        b.connection.start(); b.connected()
        for (p in all) p.calls.connectMs = 60_000
        assertTrue(b.calls.joinGroup(g.id))
        eventually {
            assertEquals(CallPhase.ACTIVE, b.phase); assertEquals(setOf(a.userId), b.hears())
            assertEquals(CallPhase.ACTIVE, a.phase); assertEquals(setOf(b.userId), a.hears())
        }
        assertEquals(1, a.media.dropped.count { it == b.userId }, "the old connection was closed")
        assertEquals(1, a.callLines(g).size + if (a.call?.over == false) 1 else 0, "still the one call for A")
    }
}
