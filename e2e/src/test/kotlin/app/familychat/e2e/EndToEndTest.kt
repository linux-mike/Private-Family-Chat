package app.familychat.e2e

import app.familychat.core.crypto.InMemorySignalStore
import app.familychat.core.crypto.KeyMaterial
import app.familychat.core.msg.EngineEvent
import app.familychat.core.msg.MsgKind
import app.familychat.core.msg.MsgStatus
import app.familychat.core.net.ConnState
import app.familychat.protocol.ClientFrame
import app.familychat.protocol.EnvelopeType
import app.familychat.protocol.InviteKind
import app.familychat.protocol.ServerFrame
import app.familychat.protocol.unb64
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class EndToEndTest {
    private fun server(block: suspend TestServer.() -> Unit) = runBlocking { TestServer().use { it.block() } }

    private suspend fun TestClient.outgoingStatus(peer: TestClient) = store.chat(peer.userId).filter { it.outgoing && it.kind == MsgKind.TEXT }.map { it.status }
    private suspend fun TestClient.kinds(peer: TestClient) = store.chat(peer.userId).map { it.kind }
    private suspend fun TestClient.connected() = eventually { assertEquals(ConnState.CONNECTED, connection.state.value) }

    @Test fun `admin joins, invites a second person, and both see each other`() = server {
        val admin = client("Mike", InviteKind.ADMIN_SETUP)
        assertTrue(admin.account.isAdmin)
        val invite = admin.api.createInvite()
        val anna = TestClient.register(url, invite.code, "Anna").also { it.start() }
        try {
            assertEquals(setOf("Mike", "Anna"), anna.api.members().map { it.displayName }.toSet())
            assertEquals(setOf("Mike", "Anna"), admin.api.members().map { it.displayName }.toSet())
            eventually { assertTrue(admin.events.any { it is EngineEvent.MembersChanged }) }
        } finally { anna.close() }
    }

    @Test fun `message is delivered, then ticks go sent, delivered, read`() = server {
        val a = client("A"); val b = client("B")
        a.connected(); b.connected()
        val sent = a.engine.sendText(b.userId, "Olá família 👋")
        eventually { assertEquals(listOf("Olá família 👋"), b.texts(a)) }
        eventually { assertEquals(listOf(MsgStatus.DELIVERED), a.outgoingStatus(b)) }
        assertEquals(MsgStatus.RECEIVED, b.store.chat(a.userId).single().status)
        assertTrue(b.events.any { it is EngineEvent.MessageReceived && it.message.id == sent.id })
        b.engine.markRead(a.userId)
        eventually { assertEquals(listOf(MsgStatus.READ), a.outgoingStatus(b)) }
        assertEquals(MsgStatus.RECEIVED_READ, b.store.chat(a.userId).single().status)
        b.engine.sendText(a.userId, "reply")
        eventually { assertEquals(listOf("reply"), a.texts(b)) }
    }

    @Test fun `a message sent under a given id arrives under that id`() = server {
        // what a message set for a later time relies on: afterwards it can be told whether that very message went out
        val a = client("A"); val b = client("B")
        a.connected(); b.connected()
        val sent = a.engine.sendText(b.userId, "written yesterday", id = "11111111-2222-3333-4444-555555555555")
        assertEquals("11111111-2222-3333-4444-555555555555", sent.id)
        eventually { assertEquals(listOf("written yesterday"), b.texts(a)) }
        assertEquals("11111111-2222-3333-4444-555555555555", b.store.chat(a.userId).single().id)
        eventually { assertEquals(listOf(MsgStatus.DELIVERED), a.outgoingStatus(b)) }
    }

    @Test fun `a preview travels with its message, and one for an address that is not in the words is dropped`() = server {
        val a = client("A"); val b = client("B")
        a.connected(); b.connected()
        val cake = app.familychat.protocol.LinkPreview("https://example.org/cake", "Plum cake", "Grandma's recipe.", "Recipes")
        a.engine.sendText(b.userId, "Look: https://example.org/cake", preview = cake)
        a.engine.sendText(b.userId, "nothing to see", preview = cake)
        eventually { assertEquals(listOf("Look: https://example.org/cake", "nothing to see"), b.texts(a)) }
        assertEquals(listOf(cake, null), b.store.chat(a.userId).map { it.preview })
        assertEquals(listOf(cake, null), a.store.chat(b.userId).map { it.preview })
    }

    @Test fun `the server never sees the plaintext`() = server {
        val a = client("A"); val b = client("B")
        a.connected(); b.connected(); b.engine.stop()
        a.engine.sendText(b.userId, "top secret plaintext")
        eventually { assertEquals(listOf(MsgStatus.SENT), a.outgoingStatus(b)) }
        val stored = deps.envelopes.pending(UUID.fromString(b.userId), 1).single()
        assertFalse(String(stored.ciphertext.unb64(), Charsets.ISO_8859_1).contains("top secret"))
    }

    @Test fun `offline recipient gets the message once when they come back`() = server {
        val a = client("A"); val b = client("B")
        a.connected(); b.connected()
        b.connection.stop()
        a.engine.sendText(b.userId, "while you were out")
        eventually { assertEquals(listOf(MsgStatus.SENT), a.outgoingStatus(b)) }
        delay(200)
        assertEquals(listOf(MsgStatus.SENT), a.outgoingStatus(b))
        b.connection.start()
        eventually { assertEquals(listOf("while you were out"), b.texts(a)) }
        eventually { assertEquals(listOf(MsgStatus.DELIVERED), a.outgoingStatus(b)) }
    }

    @Test fun `message typed while offline is sent after reconnect`() = server {
        val a = client("A"); val b = client("B")
        a.connected(); b.connected()
        a.connection.stop()
        a.engine.sendText(b.userId, "typed offline")
        delay(200)
        assertEquals(listOf(MsgStatus.PENDING), a.outgoingStatus(b))
        a.connection.start()
        eventually { assertEquals(listOf("typed offline"), b.texts(a)) }
        eventually { assertEquals(listOf(MsgStatus.DELIVERED), a.outgoingStatus(b)) }
    }

    @Test fun `lost ack and reconnect still yields exactly one copy`() = server {
        val a = client("A"); val b = client("B")
        a.connected(); b.connected()
        a.connection.frameFilter = { it !is ServerFrame.SendAck }
        a.engine.sendText(b.userId, "only once")
        eventually { assertEquals(listOf("only once"), b.texts(a)) }
        a.connection.frameFilter = null
        a.connection.dropForTest()
        eventually { assertTrue(a.outgoingStatus(b).single() in setOf(MsgStatus.SENT, MsgStatus.DELIVERED)) }
        eventually { assertEquals(listOf(MsgStatus.DELIVERED), a.outgoingStatus(b)) }
        delay(300)
        assertEquals(listOf("only once"), b.texts(a))
        assertEquals(1, b.store.chat(a.userId).size)
        assertEquals(1, a.store.chat(b.userId).size)
    }

    @Test fun `two hundred messages arrive in order`() = server {
        val a = client("A"); val b = client("B")
        a.connected(); b.connected()
        val bodies = (1..200).map { "msg $it" }
        bodies.forEach { a.engine.sendText(b.userId, it) }
        eventually(20_000) { assertEquals(bodies, b.texts(a)) }
        eventually(20_000) { assertTrue(a.outgoingStatus(b).all { it == MsgStatus.DELIVERED }) }
    }

    @Test fun `contact with replaced keys still gets the message and the sender sees the security code notice`() = server {
        val a = client("A"); val b = client("B")
        a.connected(); b.connected()
        a.engine.sendText(b.userId, "before"); eventually { assertEquals(listOf("before"), b.texts(a)) }
        eventually { assertEquals(listOf(MsgStatus.DELIVERED), a.outgoingStatus(b)) }

        // B "reinstalls": same account and token, brand-new keys on the phone and on the server.
        b.close()
        val newSignal = InMemorySignalStore.create()
        val newKeys = KeyMaterial.generateInitial(newSignal)
        val bId = UUID.fromString(b.userId)
        db.tx { c ->
            for (t in listOf("signed_prekeys", "kyber_prekeys", "one_time_prekeys")) {
                c.prepareStatement("DELETE FROM $t WHERE user_id = ?").use { it.setObject(1, bId); it.executeUpdate() }
            }
            c.prepareStatement("UPDATE devices SET identity_key = ?, registration_id = ? WHERE user_id = ?").use {
                it.setBytes(1, newKeys.identityKey.unb64()); it.setInt(2, newKeys.registrationId); it.setObject(3, bId); it.executeUpdate()
            }
            deps.preKeys.store(c, bId, 1, newKeys)
        }
        val b2 = TestClient(url, b.account, newSignal).also { it.start() }
        try {
            b2.connected()
            a.engine.sendText(b.userId, "after reinstall")
            eventually { assertEquals(listOf("after reinstall"), b2.texts(a)) }
            assertEquals(listOf(MsgKind.UNDECRYPTABLE, MsgKind.TEXT), b2.kinds(a))
            eventually { assertTrue(MsgKind.SECURITY_CODE_CHANGED in a.kinds(b)) }
            assertEquals(1, a.kinds(b).count { it == MsgKind.SECURITY_CODE_CHANGED })
            eventually { assertEquals(MsgStatus.DELIVERED, a.outgoingStatus(b).last()) }
            a.engine.sendText(b.userId, "and again"); b2.engine.sendText(a.userId, "works both ways")
            eventually { assertEquals(listOf("after reinstall", "and again"), b2.texts(a)) }
            eventually { assertEquals("works both ways", a.texts(b).last()) }
        } finally { b2.close() }
    }

    @Test fun `garbage envelope shows a placeholder and does not block later messages`() = server {
        val a = client("A"); val b = client("B")
        a.connected(); b.connected()
        a.engine.sendText(b.userId, "one"); eventually { assertEquals(listOf("one"), b.texts(a)) }
        assertTrue(a.connection.send(ClientFrame.Send("garbage-1", b.userId, 1, EnvelopeType.WHISPER, "AAECAwQFBgc=")))
        eventually { assertEquals(listOf(MsgKind.TEXT, MsgKind.UNDECRYPTABLE), b.kinds(a)) }
        eventually { assertTrue(deps.envelopes.pending(UUID.fromString(b.userId), 1).isEmpty()) }
        a.engine.sendText(b.userId, "two")
        eventually { assertEquals(listOf("one", "two"), b.texts(a)) }
        b.engine.sendText(a.userId, "still fine"); eventually { assertEquals(listOf("still fine"), a.texts(b)) }
    }

    @Test fun `removed member is cut off and messages to them fail visibly`() = server {
        val admin = client("Mike", InviteKind.ADMIN_SETUP); val b = client("B")
        admin.connected(); b.connected()
        admin.engine.sendText(b.userId, "hi"); eventually { assertEquals(listOf("hi"), b.texts(admin)) }
        admin.api.removeMember(b.userId)
        eventually { assertEquals(ConnState.UNAUTHORIZED, b.connection.state.value) }
        eventually { assertTrue(b.events.any { it is EngineEvent.Unauthorized }) }
        admin.engine.sendText(b.userId, "are you there?")
        eventually { assertEquals(MsgStatus.FAILED, admin.outgoingStatus(b).last()) }
    }

    @Test fun `new sender can start a session after the one-time prekeys ran out, and the phone tops them up`() = server {
        val b = client("B"); b.connected()
        val bId = UUID.fromString(b.userId)
        repeat(100) { deps.preKeys.takeBundle(bId, 1) }
        assertEquals(0, deps.preKeys.count(bId, 1).oneTime)
        val c = client("C"); c.connected()
        c.engine.sendText(b.userId, "no one-time prekey left")
        eventually { assertEquals(listOf("no one-time prekey left"), b.texts(c)) }
        b.connection.dropForTest()
        eventually { assertTrue(deps.preKeys.count(bId, 1).oneTime >= 100) }
        val d = client("D"); d.connected()
        d.engine.sendText(b.userId, "fresh prekey"); eventually { assertEquals(listOf("fresh prekey"), b.texts(d)) }
    }

    @Test fun `typing indicator reaches the other side and clears by itself`() = server {
        val a = client("A"); val b = client("B", typingTimeoutMs = 300)
        a.connected(); b.connected()
        // Typing notices are best-effort: one sent before the server has finished B's connection set-up is dropped, not stored.
        // So signal until it is seen, as a phone does while its owner keeps typing.
        eventually { a.engine.setTyping(b.userId, true); assertTrue(b.events.contains(EngineEvent.TypingChanged(a.userId, true))) }
        eventually { assertEquals(EngineEvent.TypingChanged(a.userId, false), b.events.last { it is EngineEvent.TypingChanged }) }
    }

    @Test fun `engine does its storage and encryption work off the caller's thread`() = server {
        val a = client("A"); val b = client("B")
        a.connected(); b.connected()
        val ui = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "fake-ui-thread") }
        try {
            kotlinx.coroutines.withContext(ui.asCoroutineDispatcher()) {
                a.engine.sendText(b.userId, "from the ui thread 😀")
                a.engine.markRead(b.userId)
            }
            eventually { assertEquals(listOf("from the ui thread 😀"), b.texts(a)) }
            kotlinx.coroutines.withContext(ui.asCoroutineDispatcher()) { b.engine.markRead(a.userId) }
            eventually { assertEquals(listOf(MsgStatus.READ), a.outgoingStatus(b)) }
            assertFalse((a.store.threads + b.store.threads).any { it.startsWith("fake-ui-thread") }, "store was used on the caller's thread")
        } finally { ui.shutdown() }
    }

    // A connection can die without the phone noticing for a while: the frame is "sent" but never arrives, and no reconnect follows.
    @Test fun `a send the server never answered is sent again without waiting for a reconnect`() = server {
        val a = client("A", retryIntervalMs = 150, inFlightTimeoutMs = 400); val b = client("B")
        a.connected(); b.connected()
        var lost = 0
        a.connection.sendFilter = { f -> if (f is ClientFrame.Send && lost == 0) { lost++; false } else true }
        a.engine.sendText(b.userId, "must arrive")
        eventually { assertEquals(listOf("must arrive"), b.texts(a)) }
        eventually { assertEquals(listOf(MsgStatus.DELIVERED), a.outgoingStatus(b)) }
        assertEquals(1, lost)
        delay(600)
        assertEquals(listOf("must arrive"), b.texts(a))
    }

    @Test fun `asking again and again for a resend is answered once a minute at most`() = server {
        val a = client("A"); val b = client("B")
        a.connected(); b.connected()
        // A resend goes out under a fresh id of the form "<message id>~<suffix>".
        fun resends() = db.tx { c -> c.prepareStatement("SELECT count(*) FROM envelopes WHERE from_user = ? AND client_msg_id LIKE '%~%'").use {
            it.setObject(1, UUID.fromString(a.userId)); it.executeQuery().use { rs -> rs.next(); rs.getInt(1) } } }
        // B stops listening, so A's message stays unconfirmed and stays on the server.
        b.connection.frameFilter = { it !is ServerFrame.Deliver }
        a.engine.sendText(b.userId, "unconfirmed")
        eventually { assertEquals(listOf(MsgStatus.SENT), a.outgoingStatus(b)) }
        assertEquals(0, resends())

        val peerA = app.familychat.core.crypto.PeerAddress(a.userId, 1)
        b.crypto.startSession(b.api.bundle(a.userId, 1))
        suspend fun bSends(content: app.familychat.protocol.Content) {
            val (type, ct) = b.crypto.encrypt(peerA, content)
            assertTrue(b.connection.send(ClientFrame.Send(UUID.randomUUID().toString(), a.userId, 1, type, ct)))
        }
        bSends(app.familychat.protocol.Content.Resync(1))
        eventually { assertEquals(1, resends()) }        // answered: the unconfirmed message went out again

        bSends(app.familychat.protocol.Content.Resync(2))
        bSends(app.familychat.protocol.Content.Text("marker", "after the second request", 3))
        eventually { assertEquals(listOf("after the second request"), a.texts(b)) }   // A has handled everything before it
        delay(300)
        assertEquals(1, resends(), "the second request within a minute must not trigger another resend")
    }
}
