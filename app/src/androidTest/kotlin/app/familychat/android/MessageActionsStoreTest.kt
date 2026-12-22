package app.familychat.android

import app.familychat.android.data.RoomMessageStore
import app.familychat.core.msg.MsgKind
import app.familychat.core.msg.MsgStatus
import app.familychat.protocol.Quote
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What a message can carry since replies, reactions, edits, stars and deletions came, as the phone's database keeps it. */
class MessageActionsStoreTest {
    private val t = TestDb()
    private val db = t.open()
    private val store = RoomMessageStore(db)

    @After fun tearDown() { db.close(); t.delete() }

    @Test fun aMessageKeepsItsQuoteItsMarksAndItsReactions() = runBlocking {
        val m = msg("m1").copy(replyTo = Quote("m0", "bob-id", "Shall we?", "IMAGE"), forwarded = true, editedAt = 77, starred = true,
            reactions = mapOf("bob-id" to "❤️", "me-id" to "👍"))
        assertTrue(store.insert(m))
        assertEquals(m, store.message("bob-id", false, "m1"))
        val plain = msg("m2")
        store.insert(plain)
        assertEquals(plain, store.message("bob-id", false, "m2"))
    }

    @Test fun aMessageIsFoundWhoeverWroteItAndCanBeChangedAndRemoved() = runBlocking {
        store.insert(msg("in")); store.insert(msg("out", outgoing = true))
        store.addDeliveries("out", listOf("bob-id"))
        assertEquals(false, store.find("bob-id", "in")?.outgoing)
        assertEquals(true, store.find("bob-id", "out")?.outgoing)
        assertNull(store.find("bob-id", "nothing"))
        assertTrue(store.update("bob-id", false, "in") { it.copy(body = "edited", editedAt = 5, deleted = false, reactions = mapOf("me-id" to "😂")) })
        val changed = store.message("bob-id", false, "in")!!
        assertEquals("edited", changed.body); assertEquals(5L, changed.editedAt); assertEquals(mapOf("me-id" to "😂"), changed.reactions)
        assertFalse(store.update("bob-id", false, "nothing") { it })
        assertTrue(store.delete("bob-id", true, "out"))
        assertFalse(store.delete("bob-id", true, "out"))
        assertEquals(emptyList(), store.deliveries("out"))
        assertEquals(listOf("in"), store.messages("bob-id").first().map { it.id })
    }

    @Test fun whatCarriesAChangeIsSentLikeAMessageButNeverShown() = runBlocking {
        store.insert(msg("m1"))
        store.insert(msg("c1", outgoing = true, kind = MsgKind.CHANGE, status = MsgStatus.PENDING))
        store.insert(msg("c2", outgoing = true, kind = MsgKind.CHANGE, status = MsgStatus.SENT))
        assertEquals(listOf("c1"), store.pendingOutgoing().map { it.id })
        assertEquals(listOf("c2"), store.sentUnconfirmed("bob-id").map { it.id })
        assertEquals(listOf("m1"), store.messages("bob-id").first().map { it.id })
        assertEquals("m1", store.chats().first().single().lastMessage?.id)
    }

    @Test fun starredMessagesOfAllChatsAreListedNewestFirst() = runBlocking {
        store.insert(msg("a").copy(starred = true)); store.insert(msg("b")); store.insert(msg("c", peer = "carol-id").copy(starred = true))
        assertEquals(listOf("c", "a"), store.starred().first().map { it.id })
        store.update("bob-id", false, "a") { it.copy(starred = false) }
        assertEquals(listOf("c"), store.starred().first().map { it.id })
    }
}
