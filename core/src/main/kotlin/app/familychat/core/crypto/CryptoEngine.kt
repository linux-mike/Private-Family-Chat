package app.familychat.core.crypto

import app.familychat.protocol.B64
import app.familychat.protocol.Content
import app.familychat.protocol.EnvelopeType
import app.familychat.protocol.PreKeyBundleDto
import app.familychat.protocol.b64
import app.familychat.protocol.contentFromPaddedBytes
import app.familychat.protocol.toPaddedBytes
import app.familychat.protocol.unb64
import org.signal.libsignal.protocol.DuplicateMessageException
import org.signal.libsignal.protocol.IdentityKey
import org.signal.libsignal.protocol.InvalidKeyException
import org.signal.libsignal.protocol.InvalidKeyIdException
import org.signal.libsignal.protocol.InvalidMessageException
import org.signal.libsignal.protocol.InvalidVersionException
import org.signal.libsignal.protocol.LegacyMessageException
import org.signal.libsignal.protocol.NoSessionException
import org.signal.libsignal.protocol.SessionBuilder
import org.signal.libsignal.protocol.SessionCipher
import org.signal.libsignal.protocol.UntrustedIdentityException
import org.signal.libsignal.protocol.ecc.ECPublicKey
import org.signal.libsignal.protocol.kem.KEMPublicKey
import org.signal.libsignal.protocol.message.CiphertextMessage
import org.signal.libsignal.protocol.message.PreKeySignalMessage
import org.signal.libsignal.protocol.message.SignalMessage
import org.signal.libsignal.protocol.state.PreKeyBundle
import org.signal.libsignal.protocol.state.SignalProtocolStore

sealed interface Decrypted {
    data class Ok(val content: Content, val identityChanged: Boolean) : Decrypted

    /**
     * [reason] is one of: bad_base64, duplicate, no_session, invalid_message, invalid_key,
     * untrusted_identity, malformed_content, unsupported_content (a kind of message from a newer app), error.
     *
     * [identityChanged] is true only in the rare case `malformed_content` where the Signal layer
     * accepted a message from a *new* identity key but its plaintext was not valid [Content]:
     * the key change has happened and must still be shown to the user.
     */
    data class Failed(val reason: String, val identityChanged: Boolean = false) : Decrypted
}

/**
 * Signal sessions for one local device. All cryptography is libsignal's; this class only maps
 * wire types to libsignal calls. Trust on first use: a changed identity key is accepted and
 * reported, never silently (the store's `isTrustedIdentity` must return true).
 *
 * Thread-safe: calls are serialised per engine. Use one engine per store.
 */
class CryptoEngine(private val store: SignalProtocolStore, private val self: PeerAddress) {
    private val lock = Any()

    fun hasSession(peer: PeerAddress): Boolean = synchronized(lock) {
        store.loadSession(peer.toSignal())?.hasSenderChain() == true
    }

    /**
     * Builds a fresh outgoing session from a server-supplied bundle (replacing any current one).
     *
     * @return true iff a *different* identity key was previously stored for this peer
     * @throws IllegalArgumentException if the bundle contains invalid base64
     * @throws InvalidKeyException if a key is malformed or a prekey signature does not verify
     */
    fun startSession(bundle: PreKeyBundleDto): Boolean = synchronized(lock) {
        val address = PeerAddress(bundle.userId, bundle.deviceId).toSignal()
        val identity = IdentityKey(bundle.identityKey.unb64())
        val oneTime = bundle.oneTimePreKey
        val libsignalBundle = PreKeyBundle(
            bundle.registrationId,
            bundle.deviceId,
            oneTime?.id ?: PreKeyBundle.NULL_PRE_KEY_ID,
            oneTime?.let { ECPublicKey(it.publicKey.unb64()) },
            bundle.signedPreKey.id,
            ECPublicKey(bundle.signedPreKey.publicKey.unb64()),
            bundle.signedPreKey.signature.unb64(),
            identity,
            bundle.kyberPreKey.id,
            KEMPublicKey(bundle.kyberPreKey.publicKey.unb64()),
            bundle.kyberPreKey.signature.unb64(),
        )
        val previous: IdentityKey? = store.getIdentity(address)
        SessionBuilder(store, address).process(libsignalBundle)
        previous != null && previous != identity
    }

