package app.familychat.core.crypto

import app.familychat.protocol.b64
import app.familychat.protocol.unb64
import org.signal.libsignal.protocol.IdentityKey
import org.signal.libsignal.protocol.IdentityKeyPair
import org.signal.libsignal.protocol.InvalidKeyIdException
import org.signal.libsignal.protocol.NoSessionException
import org.signal.libsignal.protocol.ReusedBaseKeyException
import org.signal.libsignal.protocol.SignalProtocolAddress
import org.signal.libsignal.protocol.ecc.ECPublicKey
import org.signal.libsignal.protocol.groups.state.SenderKeyRecord
import org.signal.libsignal.protocol.state.IdentityKeyStore
import org.signal.libsignal.protocol.state.KyberPreKeyRecord
import org.signal.libsignal.protocol.state.PreKeyRecord
import org.signal.libsignal.protocol.state.SessionRecord
import org.signal.libsignal.protocol.state.SignalProtocolStore
import org.signal.libsignal.protocol.state.SignedPreKeyRecord
import org.signal.libsignal.protocol.util.KeyHelper
import java.util.TreeMap
import java.util.UUID

/**
 * A complete [SignalProtocolStore] held in memory, for tests and for `tools/peer`.
 *
 * Every record is kept as base64 of libsignal's own `serialize()` bytes under a string key, so
 * [toSnapshot] / [fromSnapshot] are a plain copy that a caller can write to a JSON file.
 * The snapshot contains private keys: treat the file like a password.
 *
 * Trust on first use: [isTrustedIdentity] is always true and [saveIdentity] reports a change.
 * Thread-safe: every method holds the store's monitor.
 */
class InMemorySignalStore private constructor(initial: Map<String, String>) : SignalProtocolStore {
    private val data = TreeMap(initial)
    private val identityKeyPair: IdentityKeyPair
    private val registrationId: Int

    init {
        identityKeyPair = IdentityKeyPair(requireNotNull(data[IDENTITY_KEY_PAIR]) { "snapshot has no $IDENTITY_KEY_PAIR" }.unb64())
        registrationId = requireNotNull(data[REGISTRATION_ID]) { "snapshot has no $REGISTRATION_ID" }.toInt()
    }

    companion object {
        private const val IDENTITY_KEY_PAIR = "identityKeyPair"
        private const val REGISTRATION_ID = "registrationId"

        /** A store for a brand-new device: fresh identity key pair and registration id from libsignal. */
        fun create(): InMemorySignalStore = InMemorySignalStore(
            mapOf(
                IDENTITY_KEY_PAIR to IdentityKeyPair.generate().serialize().b64(),
                REGISTRATION_ID to KeyHelper.generateRegistrationId(false).toString(),
            ),
        )

        /** @throws IllegalArgumentException if the snapshot has no valid identity key pair / registration id */
        fun fromSnapshot(snapshot: Map<String, String>): InMemorySignalStore = try {
            InMemorySignalStore(snapshot)
        } catch (e: IllegalArgumentException) {
            throw e
        } catch (e: Exception) {
            throw IllegalArgumentException("invalid store snapshot", e)
        }

        private fun addressKey(prefix: String, address: SignalProtocolAddress) = "$prefix:${address.deviceId}:${address.name}"
        private fun preKey(id: Int) = "preKey:$id"
        private fun signedPreKey(id: Int) = "signedPreKey:$id"
        private fun kyberPreKey(id: Int) = "kyberPreKey:$id"
        private fun kyberBaseKeys(kyberId: Int, signedId: Int) = "kyberBaseKeys:$kyberId:$signedId"
    }

    /** An independent copy of everything in the store, private keys included. */
    @Synchronized
    fun toSnapshot(): Map<String, String> = TreeMap(data)

    // ---- IdentityKeyStore

    override fun getIdentityKeyPair(): IdentityKeyPair = identityKeyPair

    override fun getLocalRegistrationId(): Int = registrationId

    @Synchronized
    override fun saveIdentity(address: SignalProtocolAddress, identityKey: IdentityKey): IdentityKeyStore.IdentityChange {
        val encoded = identityKey.serialize().b64()
        val previous = data.put(addressKey("identity", address), encoded)
        return if (previous == null || previous == encoded) {
            IdentityKeyStore.IdentityChange.NEW_OR_UNCHANGED
        } else {
            IdentityKeyStore.IdentityChange.REPLACED_EXISTING
        }
    }

    override fun isTrustedIdentity(
        address: SignalProtocolAddress,
        identityKey: IdentityKey,
        direction: IdentityKeyStore.Direction,
    ): Boolean = true

    @Synchronized
    override fun getIdentity(address: SignalProtocolAddress): IdentityKey? =
        data[addressKey("identity", address)]?.let { IdentityKey(it.unb64()) }

    // ---- PreKeyStore

    @Synchronized
    override fun loadPreKey(preKeyId: Int): PreKeyRecord =
        PreKeyRecord((data[preKey(preKeyId)] ?: throw InvalidKeyIdException("no prekey $preKeyId")).unb64())

    @Synchronized
    override fun storePreKey(preKeyId: Int, record: PreKeyRecord) {
        data[preKey(preKeyId)] = record.serialize().b64()
    }

