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
import app.familychat.protocol.HangupReason
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * What goes on around a call beyond ringing and talking: a second caller who waits, ringing only some of a group,
 * emoji and raised hands. Real server, real encryption, several phones; only sound and picture are stood in for.
 */
class CallExtrasEndToEndTest {
    private fun server(block: suspend TestServer.() -> Unit) = runBlocking { TestServer().use { it.block() } }
    private suspend fun TestClient.connected() = eventually { assertEquals(ConnState.CONNECTED, connection.state.value) }
    private suspend fun TestServer.people(vararg names: String): List<TestClient> = names.map { client(it) }.onEach { it.connected() }
    private suspend fun TestServer.family(vararg names: String): Pair<Group, List<TestClient>> {
        val all = people(*names)
        val g = all[0].engine.createGroup("Family", all.drop(1).map { it.userId })
        eventually { for (p in all) assertEquals(all.size, p.groups.group(g.id)?.members?.size) }
        return g to all
    }

    private val TestClient.call get() = calls.state.value
    private val TestClient.phase get() = call?.phase
    private val TestClient.knock get() = calls.callWaiting.value
    private fun TestClient.hears(): Set<String> = call?.takeUnless { it.over }?.members.orEmpty().filter { it.connected }.map { it.userId }.toSet()
    private fun TestClient.running(g: Group) = calls.ongoing.value[g.id]
    private suspend fun TestClient.callsWith(peer: TestClient): List<Pair<Boolean, CallOutcome>> =
        store.chat(peer.userId).filter { it.kind == MsgKind.CALL }.map { it.outgoing to assertNotNull(CallRecord.parse(it.body)).outcome }
    private suspend fun TestClient.callLines(g: Group): List<Pair<Boolean, CallOutcome>> =
        store.chat(g.chatId).filter { it.kind == MsgKind.CALL }.map { it.outgoing to assertNotNull(CallRecord.parse(it.body)).outcome }

    private suspend fun talking(a: TestClient, b: TestClient) {
        assertTrue(a.calls.call(b.userId, false))
        eventually { assertEquals(CallPhase.RINGING_HERE, b.phase) }
        b.calls.accept()
        eventually { assertEquals(CallPhase.ACTIVE, a.phase); assertEquals(CallPhase.ACTIVE, b.phase) }
    }
    private suspend fun together(vararg those: TestClient) = eventually {
        val ids = those.map { it.userId }.toSet()
        for (p in those) { assertEquals(CallPhase.ACTIVE, p.phase); assertEquals(ids - p.userId, p.hears()) }
        assertEquals(1, those.map { it.call?.callId }.toSet().size, "one call")
    }
    /** [c] calls [b], who is talking: the call waits on b's phone. */
    private suspend fun knocking(c: TestClient, b: TestClient) {
        assertTrue(c.calls.call(b.userId, false))
        eventually { assertEquals(c.userId, b.knock?.peerUserId) }
    }

    // ---- a second caller waits

    @Test fun `someone calling a person who is in a call waits there - they hear it ring, and the call goes on`() = server {
        val (a, b, c) = people("A", "B", "C")
        talking(a, b)
        knocking(c, b)
        eventually { assertEquals(CallPhase.RINGING_THERE, c.phase) }
        assertEquals(CallPhase.RINGING_HERE, b.knock?.phase); assertEquals(false, b.knock?.outgoing)
        assertEquals(CallPhase.ACTIVE, b.phase); assertEquals(a.userId, b.call?.peerUserId)
        assertEquals(CallPhase.ACTIVE, a.phase)
        assertFalse(b.calls.call(c.userId, video = false), "a phone in a call cannot start another")
        assertEquals(listOf("accept:offer-sdp"), b.media.log.filter { it.startsWith("accept") }, "nothing of the waiting call is opened")
    }

    @Test fun `taking the call that waits ends the one that runs`() = server {
        val (a, b, c) = people("A", "B", "C")
        talking(a, b)
        knocking(c, b)
        b.calls.acceptWaiting()
        eventually { assertEquals(CallPhase.ACTIVE, b.phase); assertEquals(c.userId, b.call?.peerUserId); assertEquals(CallPhase.ACTIVE, c.phase) }
        assertEquals(c.call?.callId, b.call?.callId)
        assertNull(b.knock)
        eventually { assertEquals(CallPhase.ENDED, a.phase); assertEquals(CallEnd.HUNG_UP, a.call?.end) }
        eventually { assertEquals(listOf(false to CallOutcome.ANSWERED), b.callsWith(a)) }
        c.calls.hangUp()
        eventually { assertEquals(listOf(false to CallOutcome.ANSWERED), b.callsWith(c)); assertEquals(listOf(true to CallOutcome.ANSWERED), c.callsWith(b)) }
    }

