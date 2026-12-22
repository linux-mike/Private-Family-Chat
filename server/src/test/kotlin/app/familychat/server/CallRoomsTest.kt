package app.familychat.server

import app.familychat.protocol.ApiError
import app.familychat.protocol.CallLink
import app.familychat.protocol.ROOM_PRESENCE_MS
import app.familychat.protocol.RoomEnter
import app.familychat.protocol.RoomPresence
import app.familychat.server.ws.CallRooms
import io.ktor.client.call.body
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Call links on the server: who is in a room right now, and the page behind the link. */
class CallRoomsTest {
    private val key = CallLink.new(true).key()
    private fun id(n: Int) = "00000000-0000-0000-0000-%012d".format(n)

    @Test fun `the first person in a room names the call, and everyone after is told it and who is there`() {
        val rooms = CallRooms()
        assertEquals(RoomPresence("", emptyList()), rooms.peek(key))
        assertEquals(RoomPresence(id(1), listOf("anna")), rooms.enter(key, "anna", id(1)))
        assertEquals(RoomPresence(id(1), listOf("anna", "ben")), rooms.enter(key, "ben", id(2)), "the call that runs is the first one's")
        assertEquals(RoomPresence(id(1), listOf("anna", "ben")), rooms.enter(key, "anna", id(1)), "saying it again changes nothing")
        assertEquals(RoomPresence(id(1), listOf("anna", "ben")), rooms.peek(key))
        assertEquals(RoomPresence("", emptyList()), rooms.peek(CallLink.new(true).key()), "another room is another room")
    }

    @Test fun `what each one shows for having the link is passed on as it was given, and goes when they go`() {
        val rooms = CallRooms()
        val p1 = "a".repeat(64); val p2 = "b".repeat(64)
        assertEquals(RoomPresence(id(1), listOf("anna"), mapOf("anna" to p1)), rooms.enter(key, "anna", id(1), p1))
        assertEquals(RoomPresence(id(1), listOf("anna", "ben"), mapOf("anna" to p1)), rooms.enter(key, "ben", id(2)), "nothing is made up for someone who showed nothing")
        assertEquals(RoomPresence(id(1), listOf("anna", "ben"), mapOf("anna" to p1, "ben" to p2)), rooms.enter(key, "ben", id(2), p2))
        assertEquals(mapOf("anna" to p1, "ben" to p2), rooms.peek(key).proofs)
        rooms.leave(key, "anna")
        assertEquals(RoomPresence(id(1), listOf("ben"), mapOf("ben" to p2)), rooms.peek(key))
    }

    @Test fun `whoever leaves is gone at once, and an empty room starts anew`() {
        val rooms = CallRooms()
        rooms.enter(key, "anna", id(1)); rooms.enter(key, "ben", id(2))
        rooms.leave(key, "anna")
        assertEquals(RoomPresence(id(1), listOf("ben")), rooms.peek(key), "the call goes on without its first person")
        rooms.leave(key, "ben")
        rooms.leave(key, "ben")
        assertEquals(RoomPresence("", emptyList()), rooms.peek(key))
        assertEquals(RoomPresence(id(3), listOf("cleo")), rooms.enter(key, "cleo", id(3)), "a new call in the same room")
    }

    @Test fun `someone not heard from for a while is no longer in the room`() {
        var now = 1_000_000L
        val rooms = CallRooms(now = { now })
        rooms.enter(key, "anna", id(1))
        now += ROOM_PRESENCE_MS - 5_000
        rooms.enter(key, "ben", id(2))
        now += 10_000   // anna's phone died without a word; ben's said so in time
        assertEquals(RoomPresence(id(1), listOf("ben")), rooms.peek(key))
        now += ROOM_PRESENCE_MS
        assertEquals(RoomPresence("", emptyList()), rooms.peek(key))
        assertEquals(RoomPresence(id(4), listOf("anna")), rooms.enter(key, "anna", id(4)))
    }

    @Test fun `a room and the list of rooms have an end`() {
        val rooms = CallRooms(maxRooms = 2, maxPeople = 2)
        rooms.enter(key, "anna", id(1)); rooms.enter(key, "ben", id(1))
        assertNull(rooms.enter(key, "cleo", id(1)), "full")
        assertEquals(listOf("anna", "ben"), rooms.enter(key, "ben", id(1))?.members, "whoever is in it stays in it")
        val other = CallLink.new(true).key()
        rooms.enter(other, "cleo", id(2))
        assertNull(rooms.enter(CallLink.new(true).key(), "dora", id(3)), "no room for more rooms")
        rooms.leave(other, "cleo")
        assertTrue(rooms.enter(CallLink.new(true).key(), "dora", id(3)) != null, "until one is empty again")
    }

