package app.familychat.server

import app.familychat.protocol.ApiError
import app.familychat.protocol.UploadStart
import app.familychat.protocol.UploadState
import io.ktor.client.call.body
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.util.UUID
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Large files go up in pieces, so that a connection that drops costs one piece and not the whole file. */
class MediaUploadsTest {
    private fun filesIn(dir: String) = File(dir).walkTopDown().filter { it.isFile }.toList()

    private suspend fun Harness.start(token: String, size: Long, readers: Int = 1): HttpResponse =
        http.post("/v1/media/uploads") { auth(token); contentType(ContentType.Application.Json); setBody(UploadStart(size, readers)) }

    private suspend fun Harness.piece(token: String, id: String, offset: Long, bytes: ByteArray): HttpResponse =
        http.put("/v1/media/uploads/$id") { auth(token); header("X-Fc-Offset", offset.toString()); setBody(bytes) }

    private suspend fun Harness.finish(token: String, id: String): HttpResponse = http.post("/v1/media/uploads/$id/finish") { auth(token) }

    @Test fun `a file sent in pieces arrives as the same bytes`() = withApp { h ->
        with(h) {
            val a = join("A"); val b = join("B")
            val blob = Random.nextBytes(10_000)
            val begun = start(a.authToken, 10_000)
            assertEquals(HttpStatusCode.OK, begun.status)
            val up = begun.body<UploadState>()
            assertEquals(0, up.received)
            assertEquals(4000, piece(a.authToken, up.id, 0, blob.copyOfRange(0, 4000)).body<UploadState>().received)
            assertEquals(8000, piece(a.authToken, up.id, 4000, blob.copyOfRange(4000, 8000)).body<UploadState>().received)
            assertEquals(8000, http.get("/v1/media/uploads/${up.id}") { auth(a.authToken) }.body<UploadState>().received)
            assertEquals(10_000, piece(a.authToken, up.id, 8000, blob.copyOfRange(8000, 10_000)).body<UploadState>().received)
            val done = finish(a.authToken, up.id)
            assertEquals(HttpStatusCode.OK, done.status)
            val id = done.body<JsonObject>()["id"]!!.jsonPrimitive.content
            assertContentEquals(blob, http.get("/v1/media/$id") { auth(b.authToken) }.body<ByteArray>())
            assertEquals(10_000, deps.media.usedBy(UUID.fromString(a.userId)), "counted once, not as upload and as file")
            // The upload itself is over: it answers as complete (for a phone that missed the answer) and takes nothing more.
            assertEquals(10_000, http.get("/v1/media/uploads/${up.id}") { auth(a.authToken) }.body<UploadState>().received)
            assertEquals(HttpStatusCode.NotFound, piece(a.authToken, up.id, 10_000, ByteArray(1)).status)
            assertEquals(1, filesIn(deps.config.mediaDir).size, "one file, and no rest of the upload")
        }
    }

    @Test fun `a piece at the wrong place is refused, and the state says where to go on`() = withApp { h ->
        with(h) {
            val a = join("A")
            val up = start(a.authToken, 3000).body<UploadState>()
            assertEquals(HttpStatusCode.OK, piece(a.authToken, up.id, 0, ByteArray(1000) { 1 }).status)
            // the answer to the first piece was lost on the way, so the phone sends it again
            val again = piece(a.authToken, up.id, 0, ByteArray(1000) { 1 })
            assertEquals(HttpStatusCode.Conflict, again.status)
            assertEquals("wrong_offset", again.body<ApiError>().code)
            val ahead = piece(a.authToken, up.id, 2000, ByteArray(1000))
            assertEquals(HttpStatusCode.Conflict, ahead.status)
            assertEquals(1000, http.get("/v1/media/uploads/${up.id}") { auth(a.authToken) }.body<UploadState>().received)
        }
    }

