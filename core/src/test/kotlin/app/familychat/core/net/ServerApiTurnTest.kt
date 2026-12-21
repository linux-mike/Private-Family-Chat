package app.familychat.core.net

import kotlinx.coroutines.runBlocking
import java.io.IOException
import java.net.ServerSocket
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ServerApiTurnTest {
    /**
     * A call is being set up while the pass for the relay is fetched; hanging up, declining and every incoming
     * message wait for that. On a network that swallows the request it has to give up quickly, not after the
     * half minute an ordinary request may take.
     */
    @Test fun `asking for the relay pass gives up after a few seconds when the server does not answer`() {
        ServerSocket(0).use { silent ->
            val open = java.util.concurrent.CopyOnWriteArrayList<java.net.Socket>()
            val accepting = thread(isDaemon = true) { runCatching { while (true) open += silent.accept() } }   // takes the request, never answers
            val api = ServerApi("http://127.0.0.1:${silent.localPort}") { "token" }
            val began = System.nanoTime()
            assertFailsWith<IOException> { runBlocking { api.turn() } }
            val took = (System.nanoTime() - began) / 1_000_000
            assertTrue(took < 8_000, "took $took ms")
            open.forEach { runCatching { it.close() } }
            accepting.interrupt()
        }
    }
}
