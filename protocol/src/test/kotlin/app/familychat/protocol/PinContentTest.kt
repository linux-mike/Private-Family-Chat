package app.familychat.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class PinContentTest {
    private val day = 24 * 3600_000L
    private fun pin(value: String, sentAt: Long = 1_000_000) = Content.Change("c1", "m1", Content.Change.PIN, value, sentAt)

    @Test fun `a pin says until when, and an empty one takes the pin off`() {
        val p = pin((1_000_000 + 7 * day).toString())
        assertEquals(p, contentFromPaddedBytes(p.toPaddedBytes()))
        assertEquals(1_000_000 + 7 * day, p.sanitized()?.pinUntil())
        assertNotNull(pin("").sanitized())
        assertNull(pin("").sanitized()?.pinUntil())
    }

    @Test fun `a pin lasts a month at most and its end is a plain time after it was made`() {
        assertNotNull(pin((1_000_000 + MAX_PIN_MS).toString()).sanitized())
        assertNull(pin((1_000_000 + MAX_PIN_MS + 1).toString()).sanitized())
        assertNull(pin("1000000").sanitized())
        assertNull(pin("999").sanitized())
        assertNull(pin("forever").sanitized())
        assertNull(pin("-5").sanitized())
        assertNull(pin("9".repeat(40)).sanitized())
        assertNull(pin(" 2000000").sanitized())
    }
}
