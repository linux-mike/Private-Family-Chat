package app.familychat.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** Asking to join a group with its link, and a message from before that is passed on, as they travel. */
class GroupJoinContentTest {
    private val group = "11111111-2222-3333-4444-555555555555"
    private fun change(kind: String, value: String, messageId: String = group, groupId: String? = null) =
        Content.Change("c1", messageId, kind, value, 1000, groupId)

    @Test fun `asking to join is between two people, names a group and shows a link's secret`() {
        val ask = change(Content.Change.JOIN, "abcdefghijklmnop")
        assertEquals(ask, (contentFromJson(ask.toJson()) as Content.Change).sanitized())
        assertNull(change(Content.Change.JOIN, "short").sanitized())
        assertNull(change(Content.Change.JOIN, "x".repeat(65)).sanitized())
        assertNull(change(Content.Change.JOIN, "abcdefghijklmnop", messageId = "not a group").sanitized())
        assertNull(change(Content.Change.JOIN, "abcdefghijklmnop", groupId = group).sanitized(), "never spread to a group")
    }

    @Test fun `a no carries nothing but the group`() {
        assertEquals(change(Content.Change.JOIN_REFUSED, ""), change(Content.Change.JOIN_REFUSED, "anything").sanitized())
        assertNull(change(Content.Change.JOIN_REFUSED, "", messageId = "x").sanitized())
        assertNull(change(Content.Change.JOIN_REFUSED, "", groupId = group).sanitized())
    }

    @Test fun `a message from before belongs to a group and is not endless`() {
        assertNotNull(change(Content.Change.HISTORY, "{}", messageId = "m1", groupId = group).sanitized())
        assertNull(change(Content.Change.HISTORY, "{}", messageId = "m1").sanitized(), "only in a group")
        assertNull(change(Content.Change.HISTORY, "x".repeat(Content.Change.MAX_HISTORY_CHARS + 1), messageId = "m1", groupId = group).sanitized())
    }

    @Test fun `an app from before leaves what it does not know aside`() {
        assertNull(change("something-new", "").sanitized())
    }
}
