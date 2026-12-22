package app.familychat.e2e

import app.familychat.core.media.Waveform
import app.familychat.core.msg.ChatMessage
import app.familychat.core.msg.MsgKind
import app.familychat.core.msg.MsgStatus
import app.familychat.core.msg.OutgoingAttachment
import app.familychat.core.msg.TransferState
import app.familychat.core.msg.played
import app.familychat.core.msg.playedAt
import app.familychat.core.net.ConnState
import app.familychat.protocol.AttachmentKind
import app.familychat.protocol.Content
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Voice messages: the shape of the sound travels with them, and the sender learns when they were listened to. */
class VoiceEndToEndTest {
    private fun server(block: suspend TestServer.() -> Unit) = runBlocking { TestServer(50_000_000).use { it.block() } }
    private suspend fun TestClient.connected() = eventually { assertEquals(ConnState.CONNECTED, connection.state.value) }
    private fun TestClient.file(bytes: ByteArray): File = File(outbox, "v-${Random.nextInt(1_000_000)}.m4a").apply { writeBytes(bytes) }
    private val wave = Waveform.encode(Waveform.fromPeaks(IntArray(400) { (it % 50) * 500 }))
    private val voice = OutgoingAttachment(AttachmentKind.VOICE, "audio/mp4", null, null, null, 7000, waveform = wave)
    private suspend fun TestClient.heard(chatId: String): ChatMessage = assertNotNull(store.chat(chatId).lastOrNull { !it.outgoing && it.attachment != null })
    /** How often this phone has taken note of a change to the message — the step before telling anyone. */
    private fun TestClient.noted(id: String) = events.count { it is app.familychat.core.msg.EngineEvent.MessageChanged && it.messageId == id }

    @Test fun `a voice message arrives with the shape of its sound`() = server {
        val a = client("A"); val b = client("B")
        a.connected(); b.connected()
        val sent = a.engine.sendAttachment(b.userId, a.file(Random.nextBytes(20_000)), voice)
        assertEquals(wave, sent.attachment!!.waveform)
        eventually { assertEquals(TransferState.DONE, b.heard(a.userId).attachment!!.transfer) }
        assertEquals(wave, b.heard(a.userId).attachment!!.waveform)
        // A photo has none, whatever its sender says.
        a.engine.sendAttachment(b.userId, a.file(Random.nextBytes(2_000)), OutgoingAttachment(AttachmentKind.IMAGE, "image/jpeg", null, waveform = wave))
        eventually { assertEquals(AttachmentKind.IMAGE, b.heard(a.userId).attachment!!.kind) }
        assertNull(b.heard(a.userId).attachment!!.waveform)
    }

    @Test fun `listening to a voice message tells its sender, once`() = server {
        val a = client("A"); val b = client("B")
        a.connected(); b.connected()
        val sent = a.engine.sendAttachment(b.userId, a.file(Random.nextBytes(20_000)), voice)
        eventually { assertEquals(TransferState.DONE, b.heard(a.userId).attachment!!.transfer) }
        assertFalse(b.heard(a.userId).played(b.userId)); assertFalse(a.store.message(b.userId, true, sent.id)!!.played(b.userId))
        b.engine.markPlayed(a.userId, sent.id)
        assertTrue(b.heard(a.userId).played(b.userId), "at once on the phone that played it")
        eventually { assertTrue(a.store.message(b.userId, true, sent.id)!!.played(b.userId)) }
        // Both know when: the moment it was played, not the moment the news arrived.
        val at = assertNotNull(b.heard(a.userId).playedAt(b.userId))
        assertTrue(System.currentTimeMillis() - at in 0..60_000, "played at $at")
        assertEquals(at, a.store.message(b.userId, true, sent.id)!!.playedAt(b.userId))
        // Playing it again says nothing new.
        assertEquals(1, b.noted(sent.id))
        b.engine.markPlayed(a.userId, sent.id); b.engine.markPlayed(a.userId, sent.id)
        delay(300)
        assertEquals(1, b.noted(sent.id))
        // One's own message, or one that is not there: nothing happens.
        a.engine.markPlayed(b.userId, sent.id); a.engine.markPlayed(b.userId, "no-such-message")
        delay(200)
        assertFalse(a.store.message(b.userId, true, sent.id)!!.played(a.userId))
    }

