package app.familychat.server

import app.familychat.protocol.ClientFrame
import app.familychat.protocol.ServerFrame
import io.ktor.client.plugins.websocket.DefaultClientWebSocketSession
import kotlinx.coroutines.delay
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** "Online" and "last seen": told only to those who ask, only about those who share it. */
class PresenceTest {
    private suspend fun DefaultClientWebSocketSession.presence(): ServerFrame.Presence = assertIs<ServerFrame.Presence>(next())
    /** Connected, sharing, and with the app open or not. */
    private suspend fun DefaultClientWebSocketSession.arrive(open: Boolean = true) { backlog(); sendFrame(ClientFrame.Presence(open)) }
    private fun recent(t: Long?) = t != null && System.currentTimeMillis() - t in 0..10_000

    @Test fun `who asks about someone learns that they are online, and when they left`() = withApp { h ->
        val a = h.join("A"); val b = h.join("B")
        h.socket(a.authToken) {
            val watcher = this
            arrive(); sendFrame(ClientFrame.Watch(listOf(b.userId)))
            assertEquals(ServerFrame.Presence(b.userId, false, null), presence(), "never seen yet")
            h.socket(b.authToken) {
                arrive()
                assertEquals(ServerFrame.Presence(b.userId, true, null), watcher.presence())
                sendFrame(ClientFrame.Presence(false))
                val left = watcher.presence()
                assertEquals(b.userId to false, left.userId to left.online)
                assertTrue(recent(left.lastSeen), "last seen ${left.lastSeen}")
                sendFrame(ClientFrame.Presence(true))
                assertEquals(ServerFrame.Presence(b.userId, true, null), watcher.presence())
            }
        }
    }

    @Test fun `losing the connection counts as leaving`() = withApp { h ->
        val a = h.join("A"); val b = h.join("B")
        h.socket(a.authToken) {
            val watcher = this
            arrive(); sendFrame(ClientFrame.Watch(listOf(b.userId))); presence()
            h.socket(b.authToken) { arrive(); assertTrue(watcher.presence().online) }
            val left = watcher.presence()
            assertEquals(false, left.online); assertTrue(recent(left.lastSeen))
        }
    }

    @Test fun `a connection with the app closed is not online`() = withApp { h ->
        val a = h.join("A"); val b = h.join("B")
        h.socket(b.authToken) {
            arrive(open = false)
            h.socket(a.authToken) {
                arrive(); sendFrame(ClientFrame.Watch(listOf(b.userId)))
                assertEquals(ServerFrame.Presence(b.userId, false, null), presence())
            }
        }
    }

    @Test fun `when someone was last seen is still known later, also after the server was started again`() = withApp { h ->
        val a = h.join("A"); val b = h.join("B")
        h.socket(b.authToken) { arrive(); sendFrame(ClientFrame.Presence(false)); delay(150) }
        var seen: Long? = null
        h.socket(a.authToken) {
            arrive(); sendFrame(ClientFrame.Watch(listOf(b.userId)))
            seen = presence().lastSeen
            assertTrue(recent(seen))
        }
        // what a freshly started server reads
        assertEquals(seen, Deps(h.deps.db, h.deps.config).users.lastSeen(listOf(UUID.fromString(b.userId)))[UUID.fromString(b.userId)])
    }

    @Test fun `someone who does not share it is not shown, and what was known of them is forgotten`() = withApp { h ->
        val a = h.join("A"); val b = h.join("B")
        h.socket(b.authToken) { arrive(); sendFrame(ClientFrame.Presence(false)); delay(150) }
        h.socket(a.authToken) {
            val watcher = this
            arrive(); sendFrame(ClientFrame.Watch(listOf(b.userId)))
            assertNotNull(presence().lastSeen)
            h.socket(b.authToken) {
                backlog(); sendFrame(ClientFrame.Presence(true, share = false))
                assertEquals(ServerFrame.Presence(b.userId, false, null), watcher.presence())
            }
            assertNull(watcher.nextOrNull(), "leaving says nothing either")
            sendFrame(ClientFrame.Watch(listOf(b.userId)))
            assertEquals(ServerFrame.Presence(b.userId, false, null), presence())
        }
    }

