package app.familychat.e2e

import app.familychat.core.msg.ChatMessage
import app.familychat.core.msg.MessageAttachment
import app.familychat.core.msg.MsgStatus
import app.familychat.core.msg.OutgoingAttachment
import app.familychat.core.msg.TransferFailure
import app.familychat.core.msg.TransferState
import app.familychat.core.net.ConnState
import app.familychat.protocol.AttachmentKind
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Files too large for one request go up in pieces, and a transfer that breaks off goes on where it stopped. */
class LargeFileEndToEndTest {
    private val piece = 20_000
    private fun server(block: suspend TestServer.() -> Unit) = runBlocking { TestServer().use { it.block() } }
    private suspend fun TestClient.connected() = eventually { assertEquals(ConnState.CONNECTED, connection.state.value) }
    private fun TestClient.file(bytes: ByteArray): File = File(outbox, "f-${Random.nextInt(1_000_000)}").apply { writeBytes(bytes) }
    private val document = OutgoingAttachment(AttachmentKind.FILE, "application/zip", "holiday.zip")
    private suspend fun TestClient.sent(peer: TestClient): List<ChatMessage> = store.chat(peer.userId).filter { it.outgoing }
    private suspend fun TestClient.incoming(peer: TestClient): MessageAttachment =
        assertNotNull(store.chat(peer.userId).lastOrNull { !it.outgoing }?.attachment, "no message with a file has arrived")
    private fun TestClient.pieces() = requests.filter { it.startsWith("PUT /v1/media/uploads/") }
    private fun TestClient.begun() = requests.count { it == "POST /v1/media/uploads" }
    private fun TestServer.onTheirWay(): Int = db.tx { c -> c.createStatement().use { st -> st.executeQuery("SELECT count(*) FROM media_uploads").use { it.next(); it.getInt(1) } } }

    private suspend fun TestServer.pair(retryMs: Long = 60): Pair<TestClient, TestClient> {
        val a = client("A", retryIntervalMs = retryMs, uploadBackoffMs = { 0 }, pieceBytes = piece); val b = client("B", pieceBytes = piece)
        a.connected(); b.connected()
        return a to b
    }

    @Test fun `a file larger than one piece goes up in pieces and arrives byte for byte`() = server {
        val (a, b) = pair()
        val bytes = Random.nextBytes(150_000)
        val sent = a.engine.sendAttachment(b.userId, a.file(bytes), document)
        eventually { assertEquals(MsgStatus.DELIVERED, a.sent(b).single().status) }
        assertEquals(1, a.begun())
        assertTrue(a.pieces().size >= 8, "150 000 bytes in pieces of 20 000: ${a.pieces()}")
        assertTrue(a.requests.none { it == "POST /v1/media" }, "not in one request")
        assertEquals(0, onTheirWay(), "a finished upload is a stored file, nothing else")
        b.engine.download(a.userId, sent.id)
        eventually { assertContentEquals(bytes, File(assertNotNull(b.incoming(a).localPath)).readBytes()) }
        eventually { assertTrue(storedMedia().isEmpty(), "delivered, so the server keeps nothing") }
        assertTrue(a.transferDir.walkTopDown().none { it.isFile }, "nothing of the upload stays on the phone: ${a.transferDir.list()?.toList()}")
    }

    @Test fun `a small file still goes up in one request`() = server {
        val (a, b) = pair()
        a.engine.sendAttachment(b.userId, a.file(Random.nextBytes(piece / 2)), document)
        eventually { assertEquals(MsgStatus.DELIVERED, a.sent(b).single().status) }
        assertEquals(1, a.requests.count { it == "POST /v1/media" })
        assertEquals(0, a.begun())
    }

    @Test fun `an upload that breaks off goes on where it stopped`() = server {
        val (a, b) = pair()
        var broken = false
        a.beforeRequest = { line -> if (!broken && line.startsWith("PUT") && line.endsWith(" @${piece * 3}")) { broken = true; throw IOException("connection lost (test)") } }
        val bytes = Random.nextBytes(150_000)
        val sent = a.engine.sendAttachment(b.userId, a.file(bytes), document)
        eventually { assertEquals(MsgStatus.DELIVERED, a.sent(b).single().status) }
        assertTrue(broken)
        assertEquals(1, a.begun(), "the same upload is continued, not a new one begun")
        assertEquals(1, a.pieces().count { it.endsWith(" @0") }, "the beginning is sent once: ${a.pieces()}")
        assertEquals(2, a.pieces().count { it.endsWith(" @${piece * 3}") }, "only the piece that failed is sent again")
        b.engine.download(a.userId, sent.id)
        eventually { assertContentEquals(bytes, File(assertNotNull(b.incoming(a).localPath)).readBytes()) }
    }

