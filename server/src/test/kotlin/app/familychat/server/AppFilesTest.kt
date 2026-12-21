package app.familychat.server

import app.familychat.protocol.AppRelease
import app.familychat.server.http.AppFiles
import io.ktor.client.call.body
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.client.statement.readRawBytes
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AppFilesTest {
    private fun dir(): File = Files.createTempDirectory("fc-app").toFile()
    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }
    private val apk = ByteArray(5000) { (it * 7).toByte() }

    private fun published(code: Int = 6, name: String = "0.5.0", bytes: ByteArray = apk, size: Long = bytes.size.toLong()): File = dir().also {
        File(it, "familychat.apk").writeBytes(bytes)
        File(it, "version.json").writeText("""{"versionCode":$code,"versionName":"$name","sha256":"${sha(bytes)}","size":$size}""")
    }

    @Test fun `nothing published means no release`() {
        assertNull(AppFiles(null).release())
        assertNull(AppFiles(dir().path).release())
        assertNull(AppFiles(File(dir(), "gone").path).release())
    }

    @Test fun `a broken or half-published description is no release`() {
        val broken = dir().also { File(it, "familychat.apk").writeBytes(apk); File(it, "version.json").writeText("{not json") }
        assertNull(AppFiles(broken.path).release())
        val noFile = dir().also { File(it, "version.json").writeText("""{"versionCode":6,"versionName":"0.5.0","sha256":"${sha(apk)}","size":5000}""") }
        assertNull(AppFiles(noFile.path).release())
        assertNull(AppFiles(published(size = 4999).path).release(), "the description must match the file")
        assertNull(AppFiles(published(name = "<b>x</b>").path).release(), "a version name is digits, letters, dots and dashes")
        assertNull(AppFiles(published(code = 0).path).release())
    }

    @Test fun `a description that could not be read is read again, not remembered as missing`() {
        // First published into a folder the server may not read; the owner then corrects the rights (which leaves the dates as they were).
        val d = published(); val json = File(d, "version.json")
        val files = AppFiles(d.path)
        assertTrue(json.setReadable(false, false))
        assertNull(files.release())
        assertTrue(json.setReadable(true, false))
        assertEquals(6, files.release()?.versionCode)
    }

    @Test fun `a published app is described as written`() {
        assertEquals(AppRelease(6, "0.5.0", sha(apk), 5000), AppFiles(published().path).release())
    }

    @Test fun `the description and the file are public`() = withApp(config = TestDb.config().copy(appDir = published().path)) { h ->
        assertEquals(AppRelease(6, "0.5.0", sha(apk), 5000), h.http.get("/v1/app/release").body<AppRelease>())
        val r = h.http.get("/app/familychat.apk")
        assertEquals(HttpStatusCode.OK, r.status)
        assertEquals("application/vnd.android.package-archive", r.headers[HttpHeaders.ContentType])
        assertTrue(r.headers[HttpHeaders.ContentDisposition].orEmpty().contains("FamilyChat-0.5.0.apk"))
        assertContentEquals(apk, r.readRawBytes())
    }

    @Test fun `without a published app there is nothing to fetch`() = withApp { h ->
        assertEquals(HttpStatusCode.NotFound, h.http.get("/v1/app/release").status)
        assertEquals(HttpStatusCode.NotFound, h.http.get("/app/familychat.apk").status)
    }

    @Test fun `the invitation offers the app only when one is published`() {
        withApp { h ->
            val page = h.http.get("/i/ABCD-EFGH").bodyAsText()
            assertFalse(page.contains("/app/familychat.apk"))
            assertTrue(page.contains("ABCD-EFGH"))
        }
        withApp(config = TestDb.config().copy(appDir = published().path)) { h ->
            val page = h.http.get("/i/ABCD-EFGH").bodyAsText()
            assertTrue(page.contains("href=\"/app/familychat.apk\""))
            assertTrue(page.contains("0.5.0"))
            assertTrue(page.contains("ABCD-EFGH"))
            assertTrue(page.contains("familychat://invite/ABCD-EFGH"))
        }
    }

    @Test fun `the download page stands on its own`() {
        withApp(config = TestDb.config().copy(appDir = published().path)) { h ->
            val r = h.http.get("/download")
            assertEquals(HttpStatusCode.OK, r.status)
            assertTrue(r.bodyAsText().contains("href=\"/app/familychat.apk\""))
            assertEquals("nosniff", r.headers["X-Content-Type-Options"])
        }
        withApp { h -> assertEquals(HttpStatusCode.NotFound, h.http.get("/download").status) }
    }
}
