package app.familychat.e2e

import app.familychat.core.crypto.AttachmentCipher
import app.familychat.core.crypto.PeerAddress
import app.familychat.core.msg.ChatMessage
import app.familychat.core.msg.EngineEvent
import app.familychat.core.msg.MessageAttachment
import app.familychat.core.msg.MsgKind
import app.familychat.core.msg.MsgStatus
import app.familychat.core.msg.OutgoingAttachment
import app.familychat.core.msg.TransferFailure
import app.familychat.core.msg.TransferState
import app.familychat.core.net.ConnState
import app.familychat.protocol.Attachment
import app.familychat.protocol.AttachmentKind
import app.familychat.protocol.ClientFrame
import app.familychat.protocol.Content
import app.familychat.protocol.b64
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import java.io.File
import java.util.UUID
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MediaEndToEndTest {
    private fun server(quota: Long = 50_000_000, block: suspend TestServer.() -> Unit) = runBlocking { TestServer(quota).use { it.block() } }
    private suspend fun TestClient.connected() = eventually { assertEquals(ConnState.CONNECTED, connection.state.value) }

    private fun TestClient.file(bytes: ByteArray, name: String = "f-${Random.nextInt(1_000_000)}"): File = File(outbox, name).apply { writeBytes(bytes) }
    private val photo = OutgoingAttachment(AttachmentKind.IMAGE, "image/jpeg", "beach.jpg", 1600, 1200, null, ByteArray(900) { 3 }.b64())
    private val document = OutgoingAttachment(AttachmentKind.FILE, "application/pdf", "invoice.pdf")

    private suspend fun TestClient.received(peer: TestClient): List<ChatMessage> = store.chat(peer.userId).filter { !it.outgoing }
    private suspend fun TestClient.sent(peer: TestClient): List<ChatMessage> = store.chat(peer.userId).filter { it.outgoing }
    private suspend fun TestClient.incomingAttachment(peer: TestClient): MessageAttachment = assertNotNull(received(peer).lastOrNull()?.attachment, "no message with a file has arrived")
    private fun TestClient.keptFiles(): List<File> = mediaDir.walkTopDown().filter { it.isFile }.toList()

    @Test fun `a photo arrives byte for byte with its details, and the ticks reach read`() = server {
        val a = client("A"); val b = client("B")
        a.connected(); b.connected()
        val bytes = Random.nextBytes(180_000)
        val sent = a.engine.sendAttachment(b.userId, a.file(bytes), photo, "at the beach")
        assertEquals(MsgStatus.PENDING, sent.status)
        eventually {
            val att = b.incomingAttachment(a)
            assertEquals(TransferState.DONE, att.transfer)
            assertContentEquals(bytes, File(assertNotNull(att.localPath)).readBytes())
        }
        val got = b.received(a).single()
        assertEquals("at the beach", got.body); assertEquals(sent.id, got.id); assertEquals(MsgKind.TEXT, got.kind)
        val att = assertNotNull(got.attachment)
        assertEquals(AttachmentKind.IMAGE, att.kind); assertEquals("image/jpeg", att.mime); assertEquals("beach.jpg", att.fileName)
        assertEquals(180_000, att.size); assertEquals(1600, att.width); assertEquals(1200, att.height); assertEquals(photo.preview, att.preview)
        assertTrue(File(att.localPath!!).canonicalPath.startsWith(b.mediaDir.canonicalPath + File.separator))
        assertTrue(att.localPath!!.endsWith(".jpg"))
        assertTrue(b.events.any { it is EngineEvent.AttachmentChanged && it.messageId == sent.id && !it.outgoing })

        eventually { assertEquals(MsgStatus.DELIVERED, a.sent(b).single().status) }
        val mine = assertNotNull(a.sent(b).single().attachment)
        assertEquals(TransferState.DONE, mine.transfer); assertNotNull(mine.mediaId)
        assertTrue(a.events.any { it is EngineEvent.AttachmentChanged && it.messageId == sent.id && it.outgoing })
        b.engine.markRead(a.userId)
        eventually { assertEquals(MsgStatus.READ, a.sent(b).single().status) }
        assertTrue(a.tempDir.listFiles().orEmpty().isEmpty() && b.tempDir.listFiles().orEmpty().isEmpty(), "scratch files were left behind")
    }

    @Test fun `a round video note arrives as one, and passed on it stays one`() = server {
        val a = client("A"); val b = client("B")
        a.connected(); b.connected()
        val note = OutgoingAttachment(AttachmentKind.VIDEO, "video/mp4", null, 480, 480, 9000, ByteArray(300) { 3 }.b64(), round = true)
        val sent = a.engine.sendAttachment(b.userId, a.file(Random.nextBytes(40_000)), note)
        assertEquals(true, sent.attachment!!.round)
        eventually { assertEquals(TransferState.DONE, b.incomingAttachment(a).transfer) }
        val got = assertNotNull(b.received(a).single().attachment)
        assertEquals(true, got.round); assertEquals(AttachmentKind.VIDEO, got.kind); assertEquals(9000, got.durationMs)
        // an ordinary video is none
        val plain = a.engine.sendAttachment(b.userId, a.file(Random.nextBytes(40_000)), note.copy(round = false))
        eventually { assertEquals(2, b.received(a).size) }
        assertEquals(false, b.received(a).first { it.id == plain.id }.attachment!!.round)
    }

    @Test fun `once the recipient has the file the server keeps nothing`() = server {
        val a = client("A"); val b = client("B")
        a.connected(); b.connected()
        a.engine.sendAttachment(b.userId, a.file(Random.nextBytes(50_000)), photo)
        eventually { assertEquals(TransferState.DONE, b.incomingAttachment(a).transfer) }
        eventually { assertTrue(storedMedia().isEmpty()) }
    }

    @Test fun `the server holds only bytes it cannot read`() = server {
        val a = client("A"); val b = client("B")
        a.connected(); b.connected(); b.engine.stop()
        val plain = "family holiday photograph ".repeat(4000).toByteArray()
        a.engine.sendAttachment(b.userId, a.file(plain), photo.copy(fileName = "secret-name.jpg"), "secret caption")
        eventually { assertEquals(MsgStatus.SENT, a.sent(b).single().status) }
        val blob = String(storedMedia().single().readBytes(), Charsets.ISO_8859_1)
        assertFalse(blob.contains("holiday")); assertFalse(blob.contains("secret-name")); assertFalse(blob.contains("image/jpeg"))
        assertEquals(AttachmentCipher.encryptedSize(plain.size.toLong()), storedMedia().single().length())
    }

    @Test fun `a file sent while offline goes out after reconnecting, uploaded exactly once`() = server {
        val a = client("A"); val b = client("B")
        a.connected(); b.connected()
        a.connection.stop()
        val bytes = Random.nextBytes(40_000)
        a.engine.sendAttachment(b.userId, a.file(bytes), document)
        delay(300)
        assertEquals(MsgStatus.PENDING, a.sent(b).single().status)
        assertTrue(storedMedia().isEmpty())
        a.connection.start()
        eventually { assertEquals(MsgStatus.DELIVERED, a.sent(b).single().status) }
        a.connection.dropForTest()   // a reconnect must not upload it again
        a.connected(); delay(300)
        assertEquals(1, storedMedia().size)
        assertEquals(1, b.received(a).size)
    }

    @Test fun `a document waits for a tap, then loads`() = server {
        val a = client("A"); val b = client("B")
        a.connected(); b.connected()
        val bytes = Random.nextBytes(70_000)
        val sent = a.engine.sendAttachment(b.userId, a.file(bytes), document)
        eventually { assertEquals(1, b.received(a).size) }
        delay(300)
        assertEquals(TransferState.NONE, b.incomingAttachment(a).transfer)
        assertNull(b.incomingAttachment(a).localPath)
        assertTrue(b.keptFiles().isEmpty())
        b.engine.download(a.userId, sent.id)
        val att = b.incomingAttachment(a)
        assertEquals(TransferState.DONE, att.transfer)
        assertContentEquals(bytes, File(att.localPath!!).readBytes())
        assertTrue(att.localPath!!.endsWith(".pdf"))
        b.engine.download(a.userId, sent.id)   // again: nothing to do, and no error although the server copy is gone
        assertEquals(TransferState.DONE, b.incomingAttachment(a).transfer)
    }

    @Test fun `a file changed on the server is refused and nothing of it is kept`() = server {
        val a = client("A"); val b = client("B")
        a.connected(); b.connected()
        val sent = a.engine.sendAttachment(b.userId, a.file(Random.nextBytes(30_000)), document)
        eventually { assertEquals(1, b.received(a).size) }
        val blob = storedMedia().single()
        blob.writeBytes(blob.readBytes().also { it[5000] = (it[5000].toInt() xor 1).toByte() })
        b.engine.download(a.userId, sent.id)
        val att = b.incomingAttachment(a)
        assertEquals(TransferState.FAILED, att.transfer); assertEquals(TransferFailure.INVALID, att.failure); assertNull(att.localPath)
        assertTrue(b.keptFiles().isEmpty()); assertTrue(b.tempDir.listFiles().orEmpty().isEmpty())
        b.engine.sendText(a.userId, "still talking"); eventually { assertEquals(listOf("still talking"), a.texts(b)) }
    }

    @Test fun `a file swapped for a much larger one is refused without being fetched whole`() = server {
        val a = client("A"); val b = client("B")
        a.connected(); b.connected()
        val sent = a.engine.sendAttachment(b.userId, a.file(Random.nextBytes(2_000)), document)
        eventually { assertEquals(1, b.received(a).size) }
        storedMedia().single().writeBytes(ByteArray(3_000_000))
        b.engine.download(a.userId, sent.id)
        assertEquals(TransferFailure.INVALID, b.incomingAttachment(a).failure)
        assertTrue(b.keptFiles().isEmpty()); assertTrue(b.tempDir.listFiles().orEmpty().isEmpty())
    }

    @Test fun `a file the server no longer has says so`() = server {
        val a = client("A"); val b = client("B")
        a.connected(); b.connected()
        val sent = a.engine.sendAttachment(b.userId, a.file(Random.nextBytes(2_000)), document)
        eventually { assertEquals(1, b.received(a).size) }
        storedMedia().single().delete()
        b.engine.download(a.userId, sent.id)
        val att = b.incomingAttachment(a)
        assertEquals(TransferState.FAILED, att.transfer); assertEquals(TransferFailure.EXPIRED, att.failure)
    }

    @Test fun `a file over the limit fails visibly and is never uploaded`() = server {
        val a = client("A", maxAttachmentBytes = 10_000); val b = client("B")
        a.connected(); b.connected()
        a.engine.sendAttachment(b.userId, a.file(ByteArray(10_001)), document)
        eventually { assertEquals(MsgStatus.FAILED, a.sent(b).single().status) }
        assertEquals(TransferFailure.TOO_LARGE, a.sent(b).single().attachment!!.failure)
        assertTrue(storedMedia().isEmpty()); assertTrue(b.received(a).isEmpty())
        a.engine.sendAttachment(b.userId, a.file(ByteArray(10_000)), document)
        eventually { assertEquals(1, b.received(a).size) }
    }

    @Test fun `a used-up storage allowance fails the message with that reason`() = server(quota = 60_000) {
        val a = client("A"); val b = client("B")
        a.connected(); b.connected()
        a.engine.sendAttachment(b.userId, a.file(ByteArray(40_000)), document)
        eventually { assertEquals(MsgStatus.DELIVERED, a.sent(b).first().status) }
        a.engine.sendAttachment(b.userId, a.file(ByteArray(40_000)), document)
        eventually { assertEquals(MsgStatus.FAILED, a.sent(b).last().status) }
        assertEquals(TransferFailure.QUOTA, a.sent(b).last().attachment!!.failure)
        assertEquals(1, b.received(a).size)
    }

    @Test fun `a file that vanished from the phone before sending fails visibly`() = server {
        val a = client("A"); val b = client("B")
        a.connected(); b.connected()
        a.connection.stop()
        val f = a.file(ByteArray(5000))
        a.engine.sendAttachment(b.userId, f, document)
        f.delete()
        a.connection.start()
        eventually { assertEquals(MsgStatus.FAILED, a.sent(b).single().status) }
        assertEquals(TransferFailure.MISSING, a.sent(b).single().attachment!!.failure)
    }

    /** Sends a hand-made message from [from] to [to], as a modified app could. */
    private suspend fun raw(from: TestClient, to: TestClient, content: Content) {
        val (type, ciphertext) = from.crypto.encrypt(PeerAddress(to.userId, 1), content)
        assertTrue(from.connection.send(ClientFrame.Send("raw-${UUID.randomUUID()}", to.userId, 1, type, ciphertext)))
    }

    @Test fun `details invented by a hostile sender are cleaned before they are stored`() = server {
        val a = client("A"); val b = client("B")
        a.connected(); b.connected()
        a.engine.sendText(b.userId, "hi"); eventually { assertEquals(1, b.received(a).size) }
        val evil = Attachment(UUID.randomUUID().toString(), AttachmentCipher.newKey().b64(), ByteArray(32).b64(), 5000, AttachmentKind.IMAGE,
            "text/html; <script>", "../../../../tmp/evil\u0000.sh", 9_999_999, -1, -5, ByteArray(20_000).b64())
        raw(a, b, Content.Text("evil-1", "look", 1, evil))
        eventually { assertEquals(2, b.received(a).size) }
        val att = b.incomingAttachment(a)
        assertEquals("application/octet-stream", att.mime); assertEquals("........tmpevil.sh", att.fileName)
        assertNull(att.width); assertNull(att.height); assertNull(att.durationMs); assertNull(att.preview)
        // It is an image under the size for automatic loading, so the phone tries, finds nothing, and says so.
        eventually { assertEquals(TransferFailure.EXPIRED, b.incomingAttachment(a).failure) }
        assertTrue(b.keptFiles().isEmpty())
    }

    @Test fun `an attachment that cannot be used at all leaves just the text`() = server {
        val a = client("A"); val b = client("B")
        a.connected(); b.connected()
        a.engine.sendText(b.userId, "hi"); eventually { assertEquals(1, b.received(a).size) }
        val broken = Attachment("../../etc/passwd", "AAAA", "AAAA", -4, AttachmentKind.FILE, "x/y")
        raw(a, b, Content.Text("broken-1", "caption survives", 1, broken))
        raw(a, b, Content.Text("broken-2", "", 2, broken))
        eventually { assertEquals(3, b.received(a).size) }
        val (withText, empty) = b.received(a).drop(1)
        assertEquals("caption survives", withText.body); assertNull(withText.attachment); assertEquals(MsgKind.TEXT, withText.kind)
        assertNull(empty.attachment); assertEquals(MsgKind.UNDECRYPTABLE, empty.kind)
    }

    @Test fun `a download cut short by a restart is offered again instead of spinning for ever`() = server {
        val a = client("A"); val b = client("B")
        a.connected(); b.connected()
        val sent = a.engine.sendAttachment(b.userId, a.file(Random.nextBytes(9_000)), document)
        eventually { assertEquals(1, b.received(a).size) }
        b.store.updateAttachment(a.userId, false, sent.id) { it.copy(transfer = TransferState.IN_PROGRESS) }   // as a killed app leaves it
        b.connection.dropForTest()
        eventually { assertEquals(TransferState.NONE, b.incomingAttachment(a).transfer) }
        b.engine.download(a.userId, sent.id)
        assertEquals(TransferState.DONE, b.incomingAttachment(a).transfer)
    }

    @Test fun `a photo that could not be fetched is fetched after the next reconnect`() = server {
        val a = client("A"); val b = client("B", deleteAfterDownload = false)
        a.connected(); b.connected()
        val bytes = Random.nextBytes(20_000)
        val sent = a.engine.sendAttachment(b.userId, a.file(bytes), photo)
        eventually { assertEquals(TransferState.DONE, b.incomingAttachment(a).transfer) }
        // As after a network failure half way: nothing on the phone, the file still on the server.
        File(b.incomingAttachment(a).localPath!!).delete()
        b.store.updateAttachment(a.userId, false, sent.id) { it.copy(transfer = TransferState.NONE, localPath = null) }
        b.connection.dropForTest()
        eventually {
            val att = b.incomingAttachment(a)
            assertEquals(TransferState.DONE, att.transfer)
            assertContentEquals(bytes, File(att.localPath!!).readBytes())
        }
        assertEquals(1, storedMedia().size, "this client was told to leave the server's copy alone")
    }

    @Test fun `a file passed straight back arrives intact without a second upload`() = server {
        val a = client("A"); val echo = client("Echo", deleteAfterDownload = false)
        a.connected(); echo.connected()
        val bytes = Random.nextBytes(25_000)
        a.engine.sendAttachment(echo.userId, a.file(bytes), document, "for you")
        eventually { assertEquals(1, echo.received(a).size) }
        echo.engine.forwardAttachment(a.userId, echo.incomingAttachment(a), "Echo: for you")
        eventually { assertEquals(1, a.received(echo).size) }
        val back = a.received(echo).single()
        assertEquals("Echo: for you", back.body); assertEquals("invoice.pdf", back.attachment!!.fileName)
        assertEquals(1, storedMedia().size)
        a.engine.download(echo.userId, back.id)
        assertContentEquals(bytes, File(a.incomingAttachment(echo).localPath!!).readBytes())
    }

    private fun TestClient.uploadStarts(id: String) = events.count { it is EngineEvent.AttachmentChanged && it.outgoing && it.messageId == id } // each try: started + ended

    @Test fun `an upload that keeps failing is given up after a few tries, and goes out when tried again by hand`() = server {
        val a = client("A", retryIntervalMs = 60, uploadAttempts = 3, uploadBackoffMs = { 0 }); val b = client("B")
        a.connected(); b.connected()
        breakMedia()
        val bytes = Random.nextBytes(30_000)
        val sent = a.engine.sendAttachment(b.userId, a.file(bytes), photo)
        eventually {
            val m = a.sent(b).single()
            assertEquals(MsgStatus.FAILED, m.status)
            assertEquals(TransferState.FAILED, m.attachment!!.transfer); assertEquals(TransferFailure.UPLOAD, m.attachment!!.failure)
        }
        val tries = a.uploadStarts(sent.id)
        delay(400)   // given up means given up: no further tries on its own
        assertEquals(tries, a.uploadStarts(sent.id))
        assertEquals(6, tries, "three tries, each a start and an end")
        assertTrue(a.tempDir.listFiles().isNullOrEmpty(), "no half-encrypted copies left behind")

        repairMedia()
        a.engine.retry(sent.id)
        eventually { assertContentEquals(bytes, File(assertNotNull(b.incomingAttachment(a).localPath)).readBytes()) }
        eventually { assertEquals(MsgStatus.DELIVERED, a.sent(b).single().status) }
    }

    @Test fun `after a failed upload the next try waits instead of starting over at once`() = server {
        val a = client("A", retryIntervalMs = 40, uploadAttempts = 5, uploadBackoffMs = { 60_000 }); val b = client("B")
        a.connected(); b.connected()
        breakMedia()
        val sent = a.engine.sendAttachment(b.userId, a.file(Random.nextBytes(30_000)), photo)
        eventually { assertEquals(2, a.uploadStarts(sent.id)) }
        delay(600)   // fifteen retry rounds pass
        assertEquals(2, a.uploadStarts(sent.id), "the file must not be sent again and again while the wait is running")
        assertEquals(MsgStatus.PENDING, a.sent(b).single().status)

        repairMedia()
        a.engine.retry(sent.id)   // trying by hand does not wait
        eventually { assertEquals(MsgStatus.DELIVERED, a.sent(b).single().status) }
    }
}
