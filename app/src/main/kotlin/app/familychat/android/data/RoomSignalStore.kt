package app.familychat.android.data

import app.familychat.core.crypto.KeyMaterial
import app.familychat.protocol.b64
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
import java.util.UUID

/**
 * libsignal's [SignalProtocolStore] on the encrypted Room database. Behaves like core's
 * `InMemorySignalStore`: trust on first use ([isTrustedIdentity] is always true, [saveIdentity]
 * reports a changed key), one-time Kyber prekeys are deleted on use and the last-resort one
 * (id [KeyMaterial.LAST_RESORT_KYBER_PRE_KEY_ID]) is kept, with its used base keys remembered.
 *
 * ## Where this device's identity comes from
 *
 * The identity key pair and registration id live in the account row ([AccountEntity]). But keys
 * are generated *before* the account exists (generate keys → register on the server → save the
 * account), so there are two ways to get a store:
 *
 * - **`RoomSignalStore(db)`** — the normal one. Reads the identity from the account row on every
 *   use (nothing cached, so it is never stale). Until an account row exists,
 *   [getIdentityKeyPair] and [getLocalRegistrationId] throw [IllegalStateException].
 * - **[createPending]** — for joining. Generates a fresh identity key pair and registration id
 *   and holds them in memory only; prekeys written through it go straight to the database.
 *   The caller then saves an [AccountEntity] whose `identityKeyPair` / `registrationId` are this
 *   store's values. From then on any `RoomSignalStore(db)` sees the same identity, and the
 *   pending instance may keep being used too.
 *
 * If the app dies between [createPending] and saving the account, the identity is lost with the
 * process; the orphaned prekeys are deleted by the next [createPending].
 *
 * Thread-safe: single statements are atomic and every read-then-write runs in a database
 * transaction. All methods block on disk I/O — never call them on the main thread.
 */