    @Test fun `a waiting video call can be taken without one's own camera`() = server {
        val (a, b, c) = people("A", "B", "C")
        talking(a, b)
        assertTrue(c.calls.call(b.userId, true))
        eventually { assertEquals(c.userId, b.knock?.peerUserId) }
        b.calls.acceptWaiting(camera = false)
        eventually { assertEquals(CallPhase.ACTIVE, b.phase); assertEquals(CallPhase.ACTIVE, c.phase) }
        assertEquals(false, b.call?.camera, "the camera was never on, not for an instant")
        assertEquals(listOf(false, false), b.media.acceptedWithCamera.toList(), "both calls taken without it")
        eventually { assertEquals(false, c.call?.peerCamera); assertEquals(true, b.call?.peerCamera) }
    }

    @Test fun `the plain buttons of a ringing call work for the one that waits`() = server {
        val (a, b, c) = people("A", "B", "C")
        talking(a, b)
        knocking(c, b)
        b.calls.accept()   // the notification's "accept"
        eventually { assertEquals(CallPhase.ACTIVE, b.phase); assertEquals(c.userId, b.call?.peerUserId); assertEquals(CallPhase.ENDED, a.phase) }
        knocking(a, b)
        b.calls.decline()
        eventually { assertEquals(CallEnd.DECLINED, a.call?.end) }
        assertEquals(c.userId, b.call?.peerUserId); assertEquals(CallPhase.ACTIVE, b.phase)
    }

    @Test fun `turning the waiting call away leaves the running one alone`() = server {
        val (a, b, c) = people("A", "B", "C")
        talking(a, b)
        knocking(c, b)
        b.calls.declineWaiting()
        eventually { assertEquals(CallEnd.DECLINED, c.call?.end) }
        assertNull(b.knock)
        assertEquals(CallPhase.ACTIVE, b.phase); assertEquals(a.userId, b.call?.peerUserId); assertEquals(CallPhase.ACTIVE, a.phase)
        eventually { assertEquals(listOf(false to CallOutcome.DECLINED), b.callsWith(c)); assertEquals(listOf(true to CallOutcome.DECLINED), c.callsWith(b)) }
    }

    @Test fun `a waiting call the caller gives up is a missed call`() = server {
        val (a, b, c) = people("A", "B", "C")
        talking(a, b)
        knocking(c, b)
        c.calls.hangUp()
        eventually { assertNull(b.knock) }
        eventually { assertEquals(listOf(false to CallOutcome.MISSED), b.callsWith(c)) }
        assertEquals(CallPhase.ACTIVE, b.phase)
    }

    @Test fun `a waiting call nobody takes stops waiting by itself, also if the caller's giving up got lost`() = server {
        val (a, b, c) = people("A", "B", "C")
        b.calls.ringMs = 300
        talking(a, b)
        knocking(c, b)
        eventually { assertNull(b.knock) }
        eventually { assertEquals(listOf(false to CallOutcome.MISSED), b.callsWith(c)) }
        assertEquals(CallPhase.ACTIVE, b.phase)
        b.calls.acceptWaiting()   // nothing waits: nothing happens
        delay(150)
        assertEquals(CallPhase.ACTIVE, b.phase); assertEquals(a.userId, b.call?.peerUserId)
    }

    @Test fun `when the running call ends, the one that waits rings`() = server {
        val (a, b, c) = people("A", "B", "C")
        talking(a, b)
        knocking(c, b)
        a.calls.hangUp()
        eventually { assertEquals(CallPhase.RINGING_HERE, b.phase); assertEquals(c.userId, b.call?.peerUserId) }
        assertNull(b.knock)
        b.calls.accept()
        eventually { assertEquals(CallPhase.ACTIVE, b.phase); assertEquals(CallPhase.ACTIVE, c.phase) }
        eventually { assertTrue("ice:candidate:caller" in b.media.log.drop(2), "what the caller said while waiting is not lost") }
        assertEquals(listOf(false to CallOutcome.ANSWERED), b.callsWith(a))
    }

