package app.familychat.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class MessageActionsContentTest {
    private val id = "11111111-1111-4111-8111-111111111111"
    private val who = "22222222-2222-4222-8222-222222222222"

    @Test fun `a text can quote what it answers and say that it was forwarded`() {
        val t = Content.Text("m1", "Yes!", 5, replyTo = Quote(id, who, "Shall we eat at seven?", "IMAGE"), forwarded = true)
        assertEquals(t, contentFromPaddedBytes(t.toPaddedBytes()))
    }

    @Test fun `a text as older versions send it still reads, as neither a reply nor forwarded`() {
        val old = contentFromJson("""{"t":"text","id":"m1","body":"hi","sentAt":5}""") as Content.Text
        assertNull(old.replyTo)
        assertFalse(old.forwarded)
    }

    @Test fun `a quote is cut to a line or two, and one that names no message is dropped`() {
        val long = Quote(id, who, "x".repeat(5000))
        assertEquals(MAX_QUOTE_CHARS, assertNotNull(long.sanitized()).text.length)
        assertNull(Quote("", who, "hi").sanitized())
        assertNull(Quote(id, "w".repeat(100), "hi").sanitized())
        assertNull(Quote(id, who, "hi", "x".repeat(40)).sanitized()?.media)
    }

    @Test fun `a change names its message and what happens to it`() {
        val c = Content.Change("c1", id, Content.Change.REACT, "❤️", 7, groupId = id)
        assertEquals(c, contentFromPaddedBytes(c.toPaddedBytes()))
        assertEquals(c, c.sanitized())
        assertNull(c.copy(messageId = "").sanitized())
        assertNull(c.copy(id = "x".repeat(65)).sanitized())
        assertNull(c.copy(value = "x".repeat(40)).sanitized(), "a reaction is one emoji, not a text")
        assertNotNull(c.copy(kind = Content.Change.EDIT, value = "x".repeat(40)).sanitized())
    }

    @Test fun `a kind of change a later version adds is dropped, not an error`() {
        val later = Content.Change("c1", id, "highlight", "86400000", 7)
        assertEquals(later, contentFromPaddedBytes(later.toPaddedBytes()))
        assertNull(later.sanitized())
    }
}
