package app.familychat.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class CallExtrasContentTest {
    private val call = "0b9c2f6e-4a51-4d0b-9d5e-0a1b2c3d4e5f"
    private val group = "7c1d2e3f-0a1b-4c2d-8e3f-112233445566"
    private fun change(kind: String, value: String, messageId: String = call, groupId: String? = null) =
        Content.Change("x1", messageId, kind, value, 1_000, groupId)

    @Test fun `an emoji sent into a call names the call and is short`() {
        assertNotNull(change(Content.Change.CALL_REACTION, "👍").sanitized())
        assertNotNull(change(Content.Change.CALL_REACTION, "👨‍👩‍👧‍👦", groupId = group).sanitized(), "a family is one emoji, if a long one")
        assertNull(change(Content.Change.CALL_REACTION, "").sanitized())
        assertNull(change(Content.Change.CALL_REACTION, "   ").sanitized())
        assertNull(change(Content.Change.CALL_REACTION, "x".repeat(33)).sanitized())
        assertNull(change(Content.Change.CALL_REACTION, "👍", messageId = "not-a-call").sanitized())
    }

    @Test fun `only emoji are emoji - no words, no lines, no walls of signs`() {
        for (ok in listOf("👍", "❤️", "😂", "😮", "😢", "🙏", "👍🏽", "🇩🇪", "👩🏽‍❤️‍💋‍👨🏿", "🎉🎉"))
            assertNotNull(change(Content.Change.CALL_REACTION, ok).sanitized(), ok)
        for (bad in listOf("hello", "x", "42", "👍 👍", "👍\n👍", "█\n█\n█", "👍\u202E", "😈".repeat(5), "█".repeat(16), "e\u0301\u0301\u0301", "\uFE0F", "\u200D", "👍<b>"))
            assertNull(change(Content.Change.CALL_REACTION, bad).sanitized(), bad)
    }

    @Test fun `a hand is up or down, and nothing else`() {
        assertEquals("1", change(Content.Change.CALL_HAND, "1", groupId = group).sanitized()?.value)
        assertEquals("", change(Content.Change.CALL_HAND, "", groupId = group).sanitized()?.value)
        assertEquals("", change(Content.Change.CALL_HAND, "maybe", groupId = group).sanitized()?.value)
        assertNull(change(Content.Change.CALL_HAND, "1", messageId = "not-a-call", groupId = group).sanitized())
        assertNull(change(Content.Change.CALL_HAND, "1").sanitized(), "hands are raised in a group's call")
    }

    @Test fun `both travel and come back as they were`() {
        val c = change(Content.Change.CALL_REACTION, "🎉", groupId = group)
        assertEquals(c, contentFromPaddedBytes(c.toPaddedBytes()))
    }
}