    @Test fun `a file cannot be finished before all of it is there`() = withApp { h ->
        with(h) {
            val a = join("A")
            val up = start(a.authToken, 3000).body<UploadState>()
            piece(a.authToken, up.id, 0, ByteArray(1000))
            val r = finish(a.authToken, up.id)
            assertEquals(HttpStatusCode.Conflict, r.status)
            assertEquals("incomplete", r.body<ApiError>().code)
            assertEquals(1000, http.get("/v1/media/uploads/${up.id}") { auth(a.authToken) }.body<UploadState>().received, "and it can still go on")
        }
    }

    @Test fun `a piece that would make the file longer than announced is refused`() = withApp { h ->
        with(h) {
            val a = join("A")
            val up = start(a.authToken, 1500).body<UploadState>()
            piece(a.authToken, up.id, 0, ByteArray(1000))
            val r = piece(a.authToken, up.id, 1000, ByteArray(501))
            assertEquals(HttpStatusCode.PayloadTooLarge, r.status)
            assertEquals(1000, http.get("/v1/media/uploads/${up.id}") { auth(a.authToken) }.body<UploadState>().received)
        }
    }

    @Test fun `an upload belongs to the member who began it`() = withApp { h ->
        with(h) {
            val a = join("A"); val b = join("B")
            val up = start(a.authToken, 1000).body<UploadState>()
            assertEquals(HttpStatusCode.Unauthorized, http.get("/v1/media/uploads/${up.id}").status)
            assertEquals(HttpStatusCode.NotFound, http.get("/v1/media/uploads/${up.id}") { auth(b.authToken) }.status)
            assertEquals(HttpStatusCode.NotFound, piece(b.authToken, up.id, 0, ByteArray(1000)).status)
            assertEquals(HttpStatusCode.NotFound, finish(b.authToken, up.id).status)
            assertEquals(HttpStatusCode.OK, http.delete("/v1/media/uploads/${up.id}") { auth(b.authToken) }.status, "deleting says nothing about what exists")
            assertEquals(HttpStatusCode.OK, http.get("/v1/media/uploads/${up.id}") { auth(a.authToken) }.status)
            assertEquals(HttpStatusCode.NotFound, http.get("/v1/media/uploads/not-an-id") { auth(a.authToken) }.status)
        }
    }

    @Test fun `a file over the limit cannot even be begun`() {
        val config = TestDb.config(maxMediaBytes = 1000)
        withApp(config = config) { h ->
            with(h) {
                val a = join("A")
                val r = start(a.authToken, 1001)
                assertEquals(HttpStatusCode.PayloadTooLarge, r.status)
                assertEquals("too_large", r.body<ApiError>().code)
                assertEquals(HttpStatusCode.BadRequest, start(a.authToken, 0).status)
                assertEquals(HttpStatusCode.BadRequest, start(a.authToken, 500, readers = 0).status)
                assertEquals(HttpStatusCode.OK, start(a.authToken, 1000).status)
            }
        }
    }

    @Test fun `files may be larger than what one request may carry`() {
        val config = TestDb.config(maxMediaBytes = 5000, maxPostBytes = 1000)
        withApp(config = config) { h ->
            with(h) {
                val a = join("A")
                assertEquals(HttpStatusCode.PayloadTooLarge, http.post("/v1/media") { auth(a.authToken); setBody(ByteArray(1001)) }.status)
                val up = start(a.authToken, 3000).body<UploadState>()
                assertEquals(HttpStatusCode.PayloadTooLarge, piece(a.authToken, up.id, 0, ByteArray(1001)).status, "nor may a piece")
                for (i in 0 until 3) assertEquals(HttpStatusCode.OK, piece(a.authToken, up.id, i * 1000L, ByteArray(1000)).status)
                assertEquals(HttpStatusCode.OK, finish(a.authToken, up.id).status)
            }
        }
    }