    @Test fun `who does not share their own is told nothing about others`() = withApp { h ->
        val a = h.join("A"); val b = h.join("B")
        h.socket(b.authToken) {
            arrive()
            h.socket(a.authToken) {
                backlog(); sendFrame(ClientFrame.Watch(listOf(b.userId)))
                assertNull(nextOrNull(), "has not said that it shares")
                sendFrame(ClientFrame.Presence(true, share = false)); sendFrame(ClientFrame.Watch(listOf(b.userId)))
                assertNull(nextOrNull())
            }
        }
    }

    @Test fun `nobody is told without asking, and asking for nobody ends it`() = withApp { h ->
        val a = h.join("A"); val b = h.join("B"); val c = h.join("C")
        h.socket(a.authToken) {
            val watcher = this
            arrive()
            h.socket(b.authToken) { arrive(); sendFrame(ClientFrame.Presence(false)); delay(100) }
            assertNull(watcher.nextOrNull(), "did not ask")
            sendFrame(ClientFrame.Watch(listOf(b.userId))); presence()
            h.socket(c.authToken) { arrive(); delay(100) }
            assertNull(watcher.nextOrNull(), "asked about B, not C")
            sendFrame(ClientFrame.Watch(emptyList()))
            h.socket(b.authToken) { arrive(); delay(100) }
            assertNull(watcher.nextOrNull(), "no longer asking")
        }
    }

    @Test fun `asking about strangers, nonsense or half the world does no harm`() = withApp { h ->
        val a = h.join("A"); val b = h.join("B")
        h.socket(a.authToken) {
            arrive()
            val stranger = UUID.randomUUID().toString()
            sendFrame(ClientFrame.Watch(listOf("not-an-id", stranger)))
            assertEquals(ServerFrame.Presence(stranger, false, null), presence())
            assertNull(nextOrNull())
            sendFrame(ClientFrame.Watch(List(5000) { UUID.randomUUID().toString() } + b.userId))
            val told = generateSequence { runCatching { kotlinx.coroutines.runBlocking { nextOrNull(300) } }.getOrNull() }.count()
            assertTrue(told <= 50, "told about $told")
            // and the connection still works
            sendFrame(ClientFrame.Watch(listOf(b.userId)))
            assertEquals(ServerFrame.Presence(b.userId, false, null), presence())
        }
    }

    @Test fun `a phone that reconnects stays online - its old connection does not speak for it when it ends`() = withApp { h ->
        val a = h.join("A"); val b = h.join("B"); val bId = UUID.fromString(b.userId)
        h.socket(a.authToken) {
            val watcher = this
            arrive(); sendFrame(ClientFrame.Watch(listOf(b.userId))); presence()
            h.socket(b.authToken) {
                arrive(); assertTrue(watcher.presence().online)
                h.socket(b.authToken) {            // the same phone again, e.g. after changing networks: the first is closed
                    backlog()
                    assertNull(watcher.nextOrNull(600), "nothing changed for whoever watches")
                    sendFrame(ClientFrame.Presence(true))
                    assertNull(watcher.nextOrNull(300))
                    // and now the owner keeps it to themselves: the old connection must not bring "last seen" back
                    sendFrame(ClientFrame.Presence(true, share = false))
                    assertEquals(ServerFrame.Presence(b.userId, false, null), watcher.presence())
                }
            }
            assertNull(watcher.nextOrNull(400))
            assertEquals(emptyMap(), h.deps.users.lastSeen(listOf(bId)))
        }
    }

    @Test fun `saying the same thing again changes nothing and tells nobody`() = withApp { h ->
        val a = h.join("A"); val b = h.join("B")
        h.socket(a.authToken) {
            val watcher = this
            arrive(); sendFrame(ClientFrame.Watch(listOf(b.userId))); presence()
            h.socket(b.authToken) {
                backlog()
                repeat(5) { sendFrame(ClientFrame.Presence(true, share = false)) }
                assertEquals(ServerFrame.Presence(b.userId, false, null), watcher.presence())
                assertNull(watcher.nextOrNull(400), "once is enough")
                repeat(3) { sendFrame(ClientFrame.Presence(true)) }
                assertTrue(watcher.presence().online)
                assertNull(watcher.nextOrNull(400))
            }
        }
    }

