package app.familychat.android

import app.familychat.android.data.ChatPrefsStore
import app.familychat.core.chats.ChatPrefs
import app.familychat.core.chats.FAVOURITES
import app.familychat.core.chats.MUTED_ALWAYS
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What the owner sets for their chats is kept on the phone: archive, pin, mute, mark unread, lists, blocked people. */
class ChatPrefsStoreTest {
    private val t = TestDb()
    private lateinit var store: ChatPrefsStore
    private var now = 1_000_000L

    @Before fun setUp() { store = ChatPrefsStore(t.open()) { now } }
    @After fun tearDown() { t.delete() }

    @Test fun aChatHasNothingSetUntilSomethingIs() = runBlocking {
        assertEquals(ChatPrefs(), store.of("bob-id"))
        assertEquals(emptyMap(), store.prefs().first())
        store.mute(listOf("bob-id"), MUTED_ALWAYS)
        assertEquals(mapOf("bob-id" to ChatPrefs(mutedUntil = MUTED_ALWAYS)), store.prefs().first())
        store.mute(listOf("bob-id"), null)
        assertEquals(emptyMap(), store.prefs().first(), "nothing set leaves nothing behind")
    }

    @Test fun whatIsSetForAChatStaysWhenTheAppIsClosed() = runBlocking {
        store.archive(listOf("bob-id"), true); store.markUnread(listOf("carol-id", "g:1"), true)
        val again = ChatPrefsStore(t.open()) { now }
        assertTrue(again.of("bob-id").archived)
        assertTrue(again.of("carol-id").markedUnread && again.of("g:1").markedUnread)
        again.markUnread(listOf("carol-id"), false)
        assertFalse(store.of("carol-id").markedUnread)
    }

    @Test fun threeChatsCanBePinnedAndTheFourthIsRefusedWhole() = runBlocking {
        assertTrue(store.pin(listOf("a", "b")))
        now += 10
        assertFalse(store.pin(listOf("c", "d")), "both or none")
        assertEquals(null, store.of("c").pinnedAt)
        assertTrue(store.pin(listOf("c")))
        assertTrue(store.pin(listOf("a")), "pinning a pinned chat again changes nothing")
        assertEquals(1_000_000L, store.of("a").pinnedAt)
        assertFalse(store.pin(listOf("d")))
        store.unpin(listOf("b"))
        assertTrue(store.pin(listOf("d")))
    }

    @Test fun aChatThatGoesIntoTheArchiveIsNoLongerPinnedAndPinningTakesItOut() = runBlocking {
        store.pin(listOf("a"))
        store.archive(listOf("a"), true)
        assertEquals(ChatPrefs(archived = true), store.of("a"))
        store.archive(listOf("a"), false)
        assertEquals(ChatPrefs(), store.of("a"))
        store.archive(listOf("b"), true); store.pin(listOf("b"))
        assertFalse(store.of("b").archived)
    }

    @Test fun listsHaveANameAndChatsAndFavouritesIsAlwaysThere() = runBlocking<Unit> {
        store.addToList(FAVOURITES, listOf("bob-id"))
        val family = store.createList("  Family   and friends ", listOf("bob-id", "g:1"))
        val work = store.createList("Work")
        assertEquals(listOf("Family and friends", "Work"), store.lists().first().map { it.name })
        assertEquals(mapOf("bob-id" to setOf(FAVOURITES, family), "g:1" to setOf(family)), store.memberships().first())
        store.setListChats(family, listOf("carol-id")); store.renameList(work, "Office"); store.removeFromList(FAVOURITES, listOf("bob-id"))
        assertEquals(mapOf("carol-id" to setOf(family)), store.memberships().first())
        assertEquals(listOf("Family and friends", "Office"), store.lists().first().map { it.name })
        store.deleteList(family)
        assertEquals(emptyMap(), store.memberships().first())
        assertFails { store.createList("   ") }
        assertFails { store.createList("x".repeat(31)) }
    }

    @Test fun aDeletedChatTakesWhatWasSetForItAlong() = runBlocking {
        val family = store.createList("Family", listOf("bob-id", "carol-id"))
        store.mute(listOf("bob-id"), MUTED_ALWAYS)
        store.forget("bob-id")
        assertEquals(ChatPrefs(), store.of("bob-id"))
        assertEquals(mapOf("carol-id" to setOf(family)), store.memberships().first())
    }

    @Test fun blockedPeopleAreRememberedNewestFirstUntilUnblocked() = runBlocking {
        store.block("bob-id"); now += 5; store.block("carol-id"); store.block("bob-id")
        assertEquals(listOf("bob-id", "carol-id"), store.blocked().first())
        store.unblock("bob-id")
        assertEquals(setOf("carol-id"), store.blockedNow())
    }
}
