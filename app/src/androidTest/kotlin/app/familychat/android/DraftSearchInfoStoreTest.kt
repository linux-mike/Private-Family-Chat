package app.familychat.android

import app.familychat.android.data.MemberReceipt
import app.familychat.android.data.RoomMessageStore
import app.familychat.core.msg.MsgKind
import app.familychat.core.msg.MsgStatus
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Unsent words, searching, and when a message was delivered and read, as the phone's database keeps them. */
class DraftSearchInfoStoreTest {
    private val t = TestDb()
    private val db = t.open()
    private var now = 1_000L
    private val store = RoomMessageStore(db) { now }

    @After fun tearDown() { db.close(); t.delete() }

    @Test fun unsentWordsAreKeptPerChatUntilThereAreNone() = runBlocking {
        assertEquals("", store.draft("bob-id"))
        store.setDraft("bob-id", "I was going to say")
        store.setDraft("g:fam", "for the group")
        assertEquals("I was going to say", store.draft("bob-id"))
        assertEquals(mapOf("bob-id" to "I was going to say", "g:fam" to "for the group"), store.drafts().first())
        store.setDraft("bob-id", "I was going to say more")
        assertEquals("I was going to say more", store.draft("bob-id"))
        store.setDraft("bob-id", "   ")
        assertEquals("", store.draft("bob-id"))
        assertEquals(setOf("g:fam"), store.drafts().first().keys)
    }

    @Test fun deletingAChatTakesItsUnsentWordsAlong() = runBlocking {
        store.insert(msg("m1")); store.setDraft("bob-id", "half a sentence"); store.setDraft("ann-id", "stays")
        store.deleteChat("bob-id")
        assertEquals(mapOf("ann-id" to "stays"), store.drafts().first())
    }

    @Test fun aSearchFindsWordsInAllChatsNewestFirstWhateverTheCase() = runBlocking {
        store.insert(msg("m1").copy(body = "Wir essen um SIEBEN"))
        store.insert(msg("m2", peer = "ann-id").copy(body = "até amanhã, mãe"))
        store.insert(msg("m3", outgoing = true).copy(body = "sieben ist gut"))
        store.insert(msg("m4").copy(body = "nothing of the kind"))
        store.insert(msg("m5").copy(body = "sieben, but deleted", deleted = true))
        store.insert(msg("c1", outgoing = true, kind = MsgKind.CHANGE, status = MsgStatus.SENT).copy(body = "{\"value\":\"sieben\"}"))
        assertEquals(listOf("m3", "m1"), store.search("Sieben").map { it.id })
        assertEquals(listOf("m2"), store.search("AMANHÃ").map { it.id })
        assertEquals(emptyList(), store.search("  "))
        assertEquals(listOf("m3"), store.search("sieben", limit = 1).map { it.id })
    }

    @Test fun aSearchReachesPastTheFirstThousandMessages() = runBlocking {
        store.insert(msg("old").copy(body = "the needle"))
        repeat(1100) { store.insert(msg("hay$it").copy(body = "hay")) }
        assertEquals(listOf("old"), store.search("needle").map { it.id })
    }

    @Test fun whenAMessageArrivedAndWasReadIsRemembered() = runBlocking {
        store.insert(msg("m1", outgoing = true, status = MsgStatus.SENT))
        assertEquals(null to null, store.info("m1")!!.let { it.deliveredAt to it.readAt })
        now = 2_000; assertTrue(store.setOutgoingStatus("m1", MsgStatus.DELIVERED))
        now = 3_000; assertTrue(store.setOutgoingStatus("m1", MsgStatus.READ))
        assertEquals(2_000L to 3_000L, store.info("m1")!!.let { it.deliveredAt to it.readAt })
        // editing or starring it later does not lose that
        assertTrue(store.update("bob-id", true, "m1") { it.copy(body = "edited", starred = true) })
        assertEquals(2_000L to 3_000L, store.info("m1")!!.let { it.deliveredAt to it.readAt })
        assertNull(store.info("no-such-message"))
    }

    @Test fun aMessageReadWithoutEverBeingSeenAsDeliveredArrivedThenAtTheLatest() = runBlocking {
        store.insert(msg("m1", outgoing = true, status = MsgStatus.SENT))
        now = 5_000; store.setOutgoingStatus("m1", MsgStatus.READ)
        assertEquals(5_000L to 5_000L, store.info("m1")!!.let { it.deliveredAt to it.readAt })
    }

    @Test fun inAGroupEveryMemberHasTheirOwnTimes() = runBlocking {
        store.insert(msg("g1", peer = "g:fam", outgoing = true, status = MsgStatus.SENT))
        store.addDeliveries("g1", listOf("ann-id", "bob-id"))
        now = 2_000; store.setDelivery("g1", "ann-id", MsgStatus.SENT); store.setDelivery("g1", "bob-id", MsgStatus.SENT)
        now = 3_000; store.setDelivery("g1", "ann-id", MsgStatus.DELIVERED)
        now = 4_000; store.setDelivery("g1", "ann-id", MsgStatus.READ)
        val info = assertNotNull(store.info("g1"))
        assertEquals(setOf(MemberReceipt("ann-id", MsgStatus.READ, 3_000, 4_000), MemberReceipt("bob-id", MsgStatus.SENT, null, null)), info.members.toSet())
    }

    @Test fun whoWatchesAGroupMessagesInfoSeesEveryReceiptComeIn() = runBlocking {
        store.insert(msg("g1", peer = "g:fam", outgoing = true, status = MsgStatus.SENT))
        store.addDeliveries("g1", listOf("ann-id", "bob-id", "cat-id"))
        for (who in listOf("ann-id", "bob-id", "cat-id")) store.setDelivery("g1", who, MsgStatus.SENT)
        val seen = store.infoFlow("g1")
        assertEquals(setOf(MsgStatus.SENT), seen.first()!!.members.map { it.status }.toSet())
        // one of three reads it: the message as a whole is not "read", and still the watcher must hear of it
        now = 7_000; store.setDelivery("g1", "ann-id", MsgStatus.READ)
        assertEquals(MemberReceipt("ann-id", MsgStatus.READ, 7_000, 7_000), seen.first()!!.members.single { it.userId == "ann-id" })
        assertNull(store.infoFlow("no-such-message").first())
    }

    @Test fun aSearchOverManyMessagesListsNoneTwice() = runBlocking {
        repeat(2100) { store.insert(msg("n$it").copy(body = if (it % 700 == 0) "needle $it" else "hay")) }
        assertEquals(listOf("n1400", "n700", "n0"), store.search("needle").map { it.id })
    }
}