    @Test fun `what is on its way counts against the allowance`() {
        val config = TestDb.config(mediaQuotaBytes = 1500)
        withApp(config = config) { h ->
            with(h) {
                val a = join("A")
                val up = start(a.authToken, 1000).body<UploadState>()
                val second = start(a.authToken, 1000)
                assertEquals(HttpStatusCode.PayloadTooLarge, second.status)
                assertEquals("quota_exceeded", second.body<ApiError>().code)
                assertEquals("quota_exceeded", http.post("/v1/media") { auth(a.authToken); setBody(ByteArray(1000)) }.body<ApiError>().code)
                // given up: the place is free again, and nothing is left on the disk
                piece(a.authToken, up.id, 0, ByteArray(400))
                assertEquals(HttpStatusCode.OK, http.delete("/v1/media/uploads/${up.id}") { auth(a.authToken) }.status)
                assertTrue(filesIn(config.mediaDir).isEmpty())
                assertEquals(HttpStatusCode.OK, start(a.authToken, 1000).status)
            }
        }
    }

    @Test fun `when the disk is nearly full an upload cannot be begun`() {
        val config = TestDb.config(mediaReserveBytes = Long.MAX_VALUE / 4)
        withApp(config = config) { h ->
            with(h) {
                val a = join("A")
                val r = start(a.authToken, 1000)
                assertEquals(HttpStatusCode.InsufficientStorage, r.status)
                assertEquals("storage_full", r.body<ApiError>().code)
                assertEquals(0, deps.media.usedBy(UUID.fromString(a.userId)))
            }
        }
    }

    @Test fun `an upload nobody continued is cleared away after a day`() {
        val config = TestDb.config()
        withApp(config = config) { h ->
            with(h) {
                val a = join("A")
                val old = start(a.authToken, 3000).body<UploadState>()
                piece(a.authToken, old.id, 0, ByteArray(1000))
                val fresh = start(a.authToken, 3000).body<UploadState>()
                piece(a.authToken, fresh.id, 0, ByteArray(2000))
                filesIn(config.mediaDir).single { it.length() == 1000L }.setLastModified(System.currentTimeMillis() - 25L * 3600 * 1000)
                deps.db.tx { c -> c.prepareStatement("UPDATE media_uploads SET created_at = now() - interval '25 hours' WHERE id = ?").use { it.setObject(1, UUID.fromString(old.id)); it.executeUpdate() } }
                deps.media.purgeOlderThan(30)
                assertEquals(HttpStatusCode.NotFound, http.get("/v1/media/uploads/${old.id}") { auth(a.authToken) }.status)
                assertEquals(2000, http.get("/v1/media/uploads/${fresh.id}") { auth(a.authToken) }.body<UploadState>().received)
                assertEquals(listOf(2000L), filesIn(config.mediaDir).map { it.length() })
                assertEquals(3000, deps.media.usedBy(UUID.fromString(a.userId)))
            }
        }
    }

    @Test fun `an upload begun long ago but still moving is left alone`() {
        val config = TestDb.config()
        withApp(config = config) { h ->
            with(h) {
                val a = join("A")
                val up = start(a.authToken, 3000).body<UploadState>()
                piece(a.authToken, up.id, 0, ByteArray(1000))
                deps.db.tx { c -> c.prepareStatement("UPDATE media_uploads SET created_at = now() - interval '25 hours' WHERE id = ?").use { it.setObject(1, UUID.fromString(up.id)); it.executeUpdate() } }
                deps.media.purgeOlderThan(30)
                assertEquals(1000, http.get("/v1/media/uploads/${up.id}") { auth(a.authToken) }.body<UploadState>().received)
            }
        }
    }

    @Test fun `the rest of a file can be fetched without the beginning`() = withApp { h ->
        with(h) {
            val a = join("A")
            val blob = Random.nextBytes(5000)
            val id = http.post("/v1/media") { auth(a.authToken); setBody(blob) }.body<JsonObject>()["id"]!!.jsonPrimitive.content
            val rest = http.get("/v1/media/$id") { auth(a.authToken); header("Range", "bytes=3000-") }
            assertEquals(HttpStatusCode.PartialContent, rest.status)
            assertContentEquals(blob.copyOfRange(3000, 5000), rest.body<ByteArray>())
            assertEquals("bytes 3000-4999/5000", rest.headers["Content-Range"])
        }
    }