    @Test fun `a piece whose answer was lost is not sent twice into the file`() = server {
        val (a, b) = pair()
        // The piece arrives, but the phone never hears so: it must ask where the file stands instead of sending blindly.
        var once = true
        val http = okhttp3.OkHttpClient()
        a.beforeRequest = { line ->
            if (once && line.startsWith("PUT") && line.endsWith(" @${piece * 2}")) {
                once = false
                val id = line.substringAfter("/uploads/").substringBefore(" ")
                val body = okhttp3.RequestBody.create(null, ByteArray(piece))   // some piece of the right length reaches the server
                http.newCall(okhttp3.Request.Builder().url("$url/v1/media/uploads/$id").header("Authorization", "Bearer ${a.account.authToken}")
                    .header("X-Fc-Offset", (piece * 2).toString()).put(body).build()).execute().close()
                throw IOException("answer lost (test)")
            }
        }
        val bytes = Random.nextBytes(150_000)
        val sent = a.engine.sendAttachment(b.userId, a.file(bytes), document)
        eventually { assertEquals(MsgStatus.DELIVERED, a.sent(b).single().status) }
        b.engine.download(a.userId, sent.id)
        // The bytes the test slipped in are wrong on purpose: the recipient must notice rather than keep a damaged file.
        eventually { assertEquals(TransferFailure.INVALID, b.incoming(a).failure) }
        assertEquals(1, a.pieces().count { it.endsWith(" @${piece * 2}") }, "it went on after the piece the server already had")
    }

    @Test fun `an upload goes on after the app was closed and opened again`() = server {
        val (a, b) = pair()
        a.beforeRequest = { line -> if (line.startsWith("PUT") && !line.endsWith(" @0") && !line.endsWith(" @$piece")) throw IOException("connection lost (test)") }
        val bytes = Random.nextBytes(150_000)
        val sent = a.engine.sendAttachment(b.userId, a.file(bytes), document)
        eventually { assertTrue(a.pieces().count { it.endsWith(" @${piece * 2}") } >= 1) }
        val again = a.reopened()
        again.connected()
        eventually { assertEquals(MsgStatus.DELIVERED, again.sent(b).single().status) }
        assertEquals(0, again.begun(), "the upload begun before is continued")
        assertTrue(again.pieces().none { it.endsWith(" @0") || it.endsWith(" @$piece") }, "what the server had is not sent again: ${again.pieces()}")
        b.engine.download(a.userId, sent.id)
        eventually { assertContentEquals(bytes, File(assertNotNull(b.incoming(a).localPath)).readBytes()) }
        assertTrue(again.transferDir.walkTopDown().none { it.isFile })
    }

    @Test fun `while a file goes up the phone knows how far it is`() = server {
        val (a, b) = pair()
        val seen = CopyOnWriteArrayList<Float>()
        val bytes = Random.nextBytes(150_000)
        val watcher = a.scope.launch { a.engine.progress.collect { all -> all.values.firstOrNull()?.let { seen += it } } }
        a.engine.sendAttachment(b.userId, a.file(bytes), document)
        eventually { assertEquals(MsgStatus.DELIVERED, a.sent(b).single().status) }
        watcher.cancel()
        assertTrue(seen.any { it > 0.2f && it < 0.9f }, "something between the beginning and the end: $seen")
        assertEquals(seen.sorted(), seen.toList(), "never backwards")
        assertTrue(a.engine.progress.value.isEmpty(), "nothing is shown once it is done")
    }

    @Test fun `a download that breaks off goes on where it stopped`() = server {
        val (a, b) = pair()
        val bytes = Random.nextBytes(300_000)
        val sent = a.engine.sendAttachment(b.userId, a.file(bytes), document)
        eventually { assertEquals(MsgStatus.DELIVERED, a.sent(b).single().status) }
        b.cutNextDownloadAfter = 120_000
        b.engine.download(a.userId, sent.id)
        eventually { assertEquals(1, b.requests.count { it.startsWith("GET /v1/media/") }); assertEquals(TransferState.NONE, b.incoming(a).transfer) }
        b.engine.download(a.userId, sent.id)
        eventually { assertContentEquals(bytes, File(assertNotNull(b.incoming(a).localPath)).readBytes()) }
        val second = b.requests.filter { it.startsWith("GET /v1/media/") }[1]
        assertTrue(second.substringAfter(" from ", "0").toLong() >= 100_000, "the second request asks for the rest only: $second")
        assertTrue(b.transferDir.walkTopDown().none { it.isFile })
    }

