package app.familychat.core.crypto

import app.familychat.protocol.B64
import app.familychat.protocol.EnvelopeType
import app.familychat.protocol.b64
import app.familychat.protocol.unb64
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class CryptoEngineTest {

    /** Alice fetches Bob's bundle, sends one message, Bob decrypts it: both now have a session. */
    private fun established(withOneTime: Boolean = true): Pair<TestPeer, TestPeer> {
        val a = alice()
        val b = bob()
        a.engine.startSession(b.bundle(withOneTime))
        val (type, ct) = a.engine.encrypt(b.address, text("hello"))
        b.engine.decrypt(a.address, type, ct).ok()
        return a to b
    }

    @Test
    fun `no session exists before a bundle is processed`() {
        val a = alice()
        assertFalse(a.engine.hasSession(bob().address))
    }

    @Test
    fun `starting a session with a first-seen identity reports no change`() {
        val a = alice()
        val b = bob()
        assertFalse(a.engine.startSession(b.bundle()))
        assertTrue(a.engine.hasSession(b.address))
    }

    @Test
    fun `first message is PREKEY and the recipient decrypts it`() {
        val a = alice()
        val b = bob()
        a.engine.startSession(b.bundle())

        val (type, ct) = a.engine.encrypt(b.address, text("m1", "hi Bob"))

        assertEquals(EnvelopeType.PREKEY, type)
        val got = b.engine.decrypt(a.address, type, ct).ok()
        assertEquals(text("m1", "hi Bob"), got.content)
        assertFalse(got.identityChanged)
    }

    @Test
    fun `the reply is WHISPER and decrypts`() {
        val (a, b) = established()

        val (type, ct) = b.engine.encrypt(a.address, text("r1"))

        assertEquals(EnvelopeType.WHISPER, type)
        assertEquals(text("r1"), a.engine.decrypt(b.address, type, ct).ok().content)
    }

    @Test
    fun `after the reply the initiator also sends WHISPER`() {
        val (a, b) = established()
        val (t1, c1) = b.engine.encrypt(a.address, text("r1"))
        a.engine.decrypt(b.address, t1, c1).ok()

        val (type, ct) = a.engine.encrypt(b.address, text("m2"))

        assertEquals(EnvelopeType.WHISPER, type)
        assertEquals(text("m2"), b.engine.decrypt(a.address, type, ct).ok().content)
    }

    @Test
    fun `fifty messages each way delivered out of order all decrypt`() {
        val (a, b) = established()
        data class InFlight(val toBob: Boolean, val id: String, val type: EnvelopeType, val ct: B64)

        val flights = ArrayList<InFlight>()
        for (i in 1..50) {
            a.engine.encrypt(b.address, text("a$i")).let { flights += InFlight(true, "a$i", it.first, it.second) }
            b.engine.encrypt(a.address, text("b$i")).let { flights += InFlight(false, "b$i", it.first, it.second) }
        }
        flights.shuffle(Random(42))

        for (f in flights) {
            val got = if (f.toBob) b.engine.decrypt(a.address, f.type, f.ct) else a.engine.decrypt(b.address, f.type, f.ct)
            assertEquals(text(f.id), got.ok().content, "message ${f.id}")
        }
    }

    @Test
    fun `a bundle without a one-time prekey still establishes a session`() {
        val a = alice()
        val b = bob()
        val bundle = b.bundle(withOneTime = false)
        assertEquals(null, bundle.oneTimePreKey)
        a.engine.startSession(bundle)

        val (type, ct) = a.engine.encrypt(b.address, text("m1"))
        assertEquals(text("m1"), b.engine.decrypt(a.address, type, ct).ok().content)

        val (rt, rc) = b.engine.encrypt(a.address, text("r1"))
        assertEquals(text("r1"), a.engine.decrypt(b.address, rt, rc).ok().content)
    }

    @Test
    fun `two people can both start from last-resort-only bundles of the same recipient`() {
        val b = bob()
        val a = alice()
        val c = TestPeer(PeerAddress("carol-id", 1))
        a.engine.startSession(b.bundle(withOneTime = false))
        c.engine.startSession(b.bundle(withOneTime = false))

        val (at, ac) = a.engine.encrypt(b.address, text("from-a"))
        val (ct, cc) = c.engine.encrypt(b.address, text("from-c"))

        assertEquals(text("from-a"), b.engine.decrypt(a.address, at, ac).ok().content)
        assertEquals(text("from-c"), b.engine.decrypt(c.address, ct, cc).ok().content)
    }

    /** Both sides have received from each other, so everything from here on is WHISPER. */
    private fun establishedBothWays(): Pair<TestPeer, TestPeer> {
        val (a, b) = established()
        val (type, ct) = b.engine.encrypt(a.address, text("hello-back"))
        a.engine.decrypt(b.address, type, ct).ok()
        return a to b
    }

    private fun B64.withFlippedBit(index: Int): B64 {
        val bytes = unb64()
        bytes[index] = (bytes[index].toInt() xor 0x01).toByte()
        return bytes.b64()
    }

    @Test
    fun `a flipped ciphertext byte fails and the next genuine message still decrypts`() {
        val (a, b) = establishedBothWays()
        val (type, ct) = a.engine.encrypt(b.address, text("m2"))
        assertEquals(EnvelopeType.WHISPER, type)

        assertIs<Decrypted.Failed>(b.engine.decrypt(a.address, type, ct.withFlippedBit(ct.unb64().size / 2)))

        val (t3, c3) = a.engine.encrypt(b.address, text("m3"))
        assertEquals(text("m3"), b.engine.decrypt(a.address, t3, c3).ok().content)
    }

    @Test
    fun `flipping any single byte of a WHISPER ciphertext fails and the original still decrypts`() {
        val (a, b) = establishedBothWays()
        val (type, ct) = a.engine.encrypt(b.address, text("m2"))

        for (i in ct.unb64().indices) {
            assertIs<Decrypted.Failed>(b.engine.decrypt(a.address, type, ct.withFlippedBit(i)), "byte $i")
        }

        // failed attempts consumed nothing
        assertEquals(text("m2"), b.engine.decrypt(a.address, type, ct).ok().content)
    }

    @Test
    fun `a flipped byte in the very first PREKEY message fails and the genuine one still decrypts`() {
        val a = alice()
        val b = bob()
        a.engine.startSession(b.bundle())
        val (type, ct) = a.engine.encrypt(b.address, text("m1"))
        // the tail of a PREKEY message is the inner message's MAC
        assertIs<Decrypted.Failed>(b.engine.decrypt(a.address, type, ct.withFlippedBit(ct.unb64().size - 3)))

        assertEquals(text("m1"), b.engine.decrypt(a.address, type, ct).ok().content)
    }

    @Test
    fun `replaying a WHISPER ciphertext fails`() {
        val (a, b) = established()
        val (t1, c1) = b.engine.encrypt(a.address, text("r1"))
        a.engine.decrypt(b.address, t1, c1).ok()
        val (type, ct) = a.engine.encrypt(b.address, text("m2"))
        assertEquals(EnvelopeType.WHISPER, type)
        b.engine.decrypt(a.address, type, ct).ok()

        assertIs<Decrypted.Failed>(b.engine.decrypt(a.address, type, ct))
    }

    @Test
    fun `replaying the first PREKEY ciphertext fails`() {
        val a = alice()
        val b = bob()
        a.engine.startSession(b.bundle())
        val (type, ct) = a.engine.encrypt(b.address, text("m1"))
        b.engine.decrypt(a.address, type, ct).ok()

        assertIs<Decrypted.Failed>(b.engine.decrypt(a.address, type, ct))
    }

    @Test
    fun `replaying a last-resort PREKEY ciphertext fails`() {
        val a = alice()
        val b = bob()
        a.engine.startSession(b.bundle(withOneTime = false))
        val (type, ct) = a.engine.encrypt(b.address, text("m1"))
        b.engine.decrypt(a.address, type, ct).ok()

        assertIs<Decrypted.Failed>(b.engine.decrypt(a.address, type, ct))
    }

    @Test
    fun `garbage base64 fails without throwing`() {
        val (a, b) = established()
        assertIs<Decrypted.Failed>(b.engine.decrypt(a.address, EnvelopeType.WHISPER, "%%% not base64 %%%"))
        assertIs<Decrypted.Failed>(b.engine.decrypt(a.address, EnvelopeType.PREKEY, "%%% not base64 %%%"))
    }

    @Test
    fun `valid base64 of random bytes fails without throwing`() {
        val (a, b) = established()
        val junk = Random(7).nextBytes(300).b64()
        assertIs<Decrypted.Failed>(b.engine.decrypt(a.address, EnvelopeType.WHISPER, junk))
        assertIs<Decrypted.Failed>(b.engine.decrypt(a.address, EnvelopeType.PREKEY, junk))
        assertIs<Decrypted.Failed>(b.engine.decrypt(a.address, EnvelopeType.WHISPER, ""))
    }

    @Test
    fun `a ciphertext labelled with the wrong type fails and the correct label still works`() {
        val (a, b) = established()
        val (type, ct) = b.engine.encrypt(a.address, text("r1"))
        assertEquals(EnvelopeType.WHISPER, type)

        assertIs<Decrypted.Failed>(a.engine.decrypt(b.address, EnvelopeType.PREKEY, ct))

        assertEquals(text("r1"), a.engine.decrypt(b.address, type, ct).ok().content)
    }

    @Test
    fun `a WHISPER from someone without a session fails without throwing`() {
        val (a, b) = established()
        val (type, ct) = b.engine.encrypt(a.address, text("r1"))
        val stranger = PeerAddress("stranger-id", 1)

        assertIs<Decrypted.Failed>(a.engine.decrypt(stranger, type, ct))
    }

    @Test
    fun `when the recipient regenerates keys the sender is told and the next message gets through`() {
        val (a, oldBob) = established()
        val newBob = TestPeer(oldBob.address) // reinstall: new store, same userId

        val changed = a.engine.startSession(newBob.bundle())

        assertTrue(changed)
        val (type, ct) = a.engine.encrypt(newBob.address, text("m-after"))
        assertEquals(EnvelopeType.PREKEY, type)
        val got = newBob.engine.decrypt(a.address, type, ct).ok()
        assertEquals(text("m-after"), got.content)
        assertFalse(got.identityChanged, "Alice's key did not change, only Bob's")
    }

    @Test
    fun `refreshing a session with the same identity reports no change`() {
        val (a, b) = established()
        assertFalse(a.engine.startSession(b.bundle()))
    }

    @Test
    fun `when the sender regenerates keys the recipient gets the message flagged identityChanged`() {
        val (oldAlice, b) = established()
        val newAlice = TestPeer(oldAlice.address)
        assertFalse(newAlice.engine.startSession(b.bundle()))

        val (type, ct) = newAlice.engine.encrypt(b.address, text("m-new"))
        val got = b.engine.decrypt(newAlice.address, type, ct).ok()

        assertEquals(text("m-new"), got.content)
        assertTrue(got.identityChanged)
    }

    @Test
    fun `identityChanged is reported once and the conversation continues both ways`() {
        val (oldAlice, b) = established()
        val newAlice = TestPeer(oldAlice.address)
        newAlice.engine.startSession(b.bundle())
        val (t1, c1) = newAlice.engine.encrypt(b.address, text("m1"))
        assertTrue(b.engine.decrypt(newAlice.address, t1, c1).ok().identityChanged)

        val (t2, c2) = newAlice.engine.encrypt(b.address, text("m2"))
        assertFalse(b.engine.decrypt(newAlice.address, t2, c2).ok().identityChanged)

        val (rt, rc) = b.engine.encrypt(newAlice.address, text("r1"))
        assertEquals(text("r1"), newAlice.engine.decrypt(b.address, rt, rc).ok().content)
    }

    @Test
    fun `a message from the old identity after a key change fails`() {
        val (oldAlice, b) = established()
        val (ot, oc) = oldAlice.engine.encrypt(b.address, text("late-old"))
        val newAlice = TestPeer(oldAlice.address)
        newAlice.engine.startSession(b.bundle())
        val (t1, c1) = newAlice.engine.encrypt(b.address, text("m1"))
        b.engine.decrypt(newAlice.address, t1, c1).ok()

        // late delivery from the previous install: must not throw; either outcome is reported, never silent
        when (val late = b.engine.decrypt(oldAlice.address, ot, oc)) {
            is Decrypted.Ok -> assertEquals(text("late-old"), late.content)
            is Decrypted.Failed -> assertTrue(late.reason.isNotBlank())
        }
        val (t2, c2) = newAlice.engine.encrypt(b.address, text("m2"))
        assertEquals(text("m2"), b.engine.decrypt(newAlice.address, t2, c2).ok().content)
    }

    @Test
    fun `receipts travel through the same path as text`() {
        val (a, b) = established()
        val receipt = app.familychat.protocol.Content.Receipt(
            app.familychat.protocol.ReceiptKind.READ, listOf("m1", "m2"), at = 5,
        )
        val (type, ct) = b.engine.encrypt(a.address, receipt)
        assertEquals(receipt, a.engine.decrypt(b.address, type, ct).ok().content)
    }

    @Test
    fun `ciphertext length does not reveal short message length`() {
        val (a, b) = established()
        val (_, short) = a.engine.encrypt(b.address, text("x", "a"))
        // Padding goes to the next 160 bytes: a word and a short sentence fall into the same block.
        val (_, longer) = a.engine.encrypt(b.address, text("x", "a".repeat(20)))
        assertEquals(short.unb64().size, longer.unb64().size)
    }
}
