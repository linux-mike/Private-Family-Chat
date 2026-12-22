package app.familychat.server

import app.familychat.protocol.ApiError
import app.familychat.protocol.CreatedInvite
import app.familychat.protocol.InviteInfo
import app.familychat.protocol.InviteKind
import app.familychat.protocol.Member
import app.familychat.protocol.PreKeyBundleDto
import app.familychat.protocol.PreKeyCount
import app.familychat.protocol.ProfileUpdate
import app.familychat.protocol.RegisterRequest
import app.familychat.protocol.ReplenishRequest
import io.ktor.client.call.body
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HttpTest {
    private val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2, 3, 4)

    @Test fun `health is public`() = withApp { h ->
        assertEquals("""{"ok":true}""", h.http.get("/v1/health").bodyAsText())
    }

    @Test fun `register returns a token that authenticates`() = withApp { h ->
        with(h) {
            val r = join("Anna")
            assertEquals(1, r.deviceId); assertFalse(r.isAdmin)
            val members: List<Member> = http.get("/v1/members") { auth(r.authToken) }.body()
            assertEquals(listOf("Anna"), members.map { it.displayName })
            assertEquals(r.userId, members.single().userId)
        }
    }

    @Test fun `the same invite twice is rejected with invite_invalid`() = withApp { h ->
        val code = h.deps.invites.create(InviteKind.MEMBER, null).code
        suspend fun reg(n: String) = h.http.post("/v1/register") { contentType(ContentType.Application.Json); setBody(RegisterRequest(code, n, fakeKeys())) }
        assertEquals(HttpStatusCode.OK, reg("A").status)
        val second = reg("B")
        assertEquals(HttpStatusCode.BadRequest, second.status)
        assertEquals("invite_invalid", second.body<ApiError>().code)
    }

    @Test fun `invite info is public and reports validity`() = withApp { h ->
        val code = h.deps.invites.create(InviteKind.MEMBER, null).code
        assertEquals(InviteInfo(true, InviteKind.MEMBER), h.http.get("/v1/invites/$code").body())
        assertEquals(InviteInfo(false), h.http.get("/v1/invites/NOPE-NOPE-NOPE").body())
    }

    @Test fun `members get relay credentials that the relay can check and that run out`() =
        withApp(config = TestDb.config().copy(turnSecret = "s3cret", turnHost = "203.0.113.5")) { h ->
            with(h) {
                assertEquals(HttpStatusCode.Unauthorized, http.get("/v1/turn").status)
                val t: app.familychat.protocol.TurnServers = http.get("/v1/turn") { auth(join("Anna").authToken) }.body()
                assertEquals(listOf("turn:203.0.113.5:3479?transport=udp", "turn:203.0.113.5:3479?transport=tcp"), t.urls)
                assertEquals(6 * 3600L, t.ttlSeconds)
                val expires = t.username.substringBefore(':').toLong()
                val now = System.currentTimeMillis() / 1000
                assertTrue(expires in (now + t.ttlSeconds - 60)..(now + t.ttlSeconds + 5), "runs out after the stated time")
                val mac = javax.crypto.Mac.getInstance("HmacSHA1").apply { init(javax.crypto.spec.SecretKeySpec("s3cret".toByteArray(), "HmacSHA1")) }
                assertEquals(java.util.Base64.getEncoder().encodeToString(mac.doFinal(t.username.toByteArray())), t.credential)
                val again: app.familychat.protocol.TurnServers = http.get("/v1/turn") { auth(join("Ben").authToken) }.body()
                assertTrue(again.username != t.username, "the name says nothing about who asked and is new every time")
                assertFalse(t.username.contains("Anna"))
            }
        }

    @Test fun `a server without a relay says so`() = withApp { h ->
        with(h) {
            val t: app.familychat.protocol.TurnServers = http.get("/v1/turn") { auth(join("Anna").authToken) }.body()
            assertEquals(app.familychat.protocol.TurnServers(emptyList(), "", "", 0), t)
        }
    }

    @Test fun `missing or garbage token is unauthorized`() = withApp { h ->
        assertEquals(HttpStatusCode.Unauthorized, h.http.get("/v1/members").status)
        val r = h.http.get("/v1/members") { header("Authorization", "Bearer nonsense") }
        assertEquals(HttpStatusCode.Unauthorized, r.status)
        assertEquals("unauthorized", r.body<ApiError>().code)
    }

    @Test fun `member cannot use admin routes`() = withApp { h ->
        with(h) {
            val m = join("M")
            assertEquals(HttpStatusCode.Forbidden, http.post("/v1/admin/invites") { auth(m.authToken) }.status)
            assertEquals(HttpStatusCode.Forbidden, http.get("/v1/admin/invites") { auth(m.authToken) }.status)
            assertEquals(HttpStatusCode.Forbidden, http.delete("/v1/admin/members/${m.userId}") { auth(m.authToken) }.status)
        }
    }

    @Test fun `admin creates invites that work and are listed until used`() = withApp { h ->
        with(h) {
            val admin = join("Mike", InviteKind.ADMIN_SETUP)
            assertTrue(admin.isAdmin)
            val inv: CreatedInvite = http.post("/v1/admin/invites") { auth(admin.authToken) }.body()
            assertEquals("https://chat.example.com/i/${inv.code}", inv.url)
            assertEquals(listOf(inv.code), http.get("/v1/admin/invites") { auth(admin.authToken) }.body<List<CreatedInvite>>().map { it.code })
            val ok = http.post("/v1/register") { contentType(ContentType.Application.Json); setBody(RegisterRequest(inv.code, "Leon", fakeKeys())) }
            assertEquals(HttpStatusCode.OK, ok.status)
            assertTrue(http.get("/v1/admin/invites") { auth(admin.authToken) }.body<List<CreatedInvite>>().isEmpty())
        }
    }

    @Test fun `removed member's token stops working on the next call`() = withApp { h ->
        with(h) {
            val admin = join("Mike", InviteKind.ADMIN_SETUP); val m = join("M")
            assertEquals(HttpStatusCode.OK, http.delete("/v1/admin/members/${m.userId}") { auth(admin.authToken) }.status)
            assertEquals(HttpStatusCode.Unauthorized, http.get("/v1/members") { auth(m.authToken) }.status)
            assertEquals(HttpStatusCode.NotFound, http.delete("/v1/admin/members/${m.userId}") { auth(admin.authToken) }.status)
            assertEquals(HttpStatusCode.NotFound, http.get("/v1/users/${m.userId}/devices/1/bundle") { auth(admin.authToken) }.status)
        }
    }

    @Test fun `admin cannot remove himself`() = withApp { h ->
        with(h) {
            val admin = join("Mike", InviteKind.ADMIN_SETUP)
            assertEquals(HttpStatusCode.BadRequest, http.delete("/v1/admin/members/${admin.userId}") { auth(admin.authToken) }.status)
            assertEquals(1, http.get("/v1/members") { auth(admin.authToken) }.body<List<Member>>().size)
        }
    }

    @Test fun `bundle is served to members and prekeys can be replenished`() = withApp { h ->
        with(h) {
            val a = join("A", oneTime = 1); val b = join("B")
            val bundle: PreKeyBundleDto = http.get("/v1/users/${a.userId}/devices/1/bundle") { auth(b.authToken) }.body()
            assertEquals(a.userId, bundle.userId); assertEquals(1, bundle.oneTimePreKey?.id)
            assertEquals(PreKeyCount(0, 0), http.get("/v1/prekeys/count") { auth(a.authToken) }.body())
            val more = fakeKeys(4)
            val rep = http.post("/v1/prekeys") {
                auth(a.authToken); contentType(ContentType.Application.Json)
                setBody(ReplenishRequest(more.oneTimePreKeys.map { it.copy(id = it.id + 10) }, more.oneTimeKyberPreKeys.map { it.copy(id = it.id + 10) }))
            }
            assertEquals(HttpStatusCode.OK, rep.status)
            assertEquals(PreKeyCount(4, 4), http.get("/v1/prekeys/count") { auth(a.authToken) }.body())
            assertEquals(HttpStatusCode.NotFound, http.get("/v1/users/not-a-uuid/devices/1/bundle") { auth(b.authToken) }.status)
        }
    }

    @Test fun `profile limits are enforced`() = withApp { h ->
        with(h) {
            val a = join("A")
            suspend fun put(name: String, about: String) = http.put("/v1/profile") { auth(a.authToken); contentType(ContentType.Application.Json); setBody(ProfileUpdate(name, about)) }.status
            assertEquals(HttpStatusCode.OK, put("Anna", "hi"))
            assertEquals(HttpStatusCode.BadRequest, put("x".repeat(51), ""))
            assertEquals(HttpStatusCode.BadRequest, put("   ", ""))
            assertEquals(HttpStatusCode.BadRequest, put("Anna", "x".repeat(141)))
            assertEquals("Anna", http.get("/v1/members") { auth(a.authToken) }.body<List<Member>>().single().displayName)
        }
    }

    @Test fun `registration validates name and keys`() = withApp { h ->
        suspend fun reg(name: String, keys: app.familychat.protocol.DeviceKeys = fakeKeys()) = h.http.post("/v1/register") {
            contentType(ContentType.Application.Json); setBody(RegisterRequest(h.deps.invites.create(InviteKind.MEMBER, null).code, name, keys))
        }.status
        assertEquals(HttpStatusCode.BadRequest, reg("x".repeat(51)))
        assertEquals(HttpStatusCode.BadRequest, reg(""))
        assertEquals(HttpStatusCode.BadRequest, reg("A", fakeKeys().copy(identityKey = "not base64!!")))
        assertEquals(HttpStatusCode.BadRequest, reg("A", fakeKeys().copy(registrationId = 0)))
        assertEquals(HttpStatusCode.BadRequest, h.http.post("/v1/register") { contentType(ContentType.Application.Json); setBody("{not json") }.status)
        assertEquals(0, h.deps.users.members().size)
    }

    @Test fun `avatar upload, download and size limit`() = withApp { h ->
        with(h) {
            val a = join("A"); val b = join("B")
            assertEquals(HttpStatusCode.NotFound, http.get("/v1/users/${a.userId}/avatar") { auth(b.authToken) }.status)
            assertEquals(HttpStatusCode.OK, http.put("/v1/profile/avatar") { auth(a.authToken); setBody(jpeg) }.status)
            val got = http.get("/v1/users/${a.userId}/avatar") { auth(b.authToken) }
            assertContentEquals(jpeg, got.body<ByteArray>())
            assertEquals("image/jpeg", got.headers["Content-Type"])
            assertEquals(HttpStatusCode.Unauthorized, http.get("/v1/users/${a.userId}/avatar").status)
            val big = jpeg + ByteArray(1024 * 1024)
            assertEquals(HttpStatusCode.PayloadTooLarge, http.put("/v1/profile/avatar") { auth(a.authToken); setBody(big) }.status)
            assertEquals(HttpStatusCode.BadRequest, http.put("/v1/profile/avatar") { auth(a.authToken); setBody("<html>".toByteArray()) }.status)
        }
    }

    @Test fun `invite page shows the code and never echoes markup`() = withApp { h ->
        val code = h.deps.invites.create(InviteKind.MEMBER, null).code
        val page = h.http.get("/i/$code").bodyAsText()
        assertTrue(page.contains(code)); assertTrue(page.contains("familychat://invite/$code"))
        val evil = h.http.get("/i/%3Cscript%3Ealert(1)%3C%2Fscript%3E").bodyAsText()
        assertFalse(evil.contains("<script>alert"))
    }

    @Test fun `the page of a group's link holds nothing of the group and runs only its own few lines`() = withApp { h ->
        val r = h.http.get("/g/")
        assertEquals(HttpStatusCode.OK, r.status)
        val page = r.bodyAsText()
        assertTrue(page.contains("familychat://group/"), "it hands the link's secret part to the app")
        // The one script on the page is named in the rule that allows it, by its fingerprint: nothing else may run.
        val script = page.substringAfter("<script>").substringBefore("</script>")
        val print = java.util.Base64.getEncoder().encodeToString(java.security.MessageDigest.getInstance("SHA-256").digest(script.toByteArray()))
        val rule = r.headers["Content-Security-Policy"].orEmpty()
        assertTrue(rule.contains("script-src 'sha256-$print'"), rule)
        assertTrue(rule.startsWith("default-src 'none'"), rule)
        assertFalse(script.contains("innerHTML"), "what the link says is shown as words, never as markup")
        assertEquals("no-referrer", r.headers["Referrer-Policy"])
        assertTrue(page.contains("[hidden]{display:none!important}"), "what the page hides stays hidden, button or not")
        // Whatever is put behind the address, the server answers with the same page: it never reads it.
        assertEquals(page, h.http.get("/g/%3Cscript%3Ealert(1)%3C%2Fscript%3E").bodyAsText())
        assertEquals(page, h.http.get("/g").bodyAsText())
    }

    @Test fun `eleventh registration attempt from one address is rate limited`() = withApp { h ->
        suspend fun attempt(ip: String) = h.http.post("/v1/register") {
            header("X-Real-IP", ip); contentType(ContentType.Application.Json); setBody(RegisterRequest("NOPE-NOPE-NOPE", "A", fakeKeys()))
        }.status
        repeat(10) { assertEquals(HttpStatusCode.BadRequest, attempt("203.0.113.9")) }
        assertEquals(HttpStatusCode.TooManyRequests, attempt("203.0.113.9"))
        assertEquals(HttpStatusCode.BadRequest, attempt("203.0.113.10"))
    }
}
