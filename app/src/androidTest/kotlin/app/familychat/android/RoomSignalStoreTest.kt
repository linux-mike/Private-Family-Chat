package app.familychat.android

import app.familychat.android.data.AccountStore
import app.familychat.android.data.RoomSignalStore
import app.familychat.core.crypto.CryptoEngine
import app.familychat.core.crypto.Decrypted
import app.familychat.core.crypto.InMemorySignalStore
import app.familychat.core.crypto.KeyMaterial
import app.familychat.core.crypto.PeerAddress
import app.familychat.protocol.Content
import app.familychat.protocol.DeviceKeys
import app.familychat.protocol.EnvelopeType
import app.familychat.protocol.PreKeyBundleDto
import app.familychat.protocol.b64
import app.familychat.protocol.unb64
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.signal.libsignal.protocol.IdentityKeyPair
import org.signal.libsignal.protocol.InvalidKeyIdException
import org.signal.libsignal.protocol.ReusedBaseKeyException
import org.signal.libsignal.protocol.SignalProtocolAddress
import org.signal.libsignal.protocol.ecc.ECKeyPair
import org.signal.libsignal.protocol.state.IdentityKeyStore
import org.signal.libsignal.protocol.state.SignalProtocolStore
import org.junit.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RoomSignalStoreTest {
    private val t = TestDb()
    private var db = t.open()

    @After
    fun tearDown() {
        db.close()
        t.delete()
    }

    /** Same shape as core's TestPeer: a store, the public keys "uploaded", and an engine. */
    private class Peer(val address: PeerAddress, val store: SignalProtocolStore, oneTimeCount: Int = 5) {
        val keys: DeviceKeys = KeyMaterial.generateInitial(store, oneTimeCount)
        var engine = CryptoEngine(store, address)
        private var handedOut = 0

        fun bundle(withOneTime: Boolean = true): PreKeyBundleDto {
            val i = handedOut
            val oneTime = withOneTime && i < keys.oneTimePreKeys.size
            if (oneTime) handedOut++
            return PreKeyBundleDto(
                userId = address.userId,
                deviceId = address.deviceId,
                registrationId = keys.registrationId,
                identityKey = keys.identityKey,
                signedPreKey = keys.signedPreKey,
                kyberPreKey = if (oneTime) keys.oneTimeKyberPreKeys[i] else keys.lastResortKyberPreKey,
                oneTimePreKey = if (oneTime) keys.oneTimePreKeys[i] else null,
            )
        }
    }

    private fun text(id: String): Content = Content.Text(id, "body of $id", sentAt = 1_700_000_000_000)
    private fun Decrypted.ok(): Decrypted.Ok = this as? Decrypted.Ok ?: throw AssertionError("expected Ok but was $this")

    private fun roomAlice(): Pair<Peer, RoomSignalStore> {
        val store = RoomSignalStore.createPending(db)
        return Peer(PeerAddress("alice-id", 1), store) to store
    }

    private fun memoryPeer(id: String) = Peer(PeerAddress(id, 1), InMemorySignalStore.create())

    private fun saveAccountFor(store: RoomSignalStore) = runBlocking {
        AccountStore(db).save(
            account().copy(identityKeyPair = store.identityKeyPair.serialize(), registrationId = store.localRegistrationId),
        )
    }

    private fun exchange(a: Peer, b: Peer, prefix: String, count: Int = 20) {
        for (i in 1..count) {
            val (t1, c1) = a.engine.encrypt(b.address, text("$prefix-a$i"))
            assertEquals(EnvelopeType.WHISPER, t1)
            assertEquals(text("$prefix-a$i"), b.engine.decrypt(a.address, t1, c1).ok().content)
            val (t2, c2) = b.engine.encrypt(a.address, text("$prefix-b$i"))
            assertEquals(EnvelopeType.WHISPER, t2)
            assertEquals(text("$prefix-b$i"), a.engine.decrypt(b.address, t2, c2).ok().content)
        }
    }

    @Test
    fun aliceOnRoomTalksToBobAndSurvivesAReopen() {
        val (alice, aliceStore) = roomAlice()
        val bob = memoryPeer("bob-id")
        saveAccountFor(aliceStore)

        assertFalse(alice.engine.hasSession(bob.address))
        assertFalse(alice.engine.startSession(bob.bundle()))
        assertTrue(alice.engine.hasSession(bob.address))

        val (type, ct) = alice.engine.encrypt(bob.address, text("m1"))
        assertEquals(EnvelopeType.PREKEY, type)
        val first = bob.engine.decrypt(alice.address, type, ct).ok()
        assertEquals(text("m1"), first.content)
        assertFalse(first.identityChanged)

        val (rt, rc) = bob.engine.encrypt(alice.address, text("r1"))
        assertEquals(EnvelopeType.WHISPER, rt)
        assertEquals(text("r1"), alice.engine.decrypt(bob.address, rt, rc).ok().content)

        exchange(alice, bob, "before")

        // a message Bob sends while Alice's app is not running
        val (ot, oc) = bob.engine.encrypt(alice.address, text("while-closed"))

        db.close()
        db = t.open()
        val reopened = RoomSignalStore(db)
        assertContentEquals(aliceStore.identityKeyPair.serialize(), reopened.identityKeyPair.serialize())
        assertEquals(aliceStore.localRegistrationId, reopened.localRegistrationId)
        alice.engine = CryptoEngine(reopened, alice.address)

        assertTrue(alice.engine.hasSession(bob.address))
        assertEquals(text("while-closed"), alice.engine.decrypt(bob.address, ot, oc).ok().content)
        exchange(alice, bob, "after")
    }

    @Test
    fun bobCanStartASessionWithAliceOnRoom_andPrekeysFollowTheKyberRule() {
        val (alice, _) = roomAlice()
        val bob = memoryPeer("bob-id")
        val carol = memoryPeer("carol-id")
        val dave = memoryPeer("dave-id")

        // one-time prekeys: EC id 1 and Kyber id 2
        val bundle = alice.bundle()
        assertEquals(1, bundle.oneTimePreKey!!.id)
        assertEquals(2, bundle.kyberPreKey.id)
        assertTrue(alice.store.containsPreKey(1))
        assertTrue(alice.store.containsKyberPreKey(2))

        bob.engine.startSession(bundle)
        val (type, ct) = bob.engine.encrypt(alice.address, text("from-bob"))
        assertEquals(EnvelopeType.PREKEY, type)
        assertEquals(text("from-bob"), alice.engine.decrypt(bob.address, type, ct).ok().content)

        assertFalse(alice.store.containsPreKey(1), "one-time EC prekey must be gone after use")
        assertFalse(alice.store.containsKyberPreKey(2), "one-time Kyber prekey must be gone after use")
        assertFailsWith<InvalidKeyIdException> { alice.store.loadKyberPreKey(2) }
        assertTrue(alice.store.containsKyberPreKey(KeyMaterial.LAST_RESORT_KYBER_PRE_KEY_ID))

        // last-resort bundles: usable by several people, and the key stays
        val lastResort = alice.bundle(withOneTime = false)
        assertEquals(KeyMaterial.LAST_RESORT_KYBER_PRE_KEY_ID, lastResort.kyberPreKey.id)
        carol.engine.startSession(lastResort)
        dave.engine.startSession(alice.bundle(withOneTime = false))
        val (t1, c1) = carol.engine.encrypt(alice.address, text("from-carol"))
        val (t2, c2) = dave.engine.encrypt(alice.address, text("from-dave"))
        assertEquals(text("from-carol"), alice.engine.decrypt(carol.address, t1, c1).ok().content)
        assertEquals(text("from-dave"), alice.engine.decrypt(dave.address, t2, c2).ok().content)
        assertTrue(alice.store.containsKyberPreKey(KeyMaterial.LAST_RESORT_KYBER_PRE_KEY_ID), "last-resort Kyber prekey must be kept")
        alice.store.loadKyberPreKey(KeyMaterial.LAST_RESORT_KYBER_PRE_KEY_ID)

        // replies work
        val (rt, rc) = alice.engine.encrypt(carol.address, text("to-carol"))
        assertEquals(text("to-carol"), carol.engine.decrypt(alice.address, rt, rc).ok().content)

        // a replayed first message is rejected, and nothing breaks
        assertIs<Decrypted.Failed>(alice.engine.decrypt(carol.address, t1, c1))
        val (t3, c3) = carol.engine.encrypt(alice.address, text("carol-2"))
        assertEquals(text("carol-2"), alice.engine.decrypt(carol.address, t3, c3).ok().content)
    }

    @Test
    fun markKyberPreKeyUsed_deletesOneTimeKeys_keepsLastResort_andRejectsAReusedBaseKey() {
        val (alice, store) = roomAlice()
        val base = ECKeyPair.generate().publicKey
        val other = ECKeyPair.generate().publicKey

        store.markKyberPreKeyUsed(3, KeyMaterial.SIGNED_PRE_KEY_ID, base)
        assertFalse(store.containsKyberPreKey(3))
        assertEquals(alice.keys.oneTimeKyberPreKeys.size, store.loadKyberPreKeys().size) // last resort + the remaining one-time keys

        store.markKyberPreKeyUsed(1, KeyMaterial.SIGNED_PRE_KEY_ID, base)
        assertTrue(store.containsKyberPreKey(1))
        store.markKyberPreKeyUsed(1, KeyMaterial.SIGNED_PRE_KEY_ID, other)
        assertFailsWith<ReusedBaseKeyException> { store.markKyberPreKeyUsed(1, KeyMaterial.SIGNED_PRE_KEY_ID, base) }
        // the same base key with a different signed prekey is a different pairing
        store.markKyberPreKeyUsed(1, 2, base)
        assertTrue(store.containsKyberPreKey(1))

        // survives a reopen
        saveAccountFor(store)
        db.close()
        db = t.open()
        val reopened = RoomSignalStore(db)
        assertFailsWith<ReusedBaseKeyException> { reopened.markKyberPreKeyUsed(1, KeyMaterial.SIGNED_PRE_KEY_ID, other) }
    }

    @Test
    fun pendingIdentityFlow_generateThenSaveAccount_thenANewStoreHasTheSameIdentity() {
        // a store without an account and without a pending identity has no identity
        assertFailsWith<IllegalStateException> { RoomSignalStore(db).identityKeyPair }
        assertFailsWith<IllegalStateException> { RoomSignalStore(db).localRegistrationId }

        val pending = RoomSignalStore.createPending(db)
        val keys = KeyMaterial.generateInitial(pending) // 100 one-time prekeys, as in registration
        assertEquals(pending.identityKeyPair.publicKey.serialize().b64(), keys.identityKey)
        assertEquals(pending.localRegistrationId, keys.registrationId)

        saveAccountFor(pending)

        val store = RoomSignalStore(db)
        assertEquals(keys.identityKey, store.identityKeyPair.publicKey.serialize().b64())
        assertContentEquals(pending.identityKeyPair.serialize(), store.identityKeyPair.serialize())
        assertEquals(keys.registrationId, store.localRegistrationId)

        // the generated prekeys were persisted and belong to that identity
        assertTrue(store.containsPreKey(1))
        assertTrue(store.containsPreKey(100))
        assertFalse(store.containsPreKey(101))
        assertTrue(store.containsKyberPreKey(1))
        assertTrue(store.containsKyberPreKey(101))
        assertEquals(101, store.loadKyberPreKeys().size)
        val signed = store.loadSignedPreKey(KeyMaterial.SIGNED_PRE_KEY_ID)
        assertEquals(1, store.loadSignedPreKeys().size)
        assertTrue(store.identityKeyPair.publicKey.publicKey.verifySignature(signed.keyPair.publicKey.serialize(), signed.signature))
        assertContentEquals(keys.signedPreKey.publicKey.unb64(), signed.keyPair.publicKey.serialize())

        // the pending instance keeps working with the same identity
        assertContentEquals(store.identityKeyPair.serialize(), pending.identityKeyPair.serialize())

        // and once an account exists a second pending identity is refused
        assertFailsWith<IllegalStateException> { RoomSignalStore.createPending(db) }
    }

    @Test
    fun createPending_discardsKeysOfAnAbandonedAttempt() {
        val first = RoomSignalStore.createPending(db)
        KeyMaterial.generateInitial(first, oneTimeCount = 5)
        first.saveIdentity(SignalProtocolAddress("bob-id", 1), IdentityKeyPair.generate().publicKey)

        val second = RoomSignalStore.createPending(db)
        assertFalse(second.identityKeyPair.serialize().contentEquals(first.identityKeyPair.serialize()))
        assertFalse(second.containsPreKey(1))
        assertFalse(second.containsKyberPreKey(1))
        assertFalse(second.containsSignedPreKey(1))
        assertNull(second.getIdentity(SignalProtocolAddress("bob-id", 1)))
    }

    @Test
    fun identities_trustOnFirstUse_andReportAChange() {
        val (_, store) = roomAlice()
        val bob = SignalProtocolAddress("bob-id", 1)
        val k1 = IdentityKeyPair.generate().publicKey
        val k2 = IdentityKeyPair.generate().publicKey

        assertNull(store.getIdentity(bob))
        assertTrue(store.isTrustedIdentity(bob, k1, IdentityKeyStore.Direction.SENDING))
        assertEquals(IdentityKeyStore.IdentityChange.NEW_OR_UNCHANGED, store.saveIdentity(bob, k1))
        assertEquals(k1, store.getIdentity(bob))
        assertEquals(IdentityKeyStore.IdentityChange.NEW_OR_UNCHANGED, store.saveIdentity(bob, k1))
        assertEquals(IdentityKeyStore.IdentityChange.REPLACED_EXISTING, store.saveIdentity(bob, k2))
        assertEquals(k2, store.getIdentity(bob))
        assertTrue(store.isTrustedIdentity(bob, k1, IdentityKeyStore.Direction.RECEIVING))
        // another device of the same user is a separate entry
        assertNull(store.getIdentity(SignalProtocolAddress("bob-id", 2)))
    }

    @Test
    fun identityChangeIsReportedWhenAContactReinstalls() {
        val (alice, _) = roomAlice()
        val bob = memoryPeer("bob-id")
        alice.engine.startSession(bob.bundle())
        val reinstalledBob = memoryPeer("bob-id")
        assertTrue(alice.engine.startSession(reinstalledBob.bundle()))
        val (type, ct) = alice.engine.encrypt(reinstalledBob.address, text("again"))
        assertEquals(text("again"), reinstalledBob.engine.decrypt(alice.address, type, ct).ok().content)
    }

    @Test
    fun sessionsAndPrekeys_basicStoreContract() {
        val (alice, store) = roomAlice()
        val bob = memoryPeer("bob-id")
        val bobAddr = SignalProtocolAddress("bob-id", 1)
        assertNull(store.loadSession(bobAddr))
        assertFalse(store.containsSession(bobAddr))
        alice.engine.startSession(bob.bundle())
        assertTrue(store.containsSession(bobAddr))
        val record = store.loadSession(bobAddr)!!
        assertEquals(1, store.loadExistingSessions(listOf(bobAddr)).size)
        assertFailsWith<org.signal.libsignal.protocol.NoSessionException> {
            store.loadExistingSessions(listOf(bobAddr, SignalProtocolAddress("nobody", 1)))
        }

        store.storeSession(SignalProtocolAddress("bob-id", 2), record)
        store.storeSession(SignalProtocolAddress("bob-id", 3), record)
        store.storeSession(SignalProtocolAddress("carol-id", 2), record)
        assertEquals(listOf(2, 3), store.getSubDeviceSessions("bob-id").sorted())
        store.deleteSession(SignalProtocolAddress("bob-id", 3))
        assertEquals(listOf(2), store.getSubDeviceSessions("bob-id"))
        store.deleteAllSessions("bob-id")
        assertFalse(store.containsSession(bobAddr))
        assertTrue(store.containsSession(SignalProtocolAddress("carol-id", 2)))

        assertFailsWith<InvalidKeyIdException> { store.loadPreKey(999) }
        assertFailsWith<InvalidKeyIdException> { store.loadSignedPreKey(999) }
        assertFailsWith<InvalidKeyIdException> { store.loadKyberPreKey(999) }
        store.removePreKey(2)
        assertFalse(store.containsPreKey(2))
        store.removeSignedPreKey(1)
        assertFalse(store.containsSignedPreKey(1))
        assertNull(store.loadSenderKey(bobAddr, java.util.UUID.randomUUID()))
    }
}
