package app.familychat.android

import app.familychat.core.msg.played
import app.familychat.android.data.ContactStore
import app.familychat.android.data.RoomMessageStore
import app.familychat.core.msg.MessageAttachment
import app.familychat.core.msg.MsgKind
import app.familychat.core.msg.TransferFailure
import app.familychat.core.msg.TransferState
import app.familychat.protocol.AttachmentKind
import app.familychat.core.msg.MsgStatus
import app.familychat.protocol.Member
import app.familychat.protocol.ReceiptKind
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RoomMessageStoreTest {
    private val t = TestDb()
    private val db = t.open()
    private val store = RoomMessageStore(db)

    @After
    fun tearDown() {
        db.close()
        t.delete()
    }

    @Test
    fun insertDedupesOnPeerDirectionAndId() = runBlocking {
        assertTrue(store.insert(msg("m1", body = "first")))
        assertFalse(store.insert(msg("m1", body = "duplicate")))
        // same id, other direction or other peer: a different message
        assertTrue(store.insert(msg("m1", outgoing = true)))
        assertTrue(store.insert(msg("m1", peer = "carol-id")))

        val bob = store.messages("bob-id").first()
        assertEquals(listOf("first", "body of m1"), bob.map { it.body })
        assertEquals(1, store.messages("carol-id").first().size)
    }

    @Test
    fun roundTripsEveryField() = runBlocking {
        val m = msg("m1", outgoing = true, status = MsgStatus.SENT, kind = MsgKind.SECURITY_CODE_CHANGED, body = "ä ö 😀", sentAt = 42)
            .copy(serverTimestamp = 99)
        store.insert(m)
        assertEquals(m, store.outgoing("m1"))
        assertEquals(m, store.messages("bob-id").first().single())
        val incoming = msg("m2")
        store.insert(incoming)
        assertEquals(incoming, store.messages("bob-id").first()[1])
        assertNull(store.outgoing("m2"), "outgoing() must not return incoming messages")
        assertNull(store.outgoing("nope"))
    }

    @Test
    fun aVoiceMessageKeepsTheShapeOfItsSoundAndWhoListened() = runBlocking {
        val wave = app.familychat.core.media.Waveform.encode(ByteArray(64) { (it * 3).toByte() })
        val voice = msg("v1").copy(body = "",
            attachment = app.familychat.core.msg.MessageAttachment(app.familychat.protocol.AttachmentKind.VOICE, "audio/mp4", null, 9000, durationMs = 7000, waveform = wave),
            answers = mapOf("me-id" to app.familychat.core.msg.PLAYED_MARK))
        store.insert(voice)
        val back = store.messages("bob-id").first().single()
        assertEquals(voice, back)
        assertEquals(wave, back.attachment!!.waveform)
        assertEquals(true, back.played("me-id")); assertEquals(false, back.played("bob-id"))
        // A photo keeps none.
        store.insert(msg("p1").copy(attachment = app.familychat.core.msg.MessageAttachment(app.familychat.protocol.AttachmentKind.IMAGE, "image/jpeg", null, 100)))
        assertNull(store.messages("bob-id").first().last().attachment!!.waveform)
    }

    @Test
    fun aMessageKeepsWhoItCallsByNameAndWhichAdminTookItBack() = runBlocking {
        val calling = msg("m1").copy(mentions = listOf("me-id", "all"))
        val taken = msg("m2").copy(body = "", deleted = true, deletedBy = "admin-id")
        store.insert(calling); store.insert(taken); store.insert(msg("m3"))
        val back = store.messages("bob-id").first()
        assertEquals(listOf(calling, taken, msg("m3")), back)
        assertEquals(listOf("me-id", "all"), back[0].mentions); assertEquals("admin-id", back[1].deletedBy)
        assertEquals(emptyList(), back[2].mentions); assertNull(back[2].deletedBy)
    }

    @Test
    fun aMessageFromBeforeKeepsWhoPassedItOnAndTheLastOnesToReadAreFound() = runBlocking {
        val old = msg("m1").copy(sharedBy = "anna-id", senderUserId = "ben-id")
        store.insert(old); store.insert(msg("m2").copy(body = "", deleted = true)); store.insert(msg("m3")); store.insert(msg("m4", outgoing = true))
        assertEquals("anna-id", store.messages("bob-id").first()[0].sharedBy)
        assertNull(store.messages("bob-id").first()[2].sharedBy)
        // what there is to read, the oldest first: not what was taken back, not more than asked for, not from before
        assertEquals(listOf("m1", "m3", "m4"), store.lastWritten("bob-id", 0, 10).map { it.id })
        assertEquals(listOf("m3", "m4"), store.lastWritten("bob-id", 0, 2).map { it.id })
        assertEquals(emptyList(), store.lastWritten("bob-id", Long.MAX_VALUE, 10))
        assertEquals(emptyList(), store.lastWritten("someone-else", 0, 10))
    }

    @Test
    fun outgoingStatusNeverMovesBackwards() = runBlocking {
        store.insert(msg("m1", outgoing = true))
        assertTrue(store.setOutgoingStatus("m1", MsgStatus.SENT))
        assertFalse(store.setOutgoingStatus("m1", MsgStatus.SENT))
        assertTrue(store.setOutgoingStatus("m1", MsgStatus.READ))
        assertFalse(store.setOutgoingStatus("m1", MsgStatus.DELIVERED))
        assertFalse(store.setOutgoingStatus("m1", MsgStatus.SENT))
        assertFalse(store.setOutgoingStatus("m1", MsgStatus.FAILED))
        assertFalse(store.setOutgoingStatus("m1", MsgStatus.PENDING))
        assertEquals(MsgStatus.READ, store.outgoing("m1")!!.status)

        store.insert(msg("m2", outgoing = true))
        assertTrue(store.setOutgoingStatus("m2", MsgStatus.FAILED))
        assertFalse(store.setOutgoingStatus("m2", MsgStatus.SENT))
        assertTrue(store.setOutgoingStatus("m2", MsgStatus.PENDING))
        assertEquals(MsgStatus.PENDING, store.outgoing("m2")!!.status)
        assertTrue(store.setOutgoingStatus("m2", MsgStatus.DELIVERED))

        assertFalse(store.setOutgoingStatus("unknown", MsgStatus.SENT))
        // an incoming message with the same id is never touched
        store.insert(msg("m3"))
        assertFalse(store.setOutgoingStatus("m3", MsgStatus.SENT))
        assertEquals(MsgStatus.RECEIVED, store.messages("bob-id").first().single { it.id == "m3" }.status)
    }

    @Test
    fun markIncomingReadReturnsTheIdsOnce() = runBlocking {
        store.insert(msg("in1"))
        store.insert(msg("in2"))
        store.insert(msg("bad", kind = MsgKind.UNDECRYPTABLE))
        store.insert(msg("notice", kind = MsgKind.SECURITY_CODE_CHANGED))
        store.insert(msg("out1", outgoing = true))
        store.insert(msg("other", peer = "carol-id"))

        assertEquals(listOf("in1", "in2"), store.markIncomingRead("bob-id").map { it.id })
        assertEquals(emptyList(), store.markIncomingRead("bob-id"))

        val all = store.messages("bob-id").first().associateBy { it.id }
        assertEquals(MsgStatus.RECEIVED_READ, all.getValue("in1").status)
        assertEquals(MsgStatus.RECEIVED_READ, all.getValue("in2").status)
        assertEquals(MsgStatus.RECEIVED, all.getValue("bad").status)
        assertEquals(MsgStatus.PENDING, all.getValue("out1").status)
        assertEquals(MsgStatus.RECEIVED, store.messages("carol-id").first().single().status)

        store.insert(msg("in3"))
        assertEquals(listOf("in3"), store.markIncomingRead("bob-id").map { it.id })
    }

    @Test
    fun receiptsAreQueuedListedInOrderAndCleared() = runBlocking {
        assertEquals(emptyList(), store.pendingReceipts())
        store.enqueueReceipt("bob-id", ReceiptKind.DELIVERED, listOf("a"))
        store.enqueueReceipt("carol-id", ReceiptKind.READ, listOf("b", "c,with\"odd chars", "d"))
        store.enqueueReceipt("bob-id", ReceiptKind.READ, emptyList())

        val pending = store.pendingReceipts()
        assertEquals(3, pending.size)
        assertEquals(3, pending.map { it.id }.toSet().size)
        assertEquals(listOf("bob-id", "carol-id", "bob-id"), pending.map { it.peerUserId })
        assertEquals(listOf(ReceiptKind.DELIVERED, ReceiptKind.READ, ReceiptKind.READ), pending.map { it.kind })
        assertEquals(listOf("b", "c,with\"odd chars", "d"), pending[1].messageIds)
        assertEquals(emptyList(), pending[2].messageIds)

        store.clearReceipt(pending[1].id)
        store.clearReceipt("unknown-id")
        assertEquals(listOf(pending[0], pending[2]), store.pendingReceipts())
    }

    @Test
    fun pendingOutgoingAndSentUnconfirmedOnlyReturnMatchingTextMessagesOldestFirst() = runBlocking {
        store.insert(msg("p1", outgoing = true, sentAt = 300)) // inserted first but "sent" later: insertion order wins
        store.insert(msg("in", outgoing = false))
        store.insert(msg("notice", outgoing = true, kind = MsgKind.SECURITY_CODE_CHANGED))
        store.insert(msg("s1", outgoing = true, status = MsgStatus.SENT))
        store.insert(msg("p2", peer = "carol-id", outgoing = true, sentAt = 100))
        store.insert(msg("s2", outgoing = true, status = MsgStatus.SENT))
        store.insert(msg("s3", peer = "carol-id", outgoing = true, status = MsgStatus.SENT))
        store.insert(msg("d1", outgoing = true, status = MsgStatus.DELIVERED))
        store.insert(msg("f1", outgoing = true, status = MsgStatus.FAILED))
        store.insert(msg("s4", outgoing = true, status = MsgStatus.SENT))

        assertEquals(listOf("p1", "p2"), store.pendingOutgoing().map { it.id })
        assertEquals(listOf("s1", "s2", "s4"), store.sentUnconfirmed("bob-id").map { it.id })
        assertEquals(listOf("s3"), store.sentUnconfirmed("carol-id").map { it.id })
        // like the in-memory store: the limit keeps the newest ones, still oldest first
        assertEquals(listOf("s2", "s4"), store.sentUnconfirmed("bob-id", limit = 2).map { it.id })
        assertEquals(emptyList(), store.sentUnconfirmed("nobody"))

        store.setOutgoingStatus("s1", MsgStatus.DELIVERED)
        store.setOutgoingStatus("p1", MsgStatus.SENT)
        assertEquals(listOf("p2"), store.pendingOutgoing().map { it.id })
        assertEquals(listOf("p1", "s2", "s4"), store.sentUnconfirmed("bob-id").map { it.id })
    }

    @Test
    fun chatsShowUnreadCountAndAreOrderedByLastActivity() = runBlocking {
        ContactStore(db).replaceAll(
            listOf(Member("bob-id", "Bob", "", 3, false), Member("carol-id", "Carol", "", 0, true)),
            selfUserId = "me-id",
        )
        assertEquals(emptyList(), store.chats().first())

        store.insert(msg("b1", peer = "bob-id", sentAt = 9_000)) // sentAt is the sender's clock; it does not decide the order
        store.insert(msg("b2", peer = "bob-id"))
        store.insert(msg("bx", peer = "bob-id", kind = MsgKind.UNDECRYPTABLE))
        store.insert(msg("c1", peer = "carol-id", sentAt = 1_000))
        store.insert(msg("z1", peer = "stranger-id", outgoing = true, sentAt = 1))

        var chats = store.chats().first()
        assertEquals(listOf("stranger-id", "carol-id", "bob-id"), chats.map { it.peerUserId })
        assertEquals(listOf("Unknown", "Carol", "Bob"), chats.map { it.displayName })
        assertEquals(listOf(0, 1, 2), chats.map { it.unreadCount })
        assertEquals(listOf("z1", "c1", "bx"), chats.map { it.lastMessage?.id })
        assertEquals(3, chats[2].avatarVersion)
        assertFalse(chats[2].removed)
        assertTrue(chats[0].lastMessage!!.outgoing)

        // new activity moves a chat to the top
        store.insert(msg("b3", peer = "bob-id", outgoing = true))
        chats = store.chats().first()
        assertEquals(listOf("bob-id", "stranger-id", "carol-id"), chats.map { it.peerUserId })
        assertEquals(2, chats[0].unreadCount)
        assertEquals("b3", chats[0].lastMessage?.id)

        store.markIncomingRead("bob-id")
        chats = store.chats().first()
        assertEquals(listOf(0, 0, 1), chats.map { it.unreadCount })

        // a member who left keeps their chat, flagged as removed
        ContactStore(db).replaceAll(listOf(Member("carol-id", "Carol", "", 0, true)), selfUserId = "me-id")
        chats = store.chats().first()
        assertEquals("Bob", chats[0].displayName)
        assertTrue(chats[0].removed)

        store.deleteChat("bob-id")
        chats = store.chats().first()
        assertEquals(listOf("stranger-id", "carol-id"), chats.map { it.peerUserId })
        assertEquals(emptyList(), store.messages("bob-id").first())
        assertNull(ContactStore(db).get("bob-id"), "a removed contact disappears with its last message")
        assertEquals(1, store.messages("carol-id").first().size)
    }

    @Test
    fun messagesFlowEmitsAgainWhenAMessageArrives() = runBlocking {
        val seen = java.util.concurrent.LinkedBlockingQueue<List<String>>()
        val job = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).launch {
            store.messages("bob-id").collect { list -> seen += list.map { it.id } }
        }
        try {
            assertEquals(emptyList(), seen.poll(5, java.util.concurrent.TimeUnit.SECONDS))
            store.insert(msg("m1"))
            var last: List<String>? = null
            while (last != listOf("m1")) last = seen.poll(5, java.util.concurrent.TimeUnit.SECONDS) ?: throw AssertionError("no emission")
        } finally {
            job.cancel()
        }
    }

    private val photo = MessageAttachment(
        AttachmentKind.IMAGE, "image/jpeg", "beach.jpg", 123_456, 1600, 1200, 9_000, "cHJldmlldw==",
        "media-1", "a2V5", "ZGlnZXN0", "/data/x/1.jpg", TransferState.DONE, TransferFailure.EXPIRED,
    )

    @Test
    fun attachmentRoundTripsEveryField() = runBlocking {
        val m = msg("p1", outgoing = true).copy(attachment = photo)
        assertTrue(store.insert(m))
        assertEquals(m, store.messages("bob-id").first().single())
        assertEquals(m, store.outgoing("p1"))
        assertEquals(m, store.message("bob-id", true, "p1"))
        assertNull(store.message("bob-id", false, "p1"))
        // a message without a file still has none
        store.insert(msg("t1"))
        assertNull(store.message("bob-id", false, "t1")!!.attachment)
        // the minimum a received file has
        val bare = msg("p2").copy(attachment = MessageAttachment(AttachmentKind.FILE, "application/pdf", size = 0))
        store.insert(bare)
        assertEquals(bare, store.message("bob-id", false, "p2"))
    }

    @Test
    fun updateAttachmentChangesOnlyThatMessage() = runBlocking {
        store.insert(msg("p1").copy(attachment = photo))
        store.insert(msg("p1", outgoing = true).copy(attachment = photo))
        store.insert(msg("t1"))
        assertTrue(store.updateAttachment("bob-id", false, "p1") { it.copy(transfer = TransferState.FAILED, localPath = null) })
        assertEquals(TransferState.FAILED, store.message("bob-id", false, "p1")!!.attachment!!.transfer)
        assertNull(store.message("bob-id", false, "p1")!!.attachment!!.localPath)
        assertEquals(photo, store.message("bob-id", true, "p1")!!.attachment)
        assertFalse(store.updateAttachment("bob-id", false, "t1") { it }, "a message without a file has nothing to update")
        assertFalse(store.updateAttachment("bob-id", false, "nope") { it })
        assertEquals("body of t1", store.message("bob-id", false, "t1")!!.body)
    }

    @Test
    fun incompleteDownloadsAreIncomingFilesNotYetHereAndNotFinallyFailed() = runBlocking {
        val waiting = photo.copy(localPath = null, transfer = TransferState.NONE, failure = null)
        store.insert(msg("a").copy(attachment = waiting))
        store.insert(msg("b").copy(attachment = waiting.copy(transfer = TransferState.IN_PROGRESS)))
        store.insert(msg("c").copy(attachment = waiting.copy(transfer = TransferState.FAILED)))
        store.insert(msg("d").copy(attachment = photo))
        store.insert(msg("e", outgoing = true).copy(attachment = waiting))
        store.insert(msg("f"))
        assertEquals(listOf("a", "b"), store.incompleteDownloads().map { it.id })
    }

    @Test
    fun pendingOutgoingIncludesMessagesWithFiles() = runBlocking {
        store.insert(msg("p1", outgoing = true).copy(attachment = photo.copy(mediaId = null)))
        assertEquals(photo.copy(mediaId = null), store.pendingOutgoing().single().attachment)
    }

    @Test
    fun mediaListsTheChatsFilesNewestFirstAndLocalFilesTheirPaths() = runBlocking {
        store.insert(msg("t1"))
        store.insert(msg("p1").copy(attachment = photo.copy(localPath = "/data/x/1.jpg")))
        store.insert(msg("p2", outgoing = true).copy(attachment = photo.copy(localPath = "/data/x/2.jpg")))
        store.insert(msg("p3").copy(attachment = photo.copy(localPath = null)))
        store.insert(msg("p9", peer = "carol-id").copy(attachment = photo.copy(localPath = "/data/x/9.jpg")))
        assertEquals(listOf("p3", "p2", "p1"), store.media("bob-id").first().map { it.id })
        assertEquals(setOf("/data/x/1.jpg", "/data/x/2.jpg"), store.localFiles("bob-id").toSet())
    }
}