class RoomSignalStore private constructor(
    private val db: AppDb,
    private val pendingIdentity: IdentityKeyPair?,
    private val pendingRegistrationId: Int,
) : SignalProtocolStore {

    /** A store for a database whose account row holds (or will hold) the identity. See the class doc. */
    constructor(db: AppDb) : this(db, null, 0)

    private val dao = db.signalDao()

    companion object {
        /**
         * A store with a brand-new identity for the joining flow (see the class doc).
         * Deletes any Signal state left over from an abandoned attempt.
         *
         * @throws IllegalStateException if an account already exists (its keys must not be replaced)
         */
        fun createPending(db: AppDb): RoomSignalStore {
            check(db.signalDao().clearForNewIdentity()) { "an account already exists; use RoomSignalStore(db)" }
            return RoomSignalStore(db, IdentityKeyPair.generate(), KeyHelper.generateRegistrationId(false))
        }
    }

    // ---- IdentityKeyStore

    override fun getIdentityKeyPair(): IdentityKeyPair =
        pendingIdentity ?: IdentityKeyPair(storedIdentity().identityKeyPair)

    override fun getLocalRegistrationId(): Int =
        if (pendingIdentity != null) pendingRegistrationId else storedIdentity().registrationId

    private fun storedIdentity(): LocalIdentityRow =
        checkNotNull(db.accountDao().identityBlocking()) { "no account yet: create the store with RoomSignalStore.createPending(db)" }

    override fun saveIdentity(address: SignalProtocolAddress, identityKey: IdentityKey): IdentityKeyStore.IdentityChange {
        val bytes = identityKey.serialize()
        val previous = dao.replaceIdentity(address.name, address.deviceId, bytes)
        return if (previous == null || previous.contentEquals(bytes)) {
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

    override fun getIdentity(address: SignalProtocolAddress): IdentityKey? =
        dao.identity(address.name, address.deviceId)?.let { IdentityKey(it) }

    // ---- PreKeyStore

    override fun loadPreKey(preKeyId: Int): PreKeyRecord =
        PreKeyRecord(dao.preKey(preKeyId) ?: throw InvalidKeyIdException("no prekey $preKeyId"))

    override fun storePreKey(preKeyId: Int, record: PreKeyRecord) = dao.putPreKey(PreKeyEntity(preKeyId, record.serialize()))

    override fun containsPreKey(preKeyId: Int): Boolean = dao.preKey(preKeyId) != null

    override fun removePreKey(preKeyId: Int) = dao.deletePreKey(preKeyId)

    // ---- SessionStore

    override fun loadSession(address: SignalProtocolAddress): SessionRecord? =
        dao.session(address.name, address.deviceId)?.let { SessionRecord(it) }

    override fun loadExistingSessions(addresses: List<SignalProtocolAddress>): List<SessionRecord> =
        db.runInTransaction<List<SessionRecord>> {
            addresses.map { loadSession(it) ?: throw NoSessionException(it, "no session for $it") }
        }

    override fun getSubDeviceSessions(name: String): List<Int> = dao.subDeviceSessions(name)

    override fun storeSession(address: SignalProtocolAddress, record: SessionRecord) =
        dao.putSession(SessionEntity(address.name, address.deviceId, record.serialize()))

    override fun containsSession(address: SignalProtocolAddress): Boolean = dao.session(address.name, address.deviceId) != null

    override fun deleteSession(address: SignalProtocolAddress) = dao.deleteSession(address.name, address.deviceId)

    override fun deleteAllSessions(name: String) = dao.deleteSessions(name)

    // ---- SignedPreKeyStore

    override fun loadSignedPreKey(signedPreKeyId: Int): SignedPreKeyRecord =
        SignedPreKeyRecord(dao.signedPreKey(signedPreKeyId) ?: throw InvalidKeyIdException("no signed prekey $signedPreKeyId"))

    override fun loadSignedPreKeys(): List<SignedPreKeyRecord> = dao.signedPreKeys().map { SignedPreKeyRecord(it) }

    override fun storeSignedPreKey(signedPreKeyId: Int, record: SignedPreKeyRecord) =
        dao.putSignedPreKey(SignedPreKeyEntity(signedPreKeyId, record.serialize()))

    override fun containsSignedPreKey(signedPreKeyId: Int): Boolean = dao.signedPreKey(signedPreKeyId) != null

    override fun removeSignedPreKey(signedPreKeyId: Int) = dao.deleteSignedPreKey(signedPreKeyId)

    // ---- KyberPreKeyStore

    override fun loadKyberPreKey(kyberPreKeyId: Int): KyberPreKeyRecord =
        KyberPreKeyRecord(dao.kyberPreKey(kyberPreKeyId) ?: throw InvalidKeyIdException("no kyber prekey $kyberPreKeyId"))

    override fun loadKyberPreKeys(): List<KyberPreKeyRecord> = dao.kyberPreKeys().map { KyberPreKeyRecord(it) }

    override fun storeKyberPreKey(kyberPreKeyId: Int, record: KyberPreKeyRecord) =
        dao.putKyberPreKey(KyberPreKeyEntity(kyberPreKeyId, record.serialize()))

    override fun containsKyberPreKey(kyberPreKeyId: Int): Boolean = dao.kyberPreKey(kyberPreKeyId) != null

    /**
     * A one-time Kyber prekey is deleted. The last-resort one is kept, and the base keys it has
     * been used with are remembered so that a replayed first message is rejected.
     */
    override fun markKyberPreKeyUsed(kyberPreKeyId: Int, signedPreKeyId: Int, baseKey: ECPublicKey) {
        if (kyberPreKeyId != KeyMaterial.LAST_RESORT_KYBER_PRE_KEY_ID) {
            dao.deleteKyberPreKey(kyberPreKeyId)
            return
        }
        if (!dao.recordKyberBaseKey(kyberPreKeyId, signedPreKeyId, baseKey.serialize().b64())) {
            throw ReusedBaseKeyException("base key already used with last-resort kyber prekey")
        }
    }

    // ---- SenderKeyStore (groups arrive in phase 1b; implemented so the store is complete)

    override fun storeSenderKey(sender: SignalProtocolAddress, distributionId: UUID, record: SenderKeyRecord) =
        dao.putSenderKey(SenderKeyEntity(sender.name, sender.deviceId, distributionId.toString(), record.serialize()))

    override fun loadSenderKey(sender: SignalProtocolAddress, distributionId: UUID): SenderKeyRecord? =
        dao.senderKey(sender.name, sender.deviceId, distributionId.toString())?.let { SenderKeyRecord(it) }
}