    @Test fun `a phone that knows none of this is sent none of it`() = withApp { h ->
        val a = h.join("A"); val b = h.join("B")
        h.socket(a.authToken) {
            val old = this
            backlog()
            h.socket(b.authToken) { arrive(); sendFrame(ClientFrame.Presence(false)); delay(100) }
            assertNull(old.nextOrNull())
        }
    }

    // ---- blocked people

    private fun id(s: String) = UUID.fromString(s)

    @Test fun `between someone and a person they blocked nobody is shown to the other`() = withApp { h ->
        val a = h.join("A"); val b = h.join("B")
        h.socket(a.authToken) {
            val blocked = this
            arrive(); sendFrame(ClientFrame.Watch(listOf(b.userId))); presence()
            h.socket(b.authToken) {
                arrive(); assertEquals(ServerFrame.Presence(b.userId, true, null), blocked.presence())
                sendFrame(ClientFrame.Watch(listOf(a.userId))); assertEquals(ServerFrame.Presence(a.userId, true, null), presence())
                sendFrame(ClientFrame.Blocked(listOf(a.userId)))
                assertEquals(ServerFrame.Presence(b.userId, false, null), blocked.presence(), "the one who is blocked is told at once that there is nothing to see")
                assertEquals(ServerFrame.Presence(a.userId, false, null), presence(), "and the one who blocked sees nothing of them either")
                // asking again changes nothing, and comings and goings are not told
                blocked.sendFrame(ClientFrame.Watch(listOf(b.userId))); assertEquals(ServerFrame.Presence(b.userId, false, null), blocked.presence())
                sendFrame(ClientFrame.Presence(false)); sendFrame(ClientFrame.Presence(true))
                sendFrame(ClientFrame.Blocked(emptyList()))
                assertEquals(ServerFrame.Presence(b.userId, true, null), blocked.presence(), "unblocked: shown again as things stand now, and nothing was told in between")
                assertEquals(ServerFrame.Presence(a.userId, true, null), presence())
            }
        }
    }

    @Test fun `who is blocked is kept, also after the server was started again`() = withApp { h ->
        val a = h.join("A"); val b = h.join("B"); val c = h.join("C")
        h.socket(b.authToken) {
            arrive()
            sendFrame(ClientFrame.Blocked(listOf(a.userId, "not an id", b.userId, UUID.randomUUID().toString(), c.userId)))
            sendFrame(ClientFrame.Blocked(listOf(a.userId)))
            sendFrame(ClientFrame.Watch(listOf(a.userId))); presence()
        }
        assertEquals(mapOf(id(b.userId) to setOf(id(a.userId))), Deps(h.deps.db, h.deps.config).blocks.all(), "only the last list counts; no strangers, not oneself")
        h.socket(b.authToken) {
            arrive()
            h.socket(a.authToken) {
                arrive(); sendFrame(ClientFrame.Watch(listOf(b.userId, c.userId)))
                assertEquals(ServerFrame.Presence(b.userId, false, null), presence())
                assertEquals(ServerFrame.Presence(c.userId, false, null), presence())
            }
        }
    }

    @Test fun `someone who is removed takes their blocks with them`() = withApp { h ->
        val a = h.join("A"); val b = h.join("B")
        h.socket(b.authToken) { arrive(); sendFrame(ClientFrame.Blocked(listOf(a.userId))); sendFrame(ClientFrame.Watch(emptyList())); delay(200) }
        assertEquals(1, h.deps.blocks.all().size)
        h.deps.db.tx { c -> c.prepareStatement("DELETE FROM users WHERE id = ?").use { it.setObject(1, id(a.userId)); it.executeUpdate() } }
        assertEquals(emptyMap(), h.deps.blocks.all())
    }
}
