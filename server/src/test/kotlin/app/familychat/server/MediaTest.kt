package app.familychat.server

import app.familychat.protocol.ApiError
import app.familychat.protocol.InviteKind
import app.familychat.protocol.RegisterResponse
import app.familychat.server.repo.MediaBusyException
import app.familychat.server.repo.MediaTooLargeException
import io.ktor.client.call.body
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.http.HttpStatusCode
import io.ktor.utils.io.ByteReadChannel
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayInputStream
import java.io.File
import java.util.UUID
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MediaTest {
    private fun filesIn(dir: String) = File(dir).walkTopDown().filter { it.isFile }.toList()
    private suspend fun HttpResponse.id() = body<JsonObject>()["id"]!!.jsonPrimitive.content

    @Test fun `a member uploads a file and another member downloads the same bytes`() = withApp { h ->
        with(h) {
            val a = join("A"); val b = join("B")
            val blob = Random.nextBytes(300_000)
            val up = http.post("/v1/media") { auth(a.authToken); setBody(blob) }
            assertEquals(HttpStatusCode.OK, up.status)
            val id = up.id()
            UUID.fromString(id)
            val down = http.get("/v1/media/$id") { auth(b.authToken) }
            assertEquals(HttpStatusCode.OK, down.status)
            assertContentEquals(blob, down.body<ByteArray>())
            assertEquals("300000", down.headers["Content-Length"])
            assertEquals("nosniff", down.headers["X-Content-Type-Options"])
            assertEquals(300_000, deps.media.usedBy(UUID.fromString(a.userId)))
        }
    }

    @Test fun `only members get in`() = withApp { h ->
        with(h) {
            val a = join("A")
            assertEquals(HttpStatusCode.Unauthorized, http.post("/v1/media") { setBody(ByteArray(10)) }.status)
            val id = http.post("/v1/media") { auth(a.authToken); setBody(ByteArray(10)) }.id()
            assertEquals(HttpStatusCode.Unauthorized, http.get("/v1/media/$id").status)
            assertEquals(HttpStatusCode.Unauthorized, http.get("/v1/media/$id") { auth("not-a-token") }.status)
        }
    }

    @Test fun `a removed member can fetch nothing`() = withApp { h ->
        with(h) {
            val admin = join("Admin", InviteKind.ADMIN_SETUP); val b = join("B")
            val id = http.post("/v1/media") { auth(admin.authToken); setBody(ByteArray(10)) }.id()
            assertEquals(HttpStatusCode.OK, http.get("/v1/media/$id") { auth(b.authToken) }.status)
            assertEquals(HttpStatusCode.OK, http.delete("/v1/admin/members/${b.userId}") { auth(admin.authToken) }.status)
            assertEquals(HttpStatusCode.Unauthorized, http.get("/v1/media/$id") { auth(b.authToken) }.status)
        }
    }

    @Test fun `what a removed member uploaded stays until it expires`() = withApp { h ->
        with(h) {
            val admin = join("Admin", InviteKind.ADMIN_SETUP); val b = join("B")
            val id = http.post("/v1/media") { auth(b.authToken); setBody(ByteArray(10)) }.id()
            http.delete("/v1/admin/members/${b.userId}") { auth(admin.authToken) }
            assertEquals(HttpStatusCode.OK, http.get("/v1/media/$id") { auth(admin.authToken) }.status)
        }
    }

    @Test fun `the recipient deletes a file after fetching it, which frees the space at once`() {
        val config = TestDb.config()
        withApp(config = config) { h ->
            with(h) {
                val a = join("A"); val b = join("B")
                val id = http.post("/v1/media") { auth(a.authToken); setBody(ByteArray(4000)) }.id()
                assertEquals(HttpStatusCode.Unauthorized, http.delete("/v1/media/$id").status)
                assertEquals(HttpStatusCode.OK, http.delete("/v1/media/$id") { auth(b.authToken) }.status)
                assertEquals(HttpStatusCode.NotFound, http.get("/v1/media/$id") { auth(b.authToken) }.status)
                assertTrue(filesIn(config.mediaDir).isEmpty())
                assertEquals(0, deps.media.usedBy(UUID.fromString(a.userId)))
                assertEquals(HttpStatusCode.OK, http.delete("/v1/media/$id") { auth(b.authToken) }.status, "deleting twice is not an error")
                assertEquals(HttpStatusCode.OK, http.delete("/v1/media/not-an-id") { auth(b.authToken) }.status)
            }
        }
    }

    @Test fun `a file over the limit is refused and leaves nothing behind`() {
        val config = TestDb.config(maxMediaBytes = 1000)
        withApp(config = config) { h ->
            with(h) {
                val a = join("A")
                val r = http.post("/v1/media") { auth(a.authToken); setBody(ByteArray(1001)) }
                assertEquals(HttpStatusCode.PayloadTooLarge, r.status)
                assertEquals("too_large", r.body<ApiError>().code)
                assertTrue(filesIn(config.mediaDir).isEmpty())
                assertEquals(HttpStatusCode.OK, http.post("/v1/media") { auth(a.authToken); setBody(ByteArray(1000)) }.status)
            }
        }
    }

    @Test fun `an upload must say how long it is`() = withApp { h ->
        with(h) {
            val a = join("A")
            val r = http.post("/v1/media") { auth(a.authToken); setBody(ByteReadChannel(ByteArray(500))) }
            assertEquals(HttpStatusCode.LengthRequired, r.status)
        }
    }

    @Test fun `a member cannot store more than the allowance`() {
        val config = TestDb.config(mediaQuotaBytes = 1500)
        withApp(config = config) { h ->
            with(h) {
                val a = join("A"); val b = join("B")
                assertEquals(HttpStatusCode.OK, http.post("/v1/media") { auth(a.authToken); setBody(ByteArray(1000)) }.status)
                val r = http.post("/v1/media") { auth(a.authToken); setBody(ByteArray(1000)) }
                assertEquals(HttpStatusCode.PayloadTooLarge, r.status)
                assertEquals("quota_exceeded", r.body<ApiError>().code)
                assertEquals(1, filesIn(config.mediaDir).size)
                assertEquals(HttpStatusCode.OK, http.post("/v1/media") { auth(b.authToken); setBody(ByteArray(1000)) }.status, "the allowance is per member")
            }
        }
    }

    @Test fun `unknown and malformed ids are simply not found`() = withApp { h ->
        with(h) {
            val a = join("A")
            for (id in listOf(UUID.randomUUID().toString(), "abc", "..%2F..%2Fetc%2Fpasswd", "00000000-0000-0000-0000-00000000000g"))
                assertEquals(HttpStatusCode.NotFound, http.get("/v1/media/$id") { auth(a.authToken) }.status, id)
        }
    }

    @Test fun `old files are deleted, row and bytes`() {
        val config = TestDb.config()
        withApp(config = config) { h ->
            with(h) {
                val a = join("A")
                val old = http.post("/v1/media") { auth(a.authToken); setBody(ByteArray(2000)) }.id()
                val fresh = http.post("/v1/media") { auth(a.authToken); setBody(ByteArray(3000)) }.id()
                deps.db.tx { c -> c.prepareStatement("UPDATE media SET created_at = now() - interval '31 days' WHERE id = ?").use { it.setObject(1, UUID.fromString(old)); it.executeUpdate() } }
                assertEquals(1, deps.media.purgeOlderThan(30))
                assertEquals(HttpStatusCode.NotFound, http.get("/v1/media/$old") { auth(a.authToken) }.status)
                assertEquals(HttpStatusCode.OK, http.get("/v1/media/$fresh") { auth(a.authToken) }.status)
                assertEquals(listOf(3000L), filesIn(config.mediaDir).map { it.length() })
                assertEquals(3000, deps.media.usedBy(UUID.fromString(a.userId)), "expired files give their allowance back")
            }
        }
    }

    @Test fun `a file can be given a lifetime of its own, after which it is deleted, row and bytes`() {
        val config = TestDb.config()
        withApp(config = config) { h ->
            with(h) {
                val a = join("A"); val b = join("B")
                val short = http.post("/v1/media") { auth(a.authToken); header("X-Fc-Readers", "5"); header("X-Fc-Keep-Hours", "25"); setBody(ByteArray(2000)) }.id()
                val usual = http.post("/v1/media") { auth(a.authToken); setBody(ByteArray(3000)) }.id()
                assertEquals(0, deps.media.purgeExpired(), "its day is not over")
                assertEquals(HttpStatusCode.OK, http.get("/v1/media/$short") { auth(b.authToken) }.status)
                // 26 hours later
                deps.db.tx { c -> c.prepareStatement("UPDATE media SET expires_at = expires_at - interval '26 hours', created_at = created_at - interval '26 hours'").use { it.executeUpdate() } }
                assertEquals(1, deps.media.purgeExpired())
                assertEquals(HttpStatusCode.NotFound, http.get("/v1/media/$short") { auth(b.authToken) }.status, "gone, though four of its five readers never fetched it")
                assertEquals(HttpStatusCode.OK, http.get("/v1/media/$usual") { auth(b.authToken) }.status, "a file without a lifetime of its own stays")
                assertEquals(listOf(3000L), filesIn(config.mediaDir).map { it.length() })
                assertEquals(3000, deps.media.usedBy(UUID.fromString(a.userId)), "and gives its allowance back")
            }
        }
    }

    @Test fun `the lifetime asked for is the one kept, to the hour`() = withApp { h ->
        with(h) {
            val a = join("A")
            val id = http.post("/v1/media") { auth(a.authToken); header("X-Fc-Keep-Hours", "25"); setBody(ByteArray(100)) }.id()
            val hours = deps.db.tx { c -> c.prepareStatement("SELECT extract(epoch FROM (expires_at - created_at)) / 3600 FROM media WHERE id = ?").use {
                it.setObject(1, UUID.fromString(id)); it.executeQuery().use { rs -> rs.next(); rs.getDouble(1) } } }
            assertEquals(25.0, hours, 0.01)
        }
    }

    @Test fun `a lifetime that makes no sense is refused`() = withApp { h ->
        with(h) {
            val a = join("A")
            for (bad in listOf("0", "-1", "abc", "1.5", "100000"))
                assertEquals(HttpStatusCode.BadRequest, http.post("/v1/media") { auth(a.authToken); header("X-Fc-Keep-Hours", bad); setBody(ByteArray(10)) }.status, bad)
        }
    }

    @Test fun `a stream longer or shorter than declared is refused and leaves nothing behind`() {
        val config = TestDb.config()
        withApp(config = config) { h ->
            val a = UUID.fromString(h.join("A").userId)
            assertFailsWith<MediaTooLargeException> { h.deps.media.store(a, ByteArrayInputStream(ByteArray(2000)), 100) }
            assertFailsWith<java.io.IOException> { h.deps.media.store(a, ByteArrayInputStream(ByteArray(50)), 100) }
            assertTrue(filesIn(config.mediaDir).isEmpty())
            assertEquals(0, h.deps.media.usedBy(a))
            val id = h.deps.media.store(a, ByteArrayInputStream(ByteArray(100)), 100)
            assertEquals(100, assertNotNull(h.deps.media.file(id)).length())
            assertNull(h.deps.media.file(UUID.randomUUID()))
        }
    }

    @Test fun `when the disk is nearly full an upload is refused before a byte is written`() {
        // "Keep this much free" set far above what any disk has: the same state as a nearly full disk.
        val config = TestDb.config(mediaReserveBytes = Long.MAX_VALUE / 4)
        withApp(config = config) { h ->
            with(h) {
                val a = join("A")
                val r = http.post("/v1/media") { auth(a.authToken); setBody(ByteArray(1000)) }
                assertEquals(HttpStatusCode.InsufficientStorage, r.status)
                assertEquals("storage_full", r.body<ApiError>().code)
                assertTrue(filesIn(config.mediaDir).isEmpty())
                assertEquals(0, deps.media.usedBy(UUID.fromString(a.userId)))
            }
        }
    }

    @Test fun `with room to spare the reserve does not get in the way`() {
        val config = TestDb.config(mediaReserveBytes = 1024 * 1024)
        withApp(config = config) { h ->
            with(h) { assertEquals(HttpStatusCode.OK, http.post("/v1/media") { auth(join("A").authToken); setBody(ByteArray(1000)) }.status) }
        }
    }

    /** A stream that hands out its first byte and then waits until it is let go. */
    private class Held(private val bytes: ByteArray) : java.io.InputStream() {
        val started = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        private var pos = 0
        override fun read(): Int {
            if (pos == 1) { started.countDown(); release.await() }
            return if (pos < bytes.size) bytes[pos++].toInt() and 0xFF else -1
        }
    }

    @Test fun `one member cannot have more than two uploads running at once`() {
        val config = TestDb.config()
        withApp(config = config) { h ->
            val a = UUID.fromString(h.join("A").userId); val b = UUID.fromString(h.join("B").userId)
            val media = h.deps.media
            val held = List(2) { Held(ByteArray(500)) }
            val pool = java.util.concurrent.Executors.newFixedThreadPool(2)
            try {
                val running = held.map { stream -> pool.submit<UUID> { media.store(a, stream, 500) } }
                held.forEach { assertTrue(it.started.await(5, java.util.concurrent.TimeUnit.SECONDS)) }
                // A third one is turned away at the door: nothing of it is read or written.
                val third = ByteArrayInputStream(ByteArray(500))
                assertFailsWith<MediaBusyException> { media.store(a, third, 500) }
                assertEquals(500, third.available())
                assertEquals(2, filesIn(config.mediaDir).size, "only the two running uploads have a part file")
                // Someone else is not held up by it.
                media.store(b, ByteArrayInputStream(ByteArray(500)), 500)
                held.forEach { it.release.countDown() }
                running.forEach { it.get(5, java.util.concurrent.TimeUnit.SECONDS) }
                // And once they are done there is room again.
                media.store(a, ByteArrayInputStream(ByteArray(500)), 500)
                assertEquals(1500, media.usedBy(a))
            } finally {
                held.forEach { it.release.countDown() }
                pool.shutdownNow()
            }
        }
    }

    @Test fun `a failed upload gives its place back`() {
        withApp { h ->
            val a = UUID.fromString(h.join("A").userId)
            repeat(5) { assertFailsWith<java.io.IOException> { h.deps.media.store(a, ByteArrayInputStream(ByteArray(10)), 100) } }
            h.deps.media.store(a, ByteArrayInputStream(ByteArray(100)), 100)
        }
    }

    @Test fun `too many uploads at once is answered as "try again later"`() {
        withApp { h ->
            with(h) {
                val a = join("A"); val id = UUID.fromString(a.userId)
                val held = List(2) { Held(ByteArray(500)) }
                val pool = java.util.concurrent.Executors.newFixedThreadPool(2)
                try {
                    held.forEach { stream -> pool.submit { deps.media.store(id, stream, 500) } }
                    held.forEach { assertTrue(it.started.await(5, java.util.concurrent.TimeUnit.SECONDS)) }
                    val r = http.post("/v1/media") { auth(a.authToken); setBody(ByteArray(100)) }
                    assertEquals(HttpStatusCode.TooManyRequests, r.status)
                    assertEquals("too_many_uploads", r.body<ApiError>().code)
                } finally {
                    held.forEach { it.release.countDown() }
                    pool.shutdown(); pool.awaitTermination(5, java.util.concurrent.TimeUnit.SECONDS)
                }
            }
        }
    }

    @Test fun `a file for several people stays until each of them has confirmed`() {
        val config = TestDb.config()
        withApp(config = config) { h ->
            with(h) {
                val a = join("A"); val b = join("B"); val c = join("C"); val d = join("D")
                val id = http.post("/v1/media") { auth(a.authToken); header("X-Fc-Readers", "3"); setBody(ByteArray(700)) }.id()
                suspend fun done(who: RegisterResponse) = http.delete("/v1/media/$id") { auth(who.authToken) }.status
                assertEquals(HttpStatusCode.OK, done(b))
                assertEquals(HttpStatusCode.OK, done(b), "saying it twice counts once")
                assertEquals(HttpStatusCode.OK, http.get("/v1/media/$id") { auth(c.authToken) }.status, "the others can still fetch it")
                assertEquals(HttpStatusCode.OK, done(c))
                assertEquals(1, filesIn(config.mediaDir).size)
                assertEquals(HttpStatusCode.OK, done(d))
                assertEquals(HttpStatusCode.NotFound, http.get("/v1/media/$id") { auth(a.authToken) }.status)
                assertTrue(filesIn(config.mediaDir).isEmpty())
                assertEquals(0, deps.media.usedBy(UUID.fromString(a.userId)))
            }
        }
    }

    @Test fun `the uploader fetching their own file counts as one reader, no more`() = withApp { h ->
        with(h) {
            // The echo contact sends a file straight back: its uploader then fetches it like anyone else.
            val a = join("A"); val b = join("B")
            val id = http.post("/v1/media") { auth(a.authToken); header("X-Fc-Readers", "2"); setBody(ByteArray(700)) }.id()
            http.delete("/v1/media/$id") { auth(a.authToken) }
            assertEquals(HttpStatusCode.OK, http.get("/v1/media/$id") { auth(b.authToken) }.status, "B has not fetched it yet")
            http.delete("/v1/media/$id") { auth(b.authToken) }
            assertEquals(HttpStatusCode.NotFound, http.get("/v1/media/$id") { auth(a.authToken) }.status)
        }
    }

    @Test fun `a reader count that makes no sense is refused`() = withApp { h ->
        with(h) {
            val a = join("A")
            for (bad in listOf("0", "-1", "257", "many")) {
                assertEquals(HttpStatusCode.BadRequest, http.post("/v1/media") { auth(a.authToken); header("X-Fc-Readers", bad); setBody(ByteArray(10)) }.status, bad)
            }
        }
    }
}