    @Test fun `a part kept on the phone that got damaged does not cost the file`() = server {
        val (a, b) = pair()
        val bytes = Random.nextBytes(300_000)
        val sent = a.engine.sendAttachment(b.userId, a.file(bytes), document)
        eventually { assertEquals(MsgStatus.DELIVERED, a.sent(b).single().status) }
        b.cutNextDownloadAfter = 120_000
        b.engine.download(a.userId, sent.id)
        eventually { assertEquals(1, b.requests.count { it.startsWith("GET /v1/media/") }); assertEquals(TransferState.NONE, b.incoming(a).transfer) }
        // The phone lost power while writing: the beginning it kept is not what the server sent.
        val part = b.transferDir.walkTopDown().single { it.isFile }
        part.writeBytes(part.readBytes().also { it[5_000] = (it[5_000] + 1).toByte() })
        b.engine.download(a.userId, sent.id)
        // The server still has the good file: it is fetched once more from the beginning instead of being given up.
        eventually { assertContentEquals(bytes, File(assertNotNull(b.incoming(a).localPath)).readBytes()) }
        assertEquals(TransferState.DONE, b.incoming(a).transfer)
        assertEquals(3, b.requests.count { it.startsWith("GET /v1/media/") }, "the rest, then everything once more: ${b.requests}")
        assertTrue(b.transferDir.walkTopDown().none { it.isFile })
    }

    @Test fun `a finish whose answer was lost does not send the file a second time`() = server {
        val (a, b) = pair()
        var once = true
        val http = okhttp3.OkHttpClient()
        a.beforeRequest = { line ->
            if (once && line.startsWith("POST") && line.endsWith("/finish")) {
                once = false
                // The request reaches the server; the phone never hears the answer.
                http.newCall(okhttp3.Request.Builder().url(url + line.substringAfter("POST ")).header("Authorization", "Bearer ${a.account.authToken}")
                    .post(okhttp3.RequestBody.create(null, ByteArray(0))).build()).execute().close()
                throw IOException("answer lost (test)")
            }
        }
        val bytes = Random.nextBytes(150_000)
        val sent = a.engine.sendAttachment(b.userId, a.file(bytes), document)
        eventually { assertEquals(MsgStatus.DELIVERED, a.sent(b).single().status) }
        assertEquals(1, a.requests.count { it == "POST /v1/media/uploads" }, "begun once: ${a.requests}")
        assertEquals(a.pieces().distinct().size, a.pieces().size, "no piece went twice: ${a.pieces()}")
        b.engine.download(a.userId, sent.id)
        eventually { assertContentEquals(bytes, File(assertNotNull(b.incoming(a).localPath)).readBytes()) }
    }

    @Test fun `files that load by themselves come two at a time, not all at once`() = server {
        val (a, b) = pair()
        val entered = java.util.concurrent.atomic.AtomicInteger()
        val gate = java.util.concurrent.CountDownLatch(1)
        b.beforeRequest = { line -> if (line.startsWith("GET /v1/media/")) { entered.incrementAndGet(); gate.await() } }
        val photo = OutgoingAttachment(AttachmentKind.IMAGE, "image/jpeg", null)
        try {
            repeat(6) { a.engine.sendAttachment(b.userId, a.file(Random.nextBytes(3_000)), photo) }
            eventually { assertEquals(6, b.store.chat(a.userId).count { !it.outgoing }) }
            eventually { assertEquals(2, entered.get()) }
            delay(400)
            assertEquals(2, entered.get(), "the others wait for their turn")
        } finally { gate.countDown() }
        eventually { assertTrue(b.store.chat(a.userId).all { it.attachment?.transfer == TransferState.DONE }) }
        assertEquals(6, entered.get())
    }