    @Test fun `in a group only the sender learns who has listened`() = server {
        val a = client("A"); val b = client("B"); val c = client("C")
        a.connected(); b.connected(); c.connected()
        val g = a.engine.createGroup("Family", listOf(b.userId, c.userId))
        eventually { assertNotNull(b.groups.group(g.id)); assertNotNull(c.groups.group(g.id)) }
        val sent = a.engine.sendAttachment(g.chatId, a.file(Random.nextBytes(20_000)), voice)
        eventually { assertEquals(TransferState.DONE, b.heard(g.chatId).attachment!!.transfer); assertEquals(TransferState.DONE, c.heard(g.chatId).attachment!!.transfer) }
        b.engine.markPlayed(g.chatId, sent.id)
        eventually { assertTrue(a.store.message(g.chatId, true, sent.id)!!.played(b.userId)) }
        assertFalse(a.store.message(g.chatId, true, sent.id)!!.played(c.userId))
        delay(400)
        assertFalse(c.heard(g.chatId).played(b.userId), "C is not told what B listened to")
        assertTrue(c.heard(g.chatId).answers.isEmpty(), "C has nothing about it at all: ${c.heard(g.chatId).answers}")
        assertEquals(0, c.noted(sent.id))
        // Telling A is not a message in the chat between B and A, on either phone.
        assertTrue(b.store.chat(a.userId).isEmpty()); assertTrue(a.store.chat(b.userId).isEmpty())
        c.engine.markPlayed(g.chatId, sent.id)
        eventually { assertTrue(a.store.message(g.chatId, true, sent.id)!!.played(c.userId)) }
    }

    @Test fun `a claim to have played something that cannot be played is left aside`() = server {
        val a = client("A"); val b = client("B")
        a.connected(); b.connected()
        val photo = a.engine.sendAttachment(b.userId, a.file(Random.nextBytes(2_000)), OutgoingAttachment(AttachmentKind.IMAGE, "image/jpeg", null))
        val text = a.engine.sendText(b.userId, "hello")
        val theirs = b.engine.sendAttachment(a.userId, b.file(Random.nextBytes(20_000)), voice)
        eventually { assertEquals(MsgStatus.DELIVERED, a.store.message(b.userId, true, text.id)!!.status); assertNotNull(a.store.message(b.userId, false, theirs.id)) }
        // A changed app says so anyway: about a photo, about words, and about its own voice message.
        for (id in listOf(photo.id, text.id, theirs.id)) b.engine.sendChange(a.userId, id, Content.Change.PLAYED, "")
        val last = b.engine.sendText(a.userId, "after")
        eventually { assertNotNull(a.store.message(b.userId, false, last.id)) }
        // Nothing was written down for any of them (not only: nothing counts).
        for (m in a.store.chat(b.userId)) assertTrue(m.answers.isEmpty(), "${m.id}: ${m.answers}")
    }

    @Test fun `someone who is blocked does not learn that their voice message was listened to`() = server {
        val a = client("A"); val b = client("B")
        a.connected(); b.connected()
        val sent = a.engine.sendAttachment(b.userId, a.file(Random.nextBytes(20_000)), voice)
        eventually { assertEquals(TransferState.DONE, b.heard(a.userId).attachment!!.transfer) }
        b.engine.setBlocked(setOf(a.userId))
        b.engine.markPlayed(a.userId, sent.id)
        assertTrue(b.heard(a.userId).played(b.userId), "B's own phone remembers it")
        // Something that does reach A afterwards shows that the news would have arrived by now.
        b.engine.setBlocked(emptySet())
        val later = b.engine.sendText(a.userId, "hello again")
        eventually { assertNotNull(a.store.message(b.userId, false, later.id)) }
        delay(300)
        assertFalse(a.store.message(b.userId, true, sent.id)!!.played(b.userId))
    }
}
