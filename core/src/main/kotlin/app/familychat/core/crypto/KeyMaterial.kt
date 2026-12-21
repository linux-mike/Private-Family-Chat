package app.familychat.core.crypto

import app.familychat.protocol.DeviceKeys
import app.familychat.protocol.PublicPreKey
import app.familychat.protocol.ReplenishRequest
import app.familychat.protocol.SignedPublicPreKey
import app.familychat.protocol.b64
import org.signal.libsignal.protocol.SignalProtocolAddress
import org.signal.libsignal.protocol.ecc.ECKeyPair
import org.signal.libsignal.protocol.kem.KEMKeyPair
import org.signal.libsignal.protocol.kem.KEMKeyType
import org.signal.libsignal.protocol.state.KyberPreKeyRecord
import org.signal.libsignal.protocol.state.PreKeyRecord
import org.signal.libsignal.protocol.state.SignalProtocolStore
import org.signal.libsignal.protocol.state.SignedPreKeyRecord

/** A device on the family server. Maps to a libsignal address as name = [userId], deviceId = [deviceId]. */
data class PeerAddress(val userId: String, val deviceId: Int)

internal fun PeerAddress.toSignal() = SignalProtocolAddress(userId, deviceId)

/**
 * Generates prekeys with libsignal, writes the private halves into the store and returns the
 * public halves (base64 of libsignal's `serialize()` bytes) for upload.
 *
 * The identity key pair and registration id are owned by the store (see [InMemorySignalStore.create]).
 */
object KeyMaterial {
    const val SIGNED_PRE_KEY_ID = 1

    /**
     * The Kyber prekey with this id is the last-resort key: stores must keep it after use
     * (and remember the base keys it was used with), while every other Kyber prekey is one-time
     * and must be deleted when `markKyberPreKeyUsed` is called for it.
     */
    const val LAST_RESORT_KYBER_PRE_KEY_ID = 1

    /** libsignal prekey ids are "medium" ints. */
    private const val MAX_PRE_KEY_ID = 0xFFFFFF

    /**
     * Signed prekey id 1, last-resort Kyber prekey id 1, one-time EC prekeys 1..n and one-time
     * Kyber prekeys 2..n+1. The next free id for [generateReplenishment] is `oneTimeCount + 2`.
     */
    fun generateInitial(store: SignalProtocolStore, oneTimeCount: Int = 100): DeviceKeys {
        require(oneTimeCount >= 0) { "oneTimeCount must not be negative" }
        val now = System.currentTimeMillis()

        val signedPair = ECKeyPair.generate()
        val signed = SignedPreKeyRecord(SIGNED_PRE_KEY_ID, now, signedPair, sign(store, signedPair.publicKey.serialize()))
        store.storeSignedPreKey(signed.id, signed)

        return DeviceKeys(
            registrationId = store.localRegistrationId,
            identityKey = store.identityKeyPair.publicKey.serialize().b64(),
            signedPreKey = SignedPublicPreKey(signed.id, signedPair.publicKey.serialize().b64(), signed.signature.b64()),
            lastResortKyberPreKey = newKyberPreKey(store, LAST_RESORT_KYBER_PRE_KEY_ID, now),
            oneTimePreKeys = (1..oneTimeCount).map { newPreKey(store, it) },
            oneTimeKyberPreKeys = (1..oneTimeCount).map { newKyberPreKey(store, LAST_RESORT_KYBER_PRE_KEY_ID + it, now) },
        )
    }

    /** `count` more one-time EC prekeys and `count` more one-time Kyber prekeys, both with ids startId..startId+count-1. */
    fun generateReplenishment(store: SignalProtocolStore, startId: Int, count: Int = 100): ReplenishRequest {
        require(count >= 0) { "count must not be negative" }
        require(startId > LAST_RESORT_KYBER_PRE_KEY_ID) { "startId $startId would overwrite the last-resort Kyber prekey" }
        require(startId.toLong() + count - 1 <= MAX_PRE_KEY_ID) { "prekey ids exhausted" }
        val now = System.currentTimeMillis()
        val ids = startId until startId + count
        return ReplenishRequest(
            oneTimePreKeys = ids.map { newPreKey(store, it) },
            oneTimeKyberPreKeys = ids.map { newKyberPreKey(store, it, now) },
        )
    }

    private fun sign(store: SignalProtocolStore, publicKeyBytes: ByteArray): ByteArray =
        store.identityKeyPair.privateKey.calculateSignature(publicKeyBytes)

    private fun newPreKey(store: SignalProtocolStore, id: Int): PublicPreKey {
        val pair = ECKeyPair.generate()
        store.storePreKey(id, PreKeyRecord(id, pair))
        return PublicPreKey(id, pair.publicKey.serialize().b64())
    }

    private fun newKyberPreKey(store: SignalProtocolStore, id: Int, timestamp: Long): SignedPublicPreKey {
        val pair = KEMKeyPair.generate(KEMKeyType.KYBER_1024)
        val publicBytes = pair.publicKey.serialize()
        val signature = sign(store, publicBytes)
        store.storeKyberPreKey(id, KyberPreKeyRecord(id, timestamp, pair, signature))
        return SignedPublicPreKey(id, publicBytes.b64(), signature.b64())
    }
}
