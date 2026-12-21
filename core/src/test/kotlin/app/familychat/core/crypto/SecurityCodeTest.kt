package app.familychat.core.crypto

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class SecurityCodeTest {

    @Test
    fun `both sides compute the same sixty digits`() {
        val a = alice()
        val b = bob()

        val atAlice = a.engine.securityCode(b.address.userId, b.keys.identityKey)
        val atBob = b.engine.securityCode(a.address.userId, a.keys.identityKey)

        assertEquals(atAlice.digits, atBob.digits)
        assertTrue(Regex("[0-9]{60}").matches(atAlice.digits), atAlice.digits)
    }

    @Test
    fun `the code changes when the peer's identity key changes`() {
        val a = alice()
        val oldBob = bob()
        val newBob = TestPeer(oldBob.address)

        val before = a.engine.securityCode(oldBob.address.userId, oldBob.keys.identityKey)
        val after = a.engine.securityCode(newBob.address.userId, newBob.keys.identityKey)

        assertNotEquals(before.digits, after.digits)
        assertFalse(before.qrBytes.contentEquals(after.qrBytes))
        assertNotEquals(before, after)
    }

    @Test
    fun `the code is stable for the same pair of keys`() {
        val a = alice()
        val b = bob()
        assertEquals(
            a.engine.securityCode(b.address.userId, b.keys.identityKey),
            a.engine.securityCode(b.address.userId, b.keys.identityKey),
        )
    }

    @Test
    fun `a scanned QR from the peer verifies`() {
        val a = alice()
        val b = bob()
        val shownByBob = b.engine.securityCode(a.address.userId, a.keys.identityKey).qrBytes

        assertTrue(a.engine.verifyScannedCode(b.address.userId, b.keys.identityKey, shownByBob))
    }

    @Test
    fun `a scanned QR from someone with a different key does not verify`() {
        val a = alice()
        val b = bob()
        val impostor = TestPeer(b.address)
        val shownByImpostor = impostor.engine.securityCode(a.address.userId, a.keys.identityKey).qrBytes

        assertFalse(a.engine.verifyScannedCode(b.address.userId, b.keys.identityKey, shownByImpostor))
    }

    @Test
    fun `a scanned QR that is not a security code does not verify and does not throw`() {
        val a = alice()
        val b = bob()
        assertFalse(a.engine.verifyScannedCode(b.address.userId, b.keys.identityKey, "https://example.com".toByteArray()))
        assertFalse(a.engine.verifyScannedCode(b.address.userId, b.keys.identityKey, ByteArray(0)))
    }
}