    /** A stream that stops after its first byte until it is let go: an upload on a very slow connection. */
    private class Slow(private val bytes: ByteArray) : java.io.InputStream() {
        val started = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        private var pos = 0
        override fun read(): Int {
            if (pos == 1) { started.countDown(); release.await() }
            return if (pos < bytes.size) bytes[pos++].toInt() and 0xFF else -1
        }
    }
    private val sec = java.util.concurrent.TimeUnit.SECONDS

    @Test fun `while a piece is being written a second one for the same file is turned away instead of waiting`() = withApp { h ->
        val a = UUID.fromString(h.join("A").userId)
        val media = h.deps.media
        val id = media.begin(a, 1000)
        val slow = Slow(ByteArray(400))
        val pool = java.util.concurrent.Executors.newFixedThreadPool(2)
        try {
            val first = pool.submit<Long> { media.append(a, id, 0, slow, 400) }
            assertTrue(slow.started.await(5, sec))
            // Neither another piece, nor finishing, nor the clean-up waits behind the slow one and ties up a thread.
            val second = pool.submit<Any> { runCatching { media.append(a, id, 0, java.io.ByteArrayInputStream(ByteArray(400)), 400) }.exceptionOrNull() ?: "taken" }
            assertTrue(second.get(5, sec) is app.familychat.server.repo.MediaBusyException, "the second piece must be refused at once")
            val done = pool.submit<Any> { runCatching { media.finish(a, id) }.exceptionOrNull() ?: "finished" }
            assertTrue(done.get(5, sec) is app.familychat.server.repo.MediaBusyException)
            slow.release.countDown()
            assertEquals(400, first.get(5, sec))
            assertEquals(1000, media.append(a, id, 400, java.io.ByteArrayInputStream(ByteArray(600)), 600))
        } finally { slow.release.countDown(); pool.shutdownNow() }
    }

    @Test fun `one member cannot have more than two pieces being written at once`() = withApp { h ->
        val a = UUID.fromString(h.join("A").userId); val b = UUID.fromString(h.join("B").userId)
        val media = h.deps.media
        val ids = List(3) { media.begin(a, 1000) }
        val slow = List(2) { Slow(ByteArray(400)) }
        val pool = java.util.concurrent.Executors.newFixedThreadPool(2)
        try {
            val running = slow.mapIndexed { i, s -> pool.submit<Long> { media.append(a, ids[i], 0, s, 400) } }
            slow.forEach { assertTrue(it.started.await(5, sec)) }
            val third = java.io.ByteArrayInputStream(ByteArray(400))
            assertTrue(runCatching { media.append(a, ids[2], 0, third, 400) }.exceptionOrNull() is app.familychat.server.repo.MediaBusyException)
            assertEquals(400, third.available(), "nothing of it was read")
            // Someone else is not held up by it.
            val other = media.begin(b, 500)
            assertEquals(500, media.append(b, other, 0, java.io.ByteArrayInputStream(ByteArray(500)), 500))
            slow.forEach { it.release.countDown() }
            running.forEach { assertEquals(400, it.get(5, sec)) }
            assertEquals(400, media.append(a, ids[2], 0, third, 400))
        } finally { slow.forEach { it.release.countDown() }; pool.shutdownNow() }
    }

    @Test fun `asking for uploads that do not exist leaves nothing behind in the server's memory`() = withApp { h ->
        val a = UUID.fromString(h.join("A").userId); val b = UUID.fromString(h.join("B").userId)
        val media = h.deps.media
        repeat(50) {
            val nobody = UUID.randomUUID()
            media.cancel(a, nobody)
            assertTrue(runCatching { media.append(a, nobody, 0, java.io.ByteArrayInputStream(ByteArray(1)), 1) }.isFailure)
            assertTrue(runCatching { media.finish(a, UUID.randomUUID()) }.isFailure)
        }
        val real = media.begin(a, 10)
        media.cancel(b, real)   // not theirs: nothing happens
        assertEquals(10, media.append(a, real, 0, java.io.ByteArrayInputStream(ByteArray(10)), 10))
        media.finish(a, real)
        assertEquals(0, media.heldUploadLocks())
    }