    @Test fun `one waits at a time - a second one hears busy, as does anyone while it still rings here`() = server {
        val (a, b, c, d) = people("A", "B", "C", "D")
        assertTrue(a.calls.call(b.userId, false))
        eventually { assertEquals(CallPhase.RINGING_HERE, b.phase) }
        d.calls.call(b.userId, false)
        eventually { assertEquals(CallEnd.BUSY, d.call?.end) }
        assertNull(b.knock)
        b.calls.accept()
        eventually { assertEquals(CallPhase.ACTIVE, b.phase) }
        knocking(c, b)
        d.calls.clear()
        d.calls.call(b.userId, false)
        eventually { assertEquals(CallEnd.BUSY, d.call?.end) }
        assertEquals(c.userId, b.knock?.peerUserId)
        eventually { assertEquals(listOf(false to CallOutcome.MISSED, false to CallOutcome.MISSED), b.callsWith(d)) }
    }

    @Test fun `only the one who waits can take their call back`() = server {
        val (a, b, c, d) = people("A", "B", "C", "D")
        talking(a, b)
        knocking(c, b)
        val id = b.knock!!.callId
        d.forge(b, Content.Call(UUID.randomUUID().toString(), id, CallSignal.HANGUP, reason = HangupReason.ENDED, sentAt = System.currentTimeMillis()))
        a.forge(b, Content.Call(UUID.randomUUID().toString(), id, CallSignal.HANGUP, reason = HangupReason.ENDED, sentAt = System.currentTimeMillis()))
        delay(300)
        assertEquals(c.userId, b.knock?.peerUserId)
        assertEquals(CallPhase.ACTIVE, b.phase)
    }

    @Test fun `a group's call waits on a phone that is in a call, and can be taken instead`() = server {
        val (g, all) = family("A", "B", "C"); val (a, b, c) = all
        val (x) = people("X")
        talking(x, b)
        assertTrue(a.calls.callGroup(g.id, video = false))
        eventually { assertEquals(CallPhase.RINGING_HERE, c.phase); assertEquals(g.id, b.knock?.groupId) }
        assertEquals(a.userId, b.knock?.peerUserId)
        assertEquals(CallPhase.ACTIVE, b.phase); assertNull(b.call?.groupId)
        c.calls.accept(); together(a, c)
        b.calls.acceptWaiting()
        eventually { assertEquals(CallPhase.ENDED, x.phase) }
        together(a, b, c)
        assertNull(b.knock)
        assertEquals(listOf(false to CallOutcome.MISSED), b.callLines(g), "listed as missed while it waited")
        b.calls.hangUp()
        eventually { assertEquals(listOf(false to CallOutcome.ANSWERED), b.callLines(g), "taken after all: the line says so") }
    }

    @Test fun `a group's call that waits is gone when the call is over, and the phone it waited on rings no more`() = server {
        val (g, all) = family("A", "B"); val (a, b) = all
        val (x) = people("X")
        talking(x, b)
        assertTrue(a.calls.callGroup(g.id, video = false))
        eventually { assertEquals(g.id, b.knock?.groupId) }
        a.calls.hangUp()
        eventually { assertNull(b.knock) }
        assertEquals(CallPhase.ACTIVE, b.phase)
        eventually { assertEquals(listOf(false to CallOutcome.MISSED), b.callLines(g)) }
        x.calls.hangUp()
        eventually { assertEquals(CallPhase.ENDED, b.phase) }
        delay(200)
        assertEquals(CallPhase.ENDED, b.phase, "nothing rings after it")
    }

    // ---- ringing only some of a group

    @Test fun `a group's call can ring only some - the others see it running and can join`() = server {
        val (g, all) = family("A", "B", "C"); val (a, b, c) = all
        assertTrue(a.calls.callGroup(g.id, video = false, ring = setOf(b.userId)))
        eventually { assertEquals(CallPhase.RINGING_HERE, b.phase); assertEquals(a.call?.callId, c.running(g)?.callId) }
        delay(300)
        assertNull(c.phase, "it does not ring there")
        assertEquals(emptyList(), c.callLines(g), "and is no missed call")
        b.calls.accept(); together(a, b)
        assertTrue(c.calls.joinGroup(g.id))
        together(a, b, c)
        assertTrue(c.callStates.none { it.phase == CallPhase.RINGING_HERE })
    }

    @Test fun `a call that rings some and is answered by none ends for all, the others too`() = server {
        val (g, all) = family("A", "B", "C"); val (a, b, c) = all
        a.calls.ringMs = 400
        assertTrue(a.calls.callGroup(g.id, video = false, ring = setOf(b.userId)))
        eventually { assertNotNull(c.running(g)) }
        eventually { assertEquals(CallEnd.NO_ANSWER, a.call?.end) }
        eventually { assertNull(c.running(g)); assertNull(b.running(g)) }
        assertFalse(c.calls.joinGroup(g.id))
    }

