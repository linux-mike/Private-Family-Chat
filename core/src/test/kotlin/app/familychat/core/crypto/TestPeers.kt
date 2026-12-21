package app.familychat.core.crypto

import app.familychat.protocol.Content
import app.familychat.protocol.DeviceKeys
import app.familychat.protocol.PreKeyBundleDto

/** One simulated person: a store, the public keys they uploaded, and an engine. */
class TestPeer(val address: PeerAddress, val store: InMemorySignalStore = InMemorySignalStore.create()) {
    val keys: DeviceKeys = KeyMaterial.generateInitial(store, oneTimeCount = 5)
    val engine = CryptoEngine(store, address)
    private var handedOut = 0

    /** What the server would hand out: one one-time EC + Kyber prekey per call until they run out. */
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

fun alice() = TestPeer(PeerAddress("alice-id", 1))
fun bob() = TestPeer(PeerAddress("bob-id", 1))

fun text(id: String, body: String = "body of $id"): Content = Content.Text(id, body, sentAt = 1_700_000_000_000)

fun Decrypted.ok(): Decrypted.Ok =
    this as? Decrypted.Ok ?: throw AssertionError("expected Ok but was $this")