    @Test fun `deleting a message whose file is on its way stops the upload and frees the server`() = server {
        val (a, b) = pair()
        a.beforeRequest = { line -> if (line.startsWith("PUT") && !line.endsWith(" @0")) throw IOException("connection lost (test)") }
        val sent = a.engine.sendAttachment(b.userId, a.file(Random.nextBytes(150_000)), document)
        eventually { assertEquals(1, onTheirWay()) }
        a.engine.deleteForMe(b.userId, true, sent.id)
        a.beforeRequest = {}
        eventually { assertEquals(0, onTheirWay()) }
        eventually { assertTrue(a.transferDir.walkTopDown().none { it.isFile }) }
        assertTrue(storedMedia().isEmpty())
    }

    @Test fun `a server that keeps refusing the next piece does not keep the phone sending for ever`() = server {
        val a = client("A", retryIntervalMs = 40, uploadAttempts = 3, uploadBackoffMs = { 0 }, pieceBytes = piece); val b = client("B", pieceBytes = piece)
        a.connected(); b.connected()
        // After the first piece every further one is refused as "not where the file ends", and asking gives the same place again.
        a.fakeAnswer = { line ->
            when {
                line.startsWith("PUT /v1/media/uploads/") && a.pieces().size > 1 -> 409 to """{"code":"wrong_offset","message":"no"}"""
                line.startsWith("GET /v1/media/uploads/") -> 200 to """{"id":"${line.substringAfterLast('/')}","received":$piece}"""
                else -> null
            }
        }
        a.engine.sendAttachment(b.userId, a.file(Random.nextBytes(150_000)), document)
        eventually {
            val m = a.sent(b).single()
            assertEquals(MsgStatus.FAILED, m.status); assertEquals(TransferFailure.UPLOAD, m.attachment!!.failure)
        }
        val sentPieces = a.pieces().size
        assertTrue(sentPieces <= 12, "a few tries, each giving up after a few refusals: $sentPieces")
        delay(300)
        assertEquals(sentPieces, a.pieces().size, "given up means given up")
    }

    @Test fun `a server whose count of the file makes no sense is not believed`() = server {
        val a = client("A", retryIntervalMs = 40, uploadAttempts = 2, uploadBackoffMs = { 0 }, pieceBytes = piece); val b = client("B", pieceBytes = piece)
        a.connected(); b.connected()
        a.fakeAnswer = { line -> if (line.startsWith("PUT /v1/media/uploads/")) 200 to """{"id":"x","received":999999999}""" else null }
        a.engine.sendAttachment(b.userId, a.file(Random.nextBytes(150_000)), document)
        eventually {
            val m = a.sent(b).single()
            assertEquals(MsgStatus.FAILED, m.status); assertEquals(TransferFailure.UPLOAD, m.attachment!!.failure)
        }
        assertTrue(a.requests.none { it.endsWith("/finish") }, "nothing is called finished: ${a.requests.takeLast(5)}")
        assertTrue(b.store.chat(a.userId).isEmpty(), "and no message goes out with a file that is not there")
    }

    @Test fun `a file for which the phone has no room is not begun, and says why`() = server {
        val a = client("A", pieceBytes = piece, freeSpace = { 50_000 }); val b = client("B", pieceBytes = piece)
        a.connected(); b.connected()
        a.engine.sendAttachment(b.userId, a.file(Random.nextBytes(150_000)), document)
        eventually {
            val m = a.sent(b).single()
            assertEquals(MsgStatus.FAILED, m.status); assertEquals(TransferFailure.NO_SPACE, m.attachment!!.failure)
        }
        assertEquals(0, a.begun())
    }

    @Test fun `a file for which the receiving phone has no room waits, and says why`() = server {
        val a = client("A", pieceBytes = piece); val b = client("B", pieceBytes = piece, freeSpace = { 50_000 })
        a.connected(); b.connected()
        val sent = a.engine.sendAttachment(b.userId, a.file(Random.nextBytes(150_000)), document)
        eventually { assertEquals(MsgStatus.DELIVERED, a.sent(b).single().status) }
        b.engine.download(a.userId, sent.id)
        eventually { assertEquals(TransferFailure.NO_SPACE, b.incoming(a).failure) }
        assertEquals(TransferState.NONE, b.incoming(a).transfer, "it can be tried again once there is room")
        assertTrue(b.requests.none { it.startsWith("GET /v1/media/") })
        delay(50)
        assertEquals(1, storedMedia().size, "the server keeps it meanwhile")
    }
}
