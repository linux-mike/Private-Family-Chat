package app.familychat.core.net

import app.familychat.protocol.AppRelease
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import java.io.File
import java.net.InetSocketAddress
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ServerApiAppTest {
    private fun server(release: String?, apk: ByteArray?, block: (ServerApi) -> Unit) {
        val s = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        s.createContext("/v1/app/release") { x ->
            if (release == null) { x.sendResponseHeaders(404, -1) } else { val b = release.toByteArray(); x.sendResponseHeaders(200, b.size.toLong()); x.responseBody.use { it.write(b) } }
            x.close()
        }
        s.createContext("/app/familychat.apk") { x ->
            if (apk == null) x.sendResponseHeaders(404, -1) else { x.sendResponseHeaders(200, 0); x.responseBody.use { it.write(apk) } }   // 0: length not announced
            x.close()
        }
        s.start()
        try { block(ServerApi("http://127.0.0.1:${s.address.port}") { null }) } finally { s.stop(0) }
    }

    @Test fun `a server that offers no app says so without an error`() = server(null, null) { api ->
        assertNull(runBlocking { api.appRelease() })
    }

    @Test fun `the offered app is described`() = server("""{"versionCode":6,"versionName":"0.5.0","sha256":"ab","size":12}""", null) { api ->
        assertEquals(AppRelease(6, "0.5.0", "ab", 12), runBlocking { api.appRelease() })
    }

    @Test fun `the app is downloaded with progress`() {
        val apk = ByteArray(300_000) { it.toByte() }
        server(null, apk) { api ->
            val to = File.createTempFile("fc-app", ".apk").apply { deleteOnExit() }
            val seen = ArrayList<Long>()
            runBlocking { api.downloadApp(to, apk.size.toLong()) { seen += it } }
            assertContentEquals(apk, to.readBytes())
            assertEquals(apk.size.toLong(), seen.last())
            assertTrue(seen.zipWithNext().all { (a, b) -> a <= b })
        }
    }

    @Test fun `a download larger than announced is stopped`() = server(null, ByteArray(300_000)) { api ->
        val to = File.createTempFile("fc-app", ".apk").apply { deleteOnExit() }
        assertFailsWith<MediaRejectedException> { runBlocking { api.downloadApp(to, 100_000) } }
        assertTrue(to.length() <= 100_000 + 64 * 1024)
    }
}
