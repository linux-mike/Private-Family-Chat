package app.familychat.core.crypto

import app.familychat.protocol.EnvelopeType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class InMemorySignalStoreTest {

    @Test
    fun `create gives every store its own identity`() {
        val s1 = InMemorySignalStore.create()
        val s2 = InMemorySignalStore.create()
        assertNotEquals(s1.identityKeyPair.publicKey, s2.identityKeyPair.publicKey)
        assertTrue(s1.localRegistrationId in 1..16380)
    }

    @Test
    fun `snapshot round trip keeps identity and registration id`() {
        val store = InMemorySignalStore.create()
        val restored = InMemorySignalStore.fromSnapshot(store.toSnapshot())

        assertEquals(store.identityKeyPair.publicKey, restored.identityKeyPair.publicKey)
        assertEquals(store.localRegistrationId, restored.localRegistrationId)
    }

    @Test
    fun `snapshot round trip is lossless`() {
        val a = alice()
        val b = bob()
        a.engine.startSession(b.bundle())
        val (type, ct) = a.engine.encrypt(b.address, text("m1"))
        b.engine.decrypt(a.address, type, ct).ok()

        val snapshot = b.store.toSnapshot()

        assertEquals(snapshot, InMemorySignalStore.fromSnapshot(snapshot).toSnapshot())
    }

    @Test
    fun `a message encrypted before the snapshot decrypts after restore`() {
        val a = alice()
        val b = bob()
        a.engine.startSession(b.bundle())
        val (t1, c1) = a.engine.encrypt(b.address, text("m1"))
        b.engine.decrypt(a.address, t1, c1).ok()
        val (t2, c2) = a.engine.encrypt(b.address, text("m2"))

        val restoredBob = CryptoEngine(InMemorySignalStore.fromSnapshot(b.store.toSnapshot()), b.address)

        assertTrue(restoredBob.hasSession(a.address))
        assertEquals(text("m2"), restoredBob.decrypt(a.address, t2, c2).ok().content)
        val (rt, rc) = restoredBob.encrypt(a.address, text("r1"))
        assertEquals(EnvelopeType.WHISPER, rt)
        assertEquals(text("r1"), a.engine.decrypt(b.address, rt, rc).ok().content)
    }

    @Test
    fun `unused prekeys survive a restore so a first message still decrypts`() {
        val a = alice()
        val b = bob()
        a.engine.startSession(b.bundle())
        val (type, ct) = a.engine.encrypt(b.address, text("m1"))

        val restoredBob = CryptoEngine(InMemorySignalStore.fromSnapshot(b.store.toSnapshot()), b.address)

        assertEquals(text("m1"), restoredBob.decrypt(a.address, type, ct).ok().content)
    }

    @Test
    fun `a restored store still remembers the peer identity so a key change is reported`() {
        val a = alice()
        val b = bob()
        a.engine.startSession(b.bundle())
        val (type, ct) = a.engine.encrypt(b.address, text("m1"))
        b.engine.decrypt(a.address, type, ct).ok()
        val restoredAlice = CryptoEngine(InMemorySignalStore.fromSnapshot(a.store.toSnapshot()), a.address)

        assertTrue(restoredAlice.startSession(TestPeer(b.address).bundle()))
    }

    @Test
    fun `replay protection for last-resort prekeys survives a restore`() {
        val a = alice()
        val b = bob()
        a.engine.startSession(b.bundle(withOneTime = false))
        val (type, ct) = a.engine.encrypt(b.address, text("m1"))
        b.engine.decrypt(a.address, type, ct).ok()
        val restored = InMemorySignalStore.fromSnapshot(b.store.toSnapshot())
        restored.deleteAllSessions(a.address.userId) // worst case: session gone, replay must still not be accepted

        assertIs<Decrypted.Failed>(CryptoEngine(restored, b.address).decrypt(a.address, type, ct))
    }

    @Test
    fun `a used one-time prekey is consumed and a used last-resort kyber prekey is kept`() {
        val a = alice()
        val b = bob()
        val bundle = b.bundle()
        a.engine.startSession(bundle)
        val (type, ct) = a.engine.encrypt(b.address, text("m1"))
        b.engine.decrypt(a.address, type, ct).ok()

        assertFalse(b.store.containsPreKey(bundle.oneTimePreKey!!.id))
        assertFalse(b.store.containsKyberPreKey(bundle.kyberPreKey.id))
        assertTrue(b.store.containsKyberPreKey(KeyMaterial.LAST_RESORT_KYBER_PRE_KEY_ID))
        assertTrue(b.store.containsSignedPreKey(1))
    }

    @Test
    fun `a snapshot is plain strings that do not alias the live store`() {
        val a = alice()
        val b = bob()
        val before = a.store.toSnapshot()
        a.engine.startSession(b.bundle())

        assertNotEquals(before, a.store.toSnapshot())
        assertFalse(before.keys.any { it.startsWith("session:") })
    }

    @Test
    fun `concurrent use of one store from many threads keeps every session intact`() {
        val b = bob()
        val peers = (1..8).map { TestPeer(PeerAddress("peer-$it", 1)) }
        val bundles = peers.map { b.bundle(withOneTime = false) }
        val errors = java.util.concurrent.ConcurrentLinkedQueue<Throwable>()

        val threads = peers.mapIndexed { i, p ->
            Thread {
                try {
                    p.engine.startSession(bundles[i])
                    repeat(20) { n ->
                        val (type, ct) = p.engine.encrypt(b.address, text("${p.address.userId}-$n"))
                        assertEquals(text("${p.address.userId}-$n"), b.engine.decrypt(p.address, type, ct).ok().content)
                        b.store.toSnapshot()
                    }
                } catch (t: Throwable) {
                    errors += t
                }
            }
        }
        threads.forEach { it.start() }
        threads.forEach { it.join() }

        assertEquals(emptyList(), errors.toList())
        for (p in peers) assertTrue(b.engine.hasSession(p.address))
    }
}