    @Test fun `ringing nobody of the group is no call`() = server {
        val (g, all) = family("A", "B"); val (a, b) = all
        val (x) = people("X")
        assertFalse(a.calls.callGroup(g.id, video = false, ring = setOf(x.userId)))
        assertFalse(a.calls.callGroup(g.id, video = false, ring = emptySet()))
        assertNull(a.phase)
        delay(200)
        assertNull(b.phase); assertNull(x.phase)
    }

    // ---- emoji and raised hands

    @Test fun `an emoji sent into a call shows on both phones`() = server {
        val (a, b) = people("A", "B")
        assertFalse(a.calls.react("👍"), "there is no call yet")
        talking(a, b)
        assertTrue(a.calls.react("👍"))
        eventually { assertEquals(listOf(a.userId to "👍"), b.reactions.map { it.userId to it.emoji }) }
        assertEquals(listOf(a.userId to "👍"), a.reactions.map { it.userId to it.emoji })
        assertEquals(b.call?.callId, b.reactions.single().callId)
        assertFalse(a.calls.react(""), "nothing is nothing to send")
        assertFalse(a.calls.react("x".repeat(40)))
    }

    @Test fun `an emoji sent into a group's call reaches everyone in it, and nobody else`() = server {
        val (g, all) = family("A", "B", "C"); val (a, b, c) = all
        assertTrue(a.calls.callGroup(g.id, video = false, ring = setOf(b.userId)))
        eventually { assertEquals(CallPhase.RINGING_HERE, b.phase) }
        b.calls.accept(); together(a, b)
        assertTrue(b.calls.react("🎉"))
        eventually { assertEquals(listOf(b.userId to "🎉"), a.reactions.map { it.userId to it.emoji }) }
        delay(200)
        assertEquals(emptyList(), c.reactions.toList())
    }

    @Test fun `a raised hand shows on the others, also on one who comes later, until it is lowered`() = server {
        val (g, all) = family("A", "B", "C"); val (a, b, c) = all
        assertTrue(a.calls.callGroup(g.id, video = false, ring = setOf(b.userId)))
        eventually { assertEquals(CallPhase.RINGING_HERE, b.phase) }
        b.calls.accept(); together(a, b)
        a.calls.setHand(true)
        eventually { assertEquals(true, b.call?.members?.single { it.userId == a.userId }?.hand) }
        assertEquals(true, a.call?.hand); assertEquals(false, b.call?.hand)
        assertTrue(c.calls.joinGroup(g.id)); together(a, b, c)
        eventually { assertEquals(true, c.call?.members?.single { it.userId == a.userId }?.hand) }
        assertEquals(false, c.call?.members?.single { it.userId == b.userId }?.hand)
        a.calls.setHand(false)
        eventually { for (p in listOf(b, c)) assertEquals(false, p.call?.members?.single { it.userId == a.userId }?.hand) }
        assertEquals(false, a.call?.hand)
    }

    @Test fun `emoji and hands from someone who is not in the call change nothing`() = server {
        val (g, all) = family("A", "B", "C"); val (a, b, c) = all
        assertTrue(a.calls.callGroup(g.id, video = false, ring = setOf(b.userId)))
        eventually { assertEquals(CallPhase.RINGING_HERE, b.phase) }
        b.calls.accept(); together(a, b)
        val id = a.call!!.callId
        val now = System.currentTimeMillis()
        c.forge(a, Content.Change(UUID.randomUUID().toString(), id, Content.Change.CALL_REACTION, "😈", now, g.id))
        c.forge(a, Content.Change(UUID.randomUUID().toString(), id, Content.Change.CALL_HAND, "1", now, g.id))
        b.forge(a, Content.Change(UUID.randomUUID().toString(), UUID.randomUUID().toString(), Content.Change.CALL_REACTION, "😈", now, g.id))
        // What each of them sent before this has been dealt with by the time this is here.
        c.engine.sendText(a.userId, "after"); b.engine.sendText(a.userId, "after")
        eventually { assertEquals(1, a.texts(c).size); assertEquals(1, a.texts(b).size) }
        assertEquals(emptyList(), a.reactions.toList())
        assertTrue(a.call!!.members.none { it.hand })
        assertTrue(a.store.chat(g.chatId).none { "😈" in it.body }, "and it is nothing for the chat")
    }

