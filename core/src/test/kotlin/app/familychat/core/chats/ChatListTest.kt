package app.familychat.core.chats

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ChatListTest {
    private fun chat(id: String, order: Long, unread: Int = 0, group: Boolean = false, prefs: ChatPrefs = ChatPrefs(), lists: Set<String> = emptySet()) =
        ListedChat(id, id, order, unread, group, prefs, lists)
    private fun ids(a: Arranged<String>) = a.chats.map { it.id }

    @Test fun `the chat with the newest message comes first`() {
        assertEquals(listOf("c", "a", "b"), ids(arrange(listOf(chat("a", 5), chat("b", 2), chat("c", 9)), ChatFilter.All)))
    }

    @Test fun `pinned chats stay on top, the one pinned last first, whatever arrives elsewhere`() {
        val all = listOf(chat("a", 5), chat("b", 2, prefs = ChatPrefs(pinnedAt = 100)), chat("c", 9), chat("d", 1, prefs = ChatPrefs(pinnedAt = 200)))
        assertEquals(listOf("d", "b", "c", "a"), ids(arrange(all, ChatFilter.All)))
    }

    @Test fun `an archived chat is out of the list and stays out when a message arrives in it`() {
        val all = listOf(chat("a", 5), chat("b", 99, unread = 3, prefs = ChatPrefs(archived = true)), chat("c", 1, prefs = ChatPrefs(archived = true)))
        val a = arrange(all, ChatFilter.All)
        assertEquals(listOf("a"), ids(a))
        assertEquals(listOf("b", "c"), a.archived.map { it.id })
        assertEquals(1, a.archivedUnread)
    }

    @Test fun `a pin does not count for a chat that is archived`() {
        val a = arrange(listOf(chat("a", 5), chat("b", 2, prefs = ChatPrefs(archived = true, pinnedAt = 100))), ChatFilter.All)
        assertEquals(listOf("a"), ids(a))
        assertEquals(0, pinnedCount(listOf(ChatPrefs(archived = true, pinnedAt = 100))))
    }

    @Test fun `unread shows what has unread messages and what was marked unread`() {
        val all = listOf(chat("a", 5, unread = 2), chat("b", 4), chat("c", 3, prefs = ChatPrefs(markedUnread = true)), chat("d", 2, unread = 1, prefs = ChatPrefs(archived = true)))
        assertEquals(listOf("a", "c"), ids(arrange(all, ChatFilter.Unread)))
        assertEquals(2, unreadChats(all))
    }

    @Test fun `groups shows groups, a list shows its chats`() {
        val all = listOf(chat("a", 5, group = true), chat("b", 4, lists = setOf(FAVOURITES)), chat("c", 3, group = true, lists = setOf("family", FAVOURITES)), chat("d", 2, lists = setOf("family")))
        assertEquals(listOf("a", "c"), ids(arrange(all, ChatFilter.Groups)))
        assertEquals(listOf("b", "c"), ids(arrange(all, ChatFilter.InList(FAVOURITES))))
        assertEquals(listOf("c", "d"), ids(arrange(all, ChatFilter.InList("family"))))
    }

    @Test fun `three chats can be pinned and no more`() {
        val pinned = ChatPrefs(pinnedAt = 1)
        assertTrue(mayPin(listOf(pinned, pinned, ChatPrefs())))
        assertFalse(mayPin(listOf(pinned, pinned, pinned)))
        assertTrue(mayPin(listOf(pinned, pinned, pinned.copy(archived = true))))
    }

    @Test fun `a chat is muted until its time, or for good`() {
        assertFalse(ChatPrefs().muted(1000))
        assertTrue(ChatPrefs(mutedUntil = muteUntil(Mute.EIGHT_HOURS, 1000)).muted(1000 + 8 * 3600_000L - 1))
        assertFalse(ChatPrefs(mutedUntil = muteUntil(Mute.EIGHT_HOURS, 1000)).muted(1000 + 8 * 3600_000L))
        assertTrue(ChatPrefs(mutedUntil = muteUntil(Mute.ONE_WEEK, 1000)).muted(1000 + 7 * 24 * 3600_000L - 1))
        assertTrue(ChatPrefs(mutedUntil = muteUntil(Mute.ALWAYS, 1000)).muted(Long.MAX_VALUE - 1))
    }

    @Test fun `a muted or archived chat does not ring, any other does`() {
        assertTrue(ChatPrefs().notifies(1000))
        assertFalse(ChatPrefs(mutedUntil = 2000).notifies(1000))
        assertTrue(ChatPrefs(mutedUntil = 2000).notifies(2000))
        // Being called by name gets through a muted chat, but not through an archived one.
        assertTrue(ChatPrefs(mutedUntil = 2000).notifies(1000, mentioned = true))
        assertFalse(ChatPrefs(archived = true).notifies(1000, mentioned = true))
        assertFalse(ChatPrefs(mutedUntil = 2000, archived = true).notifies(1000, mentioned = true))
        assertFalse(ChatPrefs(archived = true).notifies(1000))
    }

    @Test fun `what can be picked is what is on screen - under a filter only its chats, in the archive only archived ones`() {
        val all = listOf(chat("a", 5), chat("b", 4, unread = 2), chat("g", 3, group = true), chat("x", 2, prefs = ChatPrefs(archived = true)), chat("y", 1, unread = 1, prefs = ChatPrefs(archived = true)))
        assertEquals(listOf("a", "b", "g"), arrange(all, ChatFilter.All).shown(archivedView = false).map { it.id })
        assertEquals(listOf("b"), arrange(all, ChatFilter.Unread).shown(archivedView = false).map { it.id })
        assertEquals(listOf("g"), arrange(all, ChatFilter.Groups).shown(archivedView = false).map { it.id })
        assertEquals(listOf("x", "y"), arrange(all, ChatFilter.All).shown(archivedView = true).map { it.id })
        assertEquals(setOf("b"), stillPicked(setOf("a", "b", "x"), arrange(all, ChatFilter.Unread).shown(false)), "a chat that left the screen is no longer picked")
    }
}
