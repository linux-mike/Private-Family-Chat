package app.familychat.android

import app.familychat.android.data.RoomMessageStore
import app.familychat.protocol.ContactCard
import app.familychat.protocol.Event
import app.familychat.protocol.Poll
import app.familychat.protocol.Share
import app.familychat.protocol.SharedLocation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Places, contacts, polls and events, and what people answered, as the phone's database keeps them. */
class ShareStoreTest {
    private val t = TestDb()
    private val db = t.open()
    private val store = RoomMessageStore(db)

    @After fun tearDown() { db.close(); t.delete() }

    @Test fun aMessageKeepsWhatItCarriesAndWhatPeopleAnswered() = runBlocking {
        val poll = msg("p1").copy(share = Share(poll = Poll("When?", listOf("Sat", "Sun"), multiple = false)), answers = mapOf("bob-id" to "1", "me-id" to "0"))
        val place = msg("l1").copy(share = Share(location = SharedLocation(48.137, 11.575, 12f, "Marienplatz", liveUntil = 9_000, map = "AAAA", at = 5_000)))
        val event = msg("e1").copy(share = Share(event = Event("Birthday", "Bring cake", 100_000, 200_000, "At home", cancelled = true)), answers = mapOf("bob-id" to "going"))
        val card = msg("c1").copy(share = Share(contact = ContactCard("Anna", listOf("+49 170 0000000"), listOf("anna@example.org"), "0f8fad5b-d9cb-469f-a165-70867728950e")))
        for (m in listOf(poll, place, event, card)) { assertTrue(store.insert(m)); assertEquals(m, store.message("bob-id", false, m.id)) }
        assertEquals(listOf(poll, place, event, card), store.messages("bob-id").first())
        val plain = msg("m2"); store.insert(plain)
        assertEquals(plain, store.message("bob-id", false, "m2"))
    }

    @Test fun anAnswerAndANewPositionChangeTheMessage() = runBlocking {
        store.insert(msg("p1").copy(share = Share(poll = Poll("When?", listOf("Sat", "Sun")))))
        assertTrue(store.update("bob-id", false, "p1") { it.copy(answers = it.answers + ("bob-id" to "0,1")) })
        assertEquals(mapOf("bob-id" to "0,1"), store.message("bob-id", false, "p1")!!.answers)
        assertTrue(store.update("bob-id", false, "p1") { it.copy(answers = it.answers - "bob-id") })
        assertEquals(emptyMap(), store.message("bob-id", false, "p1")!!.answers)
        store.insert(msg("l1").copy(share = Share(location = SharedLocation(1.0, 2.0, liveUntil = 9_000))))
        store.update("bob-id", false, "l1") { it.copy(share = Share(location = it.share!!.location!!.copy(lat = 3.0, lon = 4.0, at = 7))) }
        assertEquals(3.0, store.message("bob-id", false, "l1")!!.share!!.location!!.lat)
    }

    @Test fun theListShowsTheFirstLineOfItsWordsAndTheSearchFindsThem() = runBlocking {
        store.insert(msg("p1", body = "📊 Pizza or pasta?\n• Pizza\n• Pasta").copy(share = Share(poll = Poll("Pizza or pasta?", listOf("Pizza", "Pasta")))))
        assertEquals("p1", store.chats().first().single().lastMessage?.id)
        assertEquals(listOf("p1"), store.search("pasta").map { it.id })
    }
}