    @Test fun `a piece is refused when the disk has become too full meanwhile`() {
        val config = TestDb.config()
        withApp(config = config) { h ->
            val a = UUID.fromString(h.join("A").userId)
            val id = h.deps.media.begin(a, 1000)
            // The same folder, seen by a server for which the disk is already at its limit.
            val full = app.familychat.server.repo.Media(h.deps.db, File(config.mediaDir), 10_000, 10_000, reserveBytes = Long.MAX_VALUE / 4)
            val piece = java.io.ByteArrayInputStream(ByteArray(400))
            assertTrue(runCatching { full.append(a, id, 0, piece, 400) }.exceptionOrNull() is app.familychat.server.repo.MediaStorageFullException)
            assertEquals(400, piece.available(), "nothing of it was read")
            assertEquals(0, h.deps.media.received(a, id))
        }
    }

    @Test fun `room promised to a file on its way is not given to another file`() {
        val config = TestDb.config()
        withApp(config = config) { h ->
            val a = UUID.fromString(h.join("A").userId); val b = UUID.fromString(h.join("B").userId)
            val dir = File(config.mediaDir).apply { mkdirs() }
            val free = dir.usableSpace
            // A announces half of what is free and has not sent a byte of it yet.
            app.familychat.server.repo.Media(h.deps.db, dir, Long.MAX_VALUE / 4, Long.MAX_VALUE / 4).begin(a, free / 2)
            // With a quarter of the disk to be kept free, a small file would fit by itself — but not next to A's.
            val tight = app.familychat.server.repo.Media(h.deps.db, dir, 10_000, 10_000, reserveBytes = free / 2 + free / 4)
            assertTrue(runCatching { tight.store(b, java.io.ByteArrayInputStream(ByteArray(100)), 100) }.exceptionOrNull() is app.familychat.server.repo.MediaStorageFullException)
        }
    }

    @Test fun `finishing can be asked again when the answer was lost`() = withApp { h ->
        with(h) {
            val a = join("A"); val b = join("B")
            val bytes = Random.nextBytes(900)
            val up = start(a.authToken, 900).body<UploadState>()
            piece(a.authToken, up.id, 0, bytes)
            val first = finish(a.authToken, up.id)
            assertEquals(HttpStatusCode.OK, first.status)
            val mediaId = first.body<JsonObject>()["id"]!!.jsonPrimitive.content
            // The phone never heard the answer. It asks where the upload stands, and finishes once more.
            val state = http.get("/v1/media/uploads/${up.id}") { auth(a.authToken) }
            assertEquals(HttpStatusCode.OK, state.status)
            assertEquals(900, state.body<UploadState>().received)
            val again = finish(a.authToken, up.id)
            assertEquals(HttpStatusCode.OK, again.status)
            assertEquals(mediaId, again.body<JsonObject>()["id"]!!.jsonPrimitive.content)
            assertEquals(900, deps.media.usedBy(UUID.fromString(a.userId)), "it is stored once")
            assertContentEquals(bytes, http.get("/v1/media/$mediaId") { auth(b.authToken) }.body<ByteArray>())
            // Not for someone else, though.
            assertEquals(HttpStatusCode.NotFound, finish(b.authToken, up.id).status)
            assertEquals(HttpStatusCode.NotFound, http.get("/v1/media/uploads/${up.id}") { auth(b.authToken) }.status)
        }
    }

    @Test fun `the request that begins an upload is a few bytes, not a file`() = withApp { h ->
        with(h) {
            val a = join("A")
            val padded = """{"size":1000,"readers":1,"x":"${"a".repeat(200_000)}"}"""
            val r = http.post("/v1/media/uploads") { auth(a.authToken); contentType(ContentType.Application.Json); setBody(padded) }
            assertEquals(HttpStatusCode.PayloadTooLarge, r.status)
            assertEquals(0, deps.media.usedBy(UUID.fromString(a.userId)))
        }
    }
}
