package app.familychat.core.crypto

import org.signal.libsignal.protocol.IdentityKey
import org.signal.libsignal.protocol.fingerprint.Fingerprint
import org.signal.libsignal.protocol.fingerprint.NumericFingerprintGenerator

/**
 * What two people compare in person.
 *
 * [digits] is the same 60 digits on both phones. [qrBytes] is this side's scannable fingerprint;
 * it is *not* byte-identical on the two phones, so a scanned code must be checked with
 * [CryptoEngine.verifyScannedCode], never with `contentEquals`.
 */
data class SecurityCode(val digits: String, val qrBytes: ByteArray) {
    override fun equals(other: Any?): Boolean =
        this === other || (other is SecurityCode && digits == other.digits && qrBytes.contentEquals(other.qrBytes))

    override fun hashCode(): Int = 31 * digits.hashCode() + qrBytes.contentHashCode()

    override fun toString(): String = "SecurityCode(digits=$digits)"
}

internal object SecurityCodes {
    private const val ITERATIONS = 5200
    private const val VERSION = 2

    fun fingerprint(selfUserId: String, selfKey: IdentityKey, peerUserId: String, peerKey: IdentityKey): Fingerprint =
        NumericFingerprintGenerator(ITERATIONS).createFor(
            VERSION,
            selfUserId.toByteArray(Charsets.UTF_8), selfKey,
            peerUserId.toByteArray(Charsets.UTF_8), peerKey,
        )
}
