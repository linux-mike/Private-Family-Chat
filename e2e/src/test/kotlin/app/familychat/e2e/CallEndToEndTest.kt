package app.familychat.e2e

import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import app.familychat.core.call.CallEnd
import app.familychat.core.call.CallOutcome
import app.familychat.core.call.CallPhase
import app.familychat.core.call.CallRecord
import app.familychat.core.msg.MsgKind
import app.familychat.core.net.ConnState
import app.familychat.protocol.CallSignal
import app.familychat.protocol.Content
import app.familychat.protocol.HangupReason
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CallEndToEndTest {
    private fun server(block: suspend TestServer.() -> Unit) = runBlocking { TestServer().use { it.block() } }
    private suspend fun TestClient.connected() = eventually { assertEquals(ConnState.CONNECTED, connection.state.value) }
    private suspend fun TestServer.people(vararg names: String): List<TestClient> = names.map { client(it) }.onEach { it.connected() }

    private val TestClient.call get() = calls.state.value
    private val TestClient.phase get() = call?.phase
    /** The calls kept in the chat with [peer], oldest first: (outgoing, record). */
    private suspend fun TestClient.callsWith(peer: TestClient): List<Pair<Boolean, CallRecord>> =
        store.chat(peer.userId).filter { it.kind == MsgKind.CALL }.map { it.outgoing to assertNotNull(CallRecord.parse(it.body)) }

    private suspend fun TestServer.talking(a: TestClient, b: TestClient, video: Boolean = false) {
        assertTrue(a.calls.call(b.userId, video))
        eventually { assertEquals(CallPhase.RINGING_HERE, b.phase) }
        b.calls.accept()
        eventually { assertEquals(CallPhase.ACTIVE, a.phase); assertEquals(CallPhase.ACTIVE, b.phase) }
    }

    @Test fun `a call rings, is answered, runs and ends on both phones`() = server {
        val (a, b) = people("A", "B")
        assertTrue(a.calls.call(b.userId, video = false))
        eventually { assertEquals(CallPhase.RINGING_HERE, b.phase); assertEquals(CallPhase.RINGING_THERE, a.phase) }
        assertEquals(a.userId, b.call?.peerUserId)
        assertEquals(false, b.call?.outgoing)
        assertEquals(listOf("offer"), a.media.log.toList(), "the callee's phone opens nothing before the call is accepted")
        assertEquals(emptyList(), b.media.log.toList())
        b.calls.accept()
        eventually { assertEquals(CallPhase.ACTIVE, a.phase); assertEquals(CallPhase.ACTIVE, b.phase) }
        assertEquals(a.call?.callId, b.call?.callId)
        eventually {
            assertTrue("accept:offer-sdp" in b.media.log); assertTrue("ice:candidate:caller" in b.media.log)
            assertTrue("answer:answer-sdp" in a.media.log); assertTrue("ice:candidate:callee" in a.media.log)
        }
        delay(1100)
        a.calls.hangUp()
        eventually { assertEquals(CallPhase.ENDED, a.phase); assertEquals(CallPhase.ENDED, b.phase) }
        assertEquals(CallEnd.HUNG_UP, a.call?.end); assertEquals(CallEnd.HUNG_UP, b.call?.end)
        eventually { assertTrue("close" in a.media.log); assertTrue("close" in b.media.log) }
        eventually {
            val mine = a.callsWith(b).single(); val theirs = b.callsWith(a).single()
            assertEquals(true to CallOutcome.ANSWERED, mine.first to mine.second.outcome)
            assertEquals(false to CallOutcome.ANSWERED, theirs.first to theirs.second.outcome)
            assertTrue(mine.second.seconds >= 1 && theirs.second.seconds >= 1)
            assertFalse(mine.second.video)
        }
    }

    @Test fun `a declined call ends on both phones and is kept as declined`() = server {
        val (a, b) = people("A", "B")
        a.calls.call(b.userId, video = true)
        eventually { assertEquals(CallPhase.RINGING_HERE, b.phase) }
        assertEquals(true, b.call?.video)
        b.calls.decline()
        eventually { assertEquals(CallEnd.DECLINED, a.call?.end); assertEquals(CallEnd.DECLINED, b.call?.end) }
        eventually {
            assertEquals(listOf(true to CallRecord(true, CallOutcome.DECLINED)), a.callsWith(b))
            assertEquals(listOf(false to CallRecord(true, CallOutcome.DECLINED)), b.callsWith(a))
        }
        assertTrue("close" in a.media.log)
    }

    @Test fun `a call nobody answers stops ringing and is a missed call`() = server {
        val (a, b) = people("A", "B")
        a.calls.ringMs = 500
        a.calls.call(b.userId, video = false)
        eventually { assertEquals(CallPhase.RINGING_HERE, b.phase) }
        eventually { assertEquals(CallEnd.NO_ANSWER, a.call?.end); assertEquals(CallEnd.MISSED, b.call?.end) }
        eventually {
            assertEquals(listOf(true to CallRecord(false, CallOutcome.NO_ANSWER)), a.callsWith(b))
            assertEquals(listOf(false to CallRecord(false, CallOutcome.MISSED)), b.callsWith(a))
        }
    }

    @Test fun `the caller giving up before an answer leaves a missed call`() = server {
        val (a, b) = people("A", "B")
        a.calls.call(b.userId, video = false)
        eventually { assertEquals(CallPhase.RINGING_HERE, b.phase) }
        a.calls.hangUp()
        eventually { assertEquals(CallEnd.MISSED, b.call?.end) }
        eventually {
            assertEquals(listOf(true to CallRecord(false, CallOutcome.CANCELLED)), a.callsWith(b))
            assertEquals(listOf(false to CallRecord(false, CallOutcome.MISSED)), b.callsWith(a))
        }
    }

    @Test fun `a call made while the phone was away does not ring later, it is a missed call`() = server {
        val (a, b) = people("A", "B")
        a.engine.sendText(b.userId, "hi"); eventually { assertEquals(1, b.texts(a).size) }
        b.connection.stop()
        a.calls.ringMs = 400
        a.calls.call(b.userId, video = true)
        eventually { assertEquals(CallEnd.NO_ANSWER, a.call?.end) }
        delay(1500)
        val back = System.currentTimeMillis()
        b.connection.start()
        eventually { assertEquals(listOf(false to CallRecord(true, CallOutcome.MISSED)), b.callsWith(a)) }
        delay(300)
        assertTrue(b.callStates.none { it.phase == CallPhase.RINGING_HERE }, "it must not ring: ${b.callStates.map { it.phase }}")
        val at = b.store.chat(a.userId).single { it.kind == MsgKind.CALL }.sentAt
        assertTrue(at < back - 1000, "the missed call carries the time it was made, not the time the phone came back (${back - at} ms before)")
    }

    @Test fun `a call that is still ringing when the phone comes back does ring`() = server {
        val (a, b) = people("A", "B")
        a.engine.sendText(b.userId, "hi"); eventually { assertEquals(1, b.texts(a).size) }
        b.connection.stop()
        a.calls.call(b.userId, video = false)
        delay(300)
        b.connection.start()
        eventually { assertEquals(CallPhase.RINGING_HERE, b.phase) }
        b.calls.accept()
        eventually { assertEquals(CallPhase.ACTIVE, a.phase); assertEquals(CallPhase.ACTIVE, b.phase) }
        eventually { assertTrue("ice:candidate:caller" in b.media.log, "the caller's ways to be reached waited with the call and must not be lost: ${b.media.log}") }
    }

    @Test fun `leaving the screen while a call is being set up does not leave the phone stuck in that call`() = server {
        val (a, b) = people("A", "B")
        a.calls.ringMs = 700
        a.media.offerDelayMs = 500
        coroutineScope {
            val starting = launch { a.calls.call(b.userId, video = true) }
            delay(150)
            starting.cancelAndJoin()   // the screen that started the call is gone
        }
        // The call either never happened or runs its course; what it must not do is stay "calling" for ever.
        eventually { assertTrue(a.call == null || a.call?.over == true, "still ${a.phase}") }
        eventually { assertTrue(b.call == null || b.call?.over == true, "the other phone still ${b.phase}") }
        a.calls.clear()
        assertTrue(a.calls.call(b.userId, video = false), "and the phone can call again")
    }

    @Test fun `someone calling a person who is in a call hears busy, and the call goes on`() = server {
        val (a, b, c) = people("A", "B", "C")
        talking(a, b)
        c.calls.call(b.userId, video = false)
        eventually { assertEquals(CallEnd.BUSY, c.call?.end) }
        assertEquals(CallPhase.ACTIVE, b.phase); assertEquals(a.userId, b.call?.peerUserId)
        eventually {
            assertEquals(listOf(true to CallRecord(false, CallOutcome.BUSY)), c.callsWith(b))
            assertEquals(listOf(false to CallRecord(false, CallOutcome.MISSED)), b.callsWith(c))
        }
        assertFalse(b.calls.call(c.userId, video = false), "and a phone in a call cannot start another")
    }

    @Test fun `two people calling each other at the same moment end up in one call`() = server {
        val (a, b) = people("A", "B")
        coroutineScope {
            val one = async { a.calls.call(b.userId, video = false) }
            val two = async { b.calls.call(a.userId, video = false) }
            one.await(); two.await()
        }
        eventually { assertEquals(CallPhase.ACTIVE, a.phase); assertEquals(CallPhase.ACTIVE, b.phase) }
        assertEquals(a.call?.callId, b.call?.callId)
        assertEquals(setOf(true, false), setOf(a.call?.outgoing, b.call?.outgoing))
        a.calls.hangUp()
        eventually { assertEquals(CallPhase.ENDED, b.phase) }
        eventually { assertEquals(1, a.callsWith(b).size); assertEquals(1, b.callsWith(a).size) }
    }

    @Test fun `signals from someone who is not in the call change nothing`() = server {
        val (a, b, c) = people("A", "B", "C")
        talking(a, b)
        val id = assertNotNull(b.call).callId
        c.forge(b, Content.Call(UUID.randomUUID().toString(), id, CallSignal.HANGUP, reason = HangupReason.ENDED, sentAt = System.currentTimeMillis()))
        c.forge(b, Content.Call(UUID.randomUUID().toString(), id, CallSignal.MEDIA, video = true, sentAt = System.currentTimeMillis()))
        c.forge(b, Content.Call(UUID.randomUUID().toString(), id, CallSignal.ANSWER, sdp = "evil", sentAt = System.currentTimeMillis()))
        delay(500)
        assertEquals(CallPhase.ACTIVE, b.phase); assertEquals(false, b.call?.peerCamera)
        assertTrue(b.media.log.none { "evil" in it })
        // …and nobody can answer a call that was made to someone else.
        a.calls.hangUp(); eventually { assertEquals(CallPhase.ENDED, b.phase) }
        val (d) = people("D")
        a.calls.call(d.userId, video = false)
        eventually { assertEquals(CallPhase.RINGING_HERE, d.phase) }
        c.forge(a, Content.Call(UUID.randomUUID().toString(), assertNotNull(a.call).callId, CallSignal.ANSWER, sdp = "evil", sentAt = System.currentTimeMillis()))
        delay(500)
        assertEquals(CallPhase.RINGING_THERE, a.phase)
        assertTrue(a.media.log.none { "evil" in it })
    }

    @Test fun `a call that never connects is given up on both phones`() = server {
        val (a, b) = people("A", "B")
        a.media.connects = false; b.media.connects = false
        a.calls.connectMs = 500; b.calls.connectMs = 500
        a.calls.call(b.userId, video = false)
        eventually { assertEquals(CallPhase.RINGING_HERE, b.phase) }
        b.calls.accept()
        eventually { assertEquals(CallEnd.FAILED, a.call?.end); assertEquals(CallEnd.FAILED, b.call?.end) }
        assertTrue("close" in a.media.log); assertTrue("close" in b.media.log)
        eventually { assertEquals(CallOutcome.FAILED, a.callsWith(b).single().second.outcome) }
    }

    @Test fun `a connection that breaks ends the call on both phones`() = server {
        val (a, b) = people("A", "B")
        talking(a, b)
        a.media.fail(assertNotNull(a.call).callId, b.userId)
        eventually { assertEquals(CallEnd.FAILED, a.call?.end); assertEquals(CallPhase.ENDED, b.phase) }
        eventually { assertEquals(CallOutcome.ANSWERED, a.callsWith(b).single().second.outcome) }
    }

    @Test fun `turning the camera on shows on the other phone`() = server {
        val (a, b) = people("A", "B")
        talking(a, b)
        assertEquals(false, a.call?.camera); assertEquals(false, b.call?.peerCamera)
        a.calls.setCamera(true)
        eventually { assertEquals(true, a.call?.camera); assertEquals(true, b.call?.peerCamera) }
        assertTrue("camera:true" in a.media.log)
        assertEquals(false, b.call?.camera)
    }

    @Test fun `a hang-up that got lost does not leave the other phone ringing for ever`() = server {
        val (a, b) = people("A", "B")
        b.calls.ringMs = 400
        a.calls.call(b.userId, video = false)
        eventually { assertEquals(CallPhase.RINGING_HERE, b.phase) }
        a.engine.stop()   // the caller's phone dies without a word
        eventually(20_000) { assertEquals(CallEnd.MISSED, b.call?.end) }
    }

    @Test fun `call records read back as they were written`() {
        for (r in listOf(CallRecord(true, CallOutcome.ANSWERED, 151), CallRecord(false, CallOutcome.MISSED))) assertEquals(r, CallRecord.parse(r.encode()))
        assertNull(CallRecord.parse("hello")); assertNull(CallRecord.parse("video:NOPE:1"))
    }

    @Test fun `accepting and hanging up before the connection stands is not a missed call`() = server {
        val (a, b) = people("A", "B")
        a.media.connects = false; b.media.connects = false
        assertTrue(a.calls.call(b.userId, video = false))
        eventually { assertEquals(CallPhase.RINGING_HERE, b.phase) }
        b.calls.accept()
        eventually { assertEquals(CallPhase.CONNECTING, b.phase) }
        b.calls.hangUp()
        eventually { assertEquals(CallPhase.ENDED, b.phase) }
        assertEquals(listOf(false to CallOutcome.ANSWERED), b.callsWith(a).map { it.first to it.second.outcome })
    }
}