    @Synchronized
    override fun containsPreKey(preKeyId: Int): Boolean = data.containsKey(preKey(preKeyId))

    @Synchronized
    override fun removePreKey(preKeyId: Int) {
        data.remove(preKey(preKeyId))
    }

    // ---- SessionStore

    @Synchronized
    override fun loadSession(address: SignalProtocolAddress): SessionRecord? =
        data[addressKey("session", address)]?.let { SessionRecord(it.unb64()) }

    @Synchronized
    override fun loadExistingSessions(addresses: List<SignalProtocolAddress>): List<SessionRecord> =
        addresses.map { loadSession(it) ?: throw NoSessionException(it, "no session for $it") }

    @Synchronized
    override fun getSubDeviceSessions(name: String): List<Int> =
        data.keys.mapNotNull { key ->
            val parts = key.split(':', limit = 3)
            if (parts.size == 3 && parts[0] == "session" && parts[2] == name) parts[1].toInt().takeIf { it != 1 } else null
        }

    @Synchronized
    override fun storeSession(address: SignalProtocolAddress, record: SessionRecord) {
        data[addressKey("session", address)] = record.serialize().b64()
    }

    @Synchronized
    override fun containsSession(address: SignalProtocolAddress): Boolean = data.containsKey(addressKey("session", address))

    @Synchronized
    override fun deleteSession(address: SignalProtocolAddress) {
        data.remove(addressKey("session", address))
    }

    @Synchronized
    override fun deleteAllSessions(name: String) {
        data.keys.removeIf { key ->
            val parts = key.split(':', limit = 3)
            parts.size == 3 && parts[0] == "session" && parts[2] == name
        }
    }

    // ---- SignedPreKeyStore

    @Synchronized
    override fun loadSignedPreKey(signedPreKeyId: Int): SignedPreKeyRecord =
        SignedPreKeyRecord((data[signedPreKey(signedPreKeyId)] ?: throw InvalidKeyIdException("no signed prekey $signedPreKeyId")).unb64())

    @Synchronized
    override fun loadSignedPreKeys(): List<SignedPreKeyRecord> =
        data.filterKeys { it.startsWith("signedPreKey:") }.values.map { SignedPreKeyRecord(it.unb64()) }

    @Synchronized
    override fun storeSignedPreKey(signedPreKeyId: Int, record: SignedPreKeyRecord) {
        data[signedPreKey(signedPreKeyId)] = record.serialize().b64()
    }

    @Synchronized
    override fun containsSignedPreKey(signedPreKeyId: Int): Boolean = data.containsKey(signedPreKey(signedPreKeyId))

    @Synchronized
    override fun removeSignedPreKey(signedPreKeyId: Int) {
        data.remove(signedPreKey(signedPreKeyId))
    }

    // ---- KyberPreKeyStore

    @Synchronized
    override fun loadKyberPreKey(kyberPreKeyId: Int): KyberPreKeyRecord =
        KyberPreKeyRecord((data[kyberPreKey(kyberPreKeyId)] ?: throw InvalidKeyIdException("no kyber prekey $kyberPreKeyId")).unb64())

    @Synchronized
    override fun loadKyberPreKeys(): List<KyberPreKeyRecord> =
        data.filterKeys { it.startsWith("kyberPreKey:") }.values.map { KyberPreKeyRecord(it.unb64()) }

    @Synchronized
    override fun storeKyberPreKey(kyberPreKeyId: Int, record: KyberPreKeyRecord) {
        data[kyberPreKey(kyberPreKeyId)] = record.serialize().b64()
    }

    @Synchronized
    override fun containsKyberPreKey(kyberPreKeyId: Int): Boolean = data.containsKey(kyberPreKey(kyberPreKeyId))

    /**
     * A one-time Kyber prekey is deleted. The last-resort one ([KeyMaterial.LAST_RESORT_KYBER_PRE_KEY_ID])
     * is kept, and the base keys it has been used with are remembered so that a replayed first
     * message is rejected.
     */
    @Synchronized
    override fun markKyberPreKeyUsed(kyberPreKeyId: Int, signedPreKeyId: Int, baseKey: ECPublicKey) {
        if (kyberPreKeyId != KeyMaterial.LAST_RESORT_KYBER_PRE_KEY_ID) {
            data.remove(kyberPreKey(kyberPreKeyId))
            return
        }
        val key = kyberBaseKeys(kyberPreKeyId, signedPreKeyId)
        val seen = data[key]?.split(',').orEmpty()
        val encoded = baseKey.serialize().b64()
        if (encoded in seen) throw ReusedBaseKeyException("base key already used with last-resort kyber prekey")
        data[key] = (seen + encoded).joinToString(",")
    }

    // ---- SenderKeyStore (groups arrive in phase 1b; implemented so the store is complete)

    @Synchronized
    override fun storeSenderKey(sender: SignalProtocolAddress, distributionId: UUID, record: SenderKeyRecord) {
        data["senderKey:${sender.deviceId}:$distributionId:${sender.name}"] = record.serialize().b64()
    }

    @Synchronized
    override fun loadSenderKey(sender: SignalProtocolAddress, distributionId: UUID): SenderKeyRecord? =
        data["senderKey:${sender.deviceId}:$distributionId:${sender.name}"]?.let { SenderKeyRecord(it.unb64()) }
}