    @Test fun `members say that they are in a room, see who else is, and leave it`() = withApp { h ->
        with(h) {
            val anna = join("Anna"); val ben = join("Ben")
            suspend fun enter(token: String, callId: String) = http.put("/v1/call-rooms/$key") { auth(token); contentType(ContentType.Application.Json); setBody(RoomEnter(callId)) }
            assertEquals(HttpStatusCode.Unauthorized, http.get("/v1/call-rooms/$key").status)
            assertEquals(HttpStatusCode.Unauthorized, http.put("/v1/call-rooms/$key") { contentType(ContentType.Application.Json); setBody(RoomEnter(id(1))) }.status)
            assertEquals(RoomPresence("", emptyList()), http.get("/v1/call-rooms/$key") { auth(anna.authToken) }.body())
            assertEquals(RoomPresence(id(1), listOf(anna.userId)), enter(anna.authToken, id(1)).body())
            assertEquals(RoomPresence(id(1), listOf(anna.userId, ben.userId)), enter(ben.authToken, id(2)).body())
            assertEquals(RoomPresence(id(1), listOf(anna.userId, ben.userId)), http.get("/v1/call-rooms/$key") { auth(ben.authToken) }.body())
            assertEquals(HttpStatusCode.OK, http.delete("/v1/call-rooms/$key") { auth(anna.authToken) }.status)
            assertEquals(RoomPresence(id(1), listOf(ben.userId)), http.get("/v1/call-rooms/$key") { auth(anna.authToken) }.body())
        }
    }

    @Test fun `what is no room name or no call is turned away`() = withApp { h ->
        with(h) {
            val anna = join("Anna")
            suspend fun enter(k: String, callId: String) = http.put("/v1/call-rooms/$k") { auth(anna.authToken); contentType(ContentType.Application.Json); setBody(RoomEnter(callId)) }
            for (bad in listOf("abc", key.uppercase(), key.dropLast(1) + "g", key + "00")) {
                assertEquals(HttpStatusCode.BadRequest, enter(bad, id(1)).status, bad)
                assertEquals(HttpStatusCode.BadRequest, http.get("/v1/call-rooms/$bad") { auth(anna.authToken) }.status, bad)
            }
            for (bad in listOf("", "nope", "<script>", id(1) + "0")) assertEquals(HttpStatusCode.BadRequest, enter(key, bad).status, bad)
            for (bad in listOf("x", "A".repeat(64), "a".repeat(63), "a".repeat(65), "<script>".padEnd(64, 'a'))) assertEquals(HttpStatusCode.BadRequest,
                http.put("/v1/call-rooms/$key") { auth(anna.authToken); contentType(ContentType.Application.Json); setBody(RoomEnter(id(1), bad)) }.status, bad)
            assertEquals(RoomPresence("", emptyList()), http.get("/v1/call-rooms/$key") { auth(anna.authToken) }.body(), "nothing of it was kept")
        }
    }

    @Test fun `a full room says so`() = withApp(registerLimitPerHour = 100) { h ->
        with(h) {
            val people = (1..17).map { join("P$it") }
            val answers = people.map { http.put("/v1/call-rooms/$key") { auth(it.authToken); contentType(ContentType.Application.Json); setBody(RoomEnter(id(1))) } }
            assertTrue(answers.take(16).all { it.status == HttpStatusCode.OK })
            assertEquals(HttpStatusCode.Conflict, answers.last().status)
            assertEquals("room_full", answers.last().body<ApiError>().code)
        }
    }

    @Test fun `the page of a call link holds nothing of the call and runs only its own few lines`() = withApp { h ->
        val r = h.http.get("/c/")
        assertEquals(HttpStatusCode.OK, r.status)
        val page = r.bodyAsText()
        assertTrue(page.contains("familychat://call/"), "it hands the link's secret part to the app")
        val script = page.substringAfter("<script>").substringBefore("</script>")
        assertTrue(script.contains("location.hash"), "which call it is, is read in the browser")
        val print = java.util.Base64.getEncoder().encodeToString(java.security.MessageDigest.getInstance("SHA-256").digest(script.toByteArray()))
        val rule = r.headers["Content-Security-Policy"].orEmpty()
        assertTrue(rule.contains("script-src 'sha256-$print'"), rule)
        assertTrue(rule.startsWith("default-src 'none'"), rule)
        assertFalse(script.contains("innerHTML"))
        assertEquals("no-referrer", r.headers["Referrer-Policy"])
        assertTrue(page.contains("Open in Family Chat"))
        // Whatever is put behind the address, the server answers with the same page: it never reads it.
        assertEquals(page, h.http.get("/c/%3Cscript%3Ealert(1)%3C%2Fscript%3E").bodyAsText())
        assertEquals(page, h.http.get("/c").bodyAsText())
    }
}