    @Test fun `saying one is in the call is not being in it - emoji and hands wait for the connection`() = server {
        val (g, all) = family("A", "B", "C")
        // The one with the smaller id makes the connection: the one who only claims to come in is that one here, so
        // that the phone in the call waits for it (and is not told "I am not in it" by the claimer's honest half).
        val (c, b, a) = all.sortedBy { it.userId }
        assertTrue(a.calls.callGroup(g.id, video = false, ring = setOf(b.userId)))
        eventually { assertEquals(CallPhase.RINGING_HERE, b.phase) }
        b.calls.accept(); together(a, b)
        val id = a.call!!.callId
        val now = System.currentTimeMillis()
        // A tampered app says "I am coming in" and never connects.
        c.forge(a, Content.GroupCall(UUID.randomUUID().toString(), id, g.id, Content.GroupCall.JOIN, members = listOf(c.userId), sentAt = now, entering = true))
        eventually { assertTrue(a.call!!.members.any { it.userId == c.userId && !it.connected }, "A waits for a connection to C") }
        c.forge(a, Content.Change(UUID.randomUUID().toString(), id, Content.Change.CALL_REACTION, "😈", now, g.id))
        c.forge(a, Content.Change(UUID.randomUUID().toString(), id, Content.Change.CALL_HAND, "1", now, g.id))
        c.engine.sendText(a.userId, "after")
        eventually { assertEquals(1, a.texts(c).size) }
        assertEquals(emptyList(), a.reactions.toList())
        assertTrue(a.call!!.members.none { it.hand })
    }

    @Test fun `a flood of emoji from one person is thinned out`() = server {
        val (a, b) = people("A", "B")
        talking(a, b)
        val id = a.call!!.callId
        repeat(30) { b.forge(a, Content.Change(UUID.randomUUID().toString(), id, Content.Change.CALL_REACTION, "👍", System.currentTimeMillis(), null)) }
        b.engine.sendText(a.userId, "after")
        eventually { assertEquals(1, a.texts(b).size) }
        assertTrue(a.reactions.size in 1..12, "30 were sent, ${a.reactions.size} are shown")
        // One's own are held to the same: a second one right after the first is not sent.
        assertTrue(b.calls.react("🎉")); assertFalse(b.calls.react("🎉"))
    }

    @Test fun `an emoji that cannot be sent is not shown as sent`() = server {
        val (a, b) = people("A", "B")
        talking(a, b)
        a.connection.stop()
        assertFalse(a.calls.react("👍"))
        assertEquals(emptyList(), a.reactions.toList())
    }

    @Test fun `a hand lowered while the connection is away is lowered for the others when it is back`() = server {
        val (g, all) = family("A", "B", "C"); val (a, b, _) = all
        assertTrue(a.calls.callGroup(g.id, video = false, ring = setOf(b.userId)))
        eventually { assertEquals(CallPhase.RINGING_HERE, b.phase) }
        b.calls.accept(); together(a, b)
        fun seenByB() = b.call?.members?.single { it.userId == a.userId }?.hand
        a.calls.setHand(true)
        eventually { assertEquals(true, seenByB()) }
        a.connection.stop()
        a.calls.setHand(false)
        assertEquals(false, a.call?.hand)
        assertEquals(true, seenByB(), "nothing can have reached B")
        a.connection.start(); a.connected()
        eventually { assertEquals(false, seenByB()) }
        // … and the other way round.
        a.connection.stop()
        a.calls.setHand(true)
        a.connection.start(); a.connected()
        eventually { assertEquals(true, seenByB()) }
    }

    @Test fun `someone who dropped out with a hand up comes back with it down`() = server {
        val (g, all) = family("A", "B", "C"); val (a, b, c) = all
        assertTrue(a.calls.callGroup(g.id, video = false))
        eventually { assertEquals(CallPhase.RINGING_HERE, b.phase); assertEquals(CallPhase.RINGING_HERE, c.phase) }
        b.calls.accept(); c.calls.accept(); together(a, b, c)
        c.calls.setHand(true)
        eventually { for (p in listOf(a, b)) assertEquals(true, p.call?.members?.single { it.userId == c.userId }?.hand) }
        // C is gone and nobody hears of it.
        c.connection.stop()
        c.calls.hangUp()
        eventually { assertEquals(CallPhase.ENDED, c.phase) }
        c.connection.start(); c.connected()
        for (p in all) p.calls.connectMs = 60_000
        assertTrue(c.calls.joinGroup(g.id)); together(a, b, c)
        assertEquals(false, c.call?.hand)
        eventually { for (p in listOf(a, b)) assertEquals(false, p.call?.members?.single { it.userId == c.userId }?.hand) }
    }
}
