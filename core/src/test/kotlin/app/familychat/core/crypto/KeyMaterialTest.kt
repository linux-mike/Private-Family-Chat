package app.familychat.core.crypto

import app.familychat.protocol.unb64
import org.signal.libsignal.protocol.IdentityKey
import org.signal.libsignal.protocol.ecc.ECPublicKey
import org.signal.libsignal.protocol.kem.KEMPublicKey
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class KeyMaterialTest {

    @Test
    fun `initial keys carry the store's identity and registration id`() {
        val store = InMemorySignalStore.create()
        val keys = KeyMaterial.generateInitial(store, oneTimeCount = 3)

        assertEquals(store.localRegistrationId, keys.registrationId)
        assertEquals(store.identityKeyPair.publicKey, IdentityKey(keys.identityKey.unb64()))
    }

    @Test
    fun `initial keys have the planned ids and counts`() {
        val store = InMemorySignalStore.create()
        val keys = KeyMaterial.generateInitial(store, oneTimeCount = 4)

        assertEquals(1, keys.signedPreKey.id)
        assertEquals(1, keys.lastResortKyberPreKey.id)
        assertEquals(listOf(1, 2, 3, 4), keys.oneTimePreKeys.map { it.id })
        assertEquals(listOf(2, 3, 4, 5), keys.oneTimeKyberPreKeys.map { it.id })
    }

    @Test
    fun `default is one hundred one-time keys of each kind`() {
        val keys = KeyMaterial.generateInitial(InMemorySignalStore.create())
        assertEquals(100, keys.oneTimePreKeys.size)
        assertEquals(100, keys.oneTimeKyberPreKeys.size)
    }

    @Test
    fun `signed and kyber prekeys are signed by the identity key`() {
        val store = InMemorySignalStore.create()
        val keys = KeyMaterial.generateInitial(store, oneTimeCount = 2)
        val identity = store.identityKeyPair.publicKey.publicKey

        for (k in listOf(keys.signedPreKey, keys.lastResortKyberPreKey) + keys.oneTimeKyberPreKeys) {
            assertTrue(identity.verifySignature(k.publicKey.unb64(), k.signature.unb64()), "key ${k.id}")
        }
    }

    @Test
    fun `private halves are stored and match the returned public halves`() {
        val store = InMemorySignalStore.create()
        val keys = KeyMaterial.generateInitial(store, oneTimeCount = 2)

        assertEquals(ECPublicKey(keys.signedPreKey.publicKey.unb64()), store.loadSignedPreKey(1).keyPair.publicKey)
        assertEquals(KEMPublicKey(keys.lastResortKyberPreKey.publicKey.unb64()), store.loadKyberPreKey(1).keyPair.publicKey)
        for (k in keys.oneTimePreKeys) {
            assertEquals(ECPublicKey(k.publicKey.unb64()), store.loadPreKey(k.id).keyPair.publicKey)
        }
        for (k in keys.oneTimeKyberPreKeys) {
            assertEquals(KEMPublicKey(k.publicKey.unb64()), store.loadKyberPreKey(k.id).keyPair.publicKey)
        }
    }

    @Test
    fun `replenishment creates count keys of each kind from startId and stores them`() {
        val store = InMemorySignalStore.create()
        KeyMaterial.generateInitial(store, oneTimeCount = 2)

        val more = KeyMaterial.generateReplenishment(store, startId = 10, count = 3)

        assertEquals(listOf(10, 11, 12), more.oneTimePreKeys.map { it.id })
        assertEquals(listOf(10, 11, 12), more.oneTimeKyberPreKeys.map { it.id })
        assertTrue(store.containsPreKey(12))
        assertTrue(store.containsKyberPreKey(12))
        assertFalse(store.containsPreKey(13))
    }

    @Test
    fun `replenishment refuses to overwrite the last-resort kyber prekey`() {
        val store = InMemorySignalStore.create()
        KeyMaterial.generateInitial(store, oneTimeCount = 2)
        assertFailsWith<IllegalArgumentException> { KeyMaterial.generateReplenishment(store, startId = 1, count = 3) }
    }

    @Test
    fun `a replenished prekey establishes a session`() {
        val a = alice()
        val b = bob()
        val more = KeyMaterial.generateReplenishment(b.store, startId = 50, count = 1)
        val bundle = b.bundle().copy(oneTimePreKey = more.oneTimePreKeys[0], kyberPreKey = more.oneTimeKyberPreKeys[0])

        a.engine.startSession(bundle)
        val (type, ct) = a.engine.encrypt(b.address, text("m1"))

        assertEquals(text("m1"), b.engine.decrypt(a.address, type, ct).ok().content)
    }
}