    /**
     * @throws NoSessionException if [startSession] was never called for [peer] and no message
     *   from them has been decrypted
     */
    fun encrypt(peer: PeerAddress, content: Content): Pair<EnvelopeType, B64> = synchronized(lock) {
        val message = SessionCipher(store, peer.toSignal()).encrypt(content.toPaddedBytes())
        val type = when (message.type) {
            CiphertextMessage.PREKEY_TYPE -> EnvelopeType.PREKEY
            CiphertextMessage.WHISPER_TYPE -> EnvelopeType.WHISPER
            else -> error("unexpected libsignal message type ${message.type}")
        }
        type to message.serialize().b64()
    }

    /** Never throws for bad input: anything that cannot be decrypted and parsed is a [Decrypted.Failed]. */
    fun decrypt(from: PeerAddress, type: EnvelopeType, ciphertext: B64): Decrypted = synchronized(lock) {
        val bytes = try {
            ciphertext.unb64()
        } catch (_: IllegalArgumentException) {
            return Decrypted.Failed("bad_base64")
        }
        val plaintext: ByteArray
        val identityChanged: Boolean
        try {
            val address = from.toSignal()
            val cipher = SessionCipher(store, address)
            when (type) {
                EnvelopeType.PREKEY -> {
                    val message = PreKeySignalMessage(bytes)
                    val previous: IdentityKey? = store.getIdentity(address)
                    plaintext = cipher.decrypt(message)
                    identityChanged = previous != null && previous != message.identityKey
                }
                EnvelopeType.WHISPER -> {
                    plaintext = cipher.decrypt(SignalMessage(bytes))
                    identityChanged = false
                }
            }
        } catch (e: Exception) {
            return Decrypted.Failed(reasonFor(e))
        }
        try {
            Decrypted.Ok(contentFromPaddedBytes(plaintext), identityChanged)
        } catch (_: app.familychat.protocol.UnsupportedContentException) {
            Decrypted.Failed("unsupported_content", identityChanged)
        } catch (_: Exception) {
            Decrypted.Failed("malformed_content", identityChanged)
        }
    }

    /**
     * @throws IllegalArgumentException if [peerIdentityKey] is not valid base64
     * @throws InvalidKeyException if it is not a valid identity key
     */
    fun securityCode(peerUserId: String, peerIdentityKey: B64): SecurityCode {
        val fingerprint = fingerprint(peerUserId, peerIdentityKey)
        return SecurityCode(
            digits = fingerprint.displayableFingerprint.displayText,
            qrBytes = fingerprint.scannableFingerprint.serialized,
        )
    }

    /**
     * True iff [scannedQrBytes] is the [SecurityCode.qrBytes] shown by the peer's phone for this
     * pair of identity keys. Never throws for a QR code that is not a security code.
     */
    fun verifyScannedCode(peerUserId: String, peerIdentityKey: B64, scannedQrBytes: ByteArray): Boolean =
        try {
            fingerprint(peerUserId, peerIdentityKey).scannableFingerprint.compareTo(scannedQrBytes)
        } catch (_: Exception) {
            false
        }

    private fun fingerprint(peerUserId: String, peerIdentityKey: B64) = SecurityCodes.fingerprint(
        self.userId, store.identityKeyPair.publicKey,
        peerUserId, IdentityKey(peerIdentityKey.unb64()),
    )

    private fun reasonFor(e: Exception): String = when (e) {
        is DuplicateMessageException -> "duplicate"
        is NoSessionException -> "no_session"
        is UntrustedIdentityException -> "untrusted_identity"
        is InvalidKeyException, is InvalidKeyIdException -> "invalid_key"
        is InvalidMessageException, is InvalidVersionException, is LegacyMessageException -> "invalid_message"
        else -> "error"
    }
}
