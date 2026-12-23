package app.familychat.e2e

import app.familychat.core.call.CallMember
import app.familychat.core.call.CallPhase
import app.familychat.core.msg.Group
import app.familychat.core.net.ConnState
import app.familychat.protocol.CallLink
import app.familychat.core.call.RoomEntry
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Showing one's screen in a call: it takes the place of the camera picture, and the others are told that what they
 * see is a screen. Real server, real encryption, several phones; only sound and picture are stood in for.
 */
class ScreenShareEndToEndTest {
    private fun server(block: suspend TestServer.() -> Unit) = runBlocking { TestServer().use { it.block() } }
    private suspend fun TestClient.connected() = eventually { assertEquals(ConnState.CONNECTED, connection.state.value) }
    private suspend fun TestServer.people(vararg names: String): List<TestClient> = names.map { client(it) }.onEach { it.connected() }
    private suspend fun TestServer.family(vararg names: String): Pair<Group, List<TestClient>> {
        val all = people(*names)
        val g = all[0].engine.createGroup("Family", all.drop(1).map { it.userId })
        eventually { for (p in all) assertEquals(all.size, p.groups.group(g.id)?.members?.size) }
        return g to all
    }

    private val TestClient.call get() = calls.state.value
    private val TestClient.phase get() = call?.phase
    private fun TestClient.hears(): Set<String> = call?.takeUnless { it.over }?.members.orEmpty().filter { it.connected }.map { it.userId }.toSet()
    private fun TestClient.sees(other: TestClient): CallMember? = call?.members?.firstOrNull { it.userId == other.userId }
    private suspend fun talking(a: TestClient, b: TestClient, video: Boolean = false) {
        assertTrue(a.calls.call(b.userId, video))
        eventually { assertEquals(CallPhase.RINGING_HERE, b.phase) }
        b.calls.accept()
        eventually { assertEquals(CallPhase.ACTIVE, a.phase); assertEquals(CallPhase.ACTIVE, b.phase) }
    }
    private suspend fun together(vararg those: TestClient) = eventually {
        val ids = those.map { it.userId }.toSet()
        for (p in those) { assertEquals(CallPhase.ACTIVE, p.phase); assertEquals(ids - p.userId, p.hears()) }
    }

    @Test fun `a screen shown in a call arrives as a screen, and is gone again when the showing stops`() = server {
        val (a, b) = people("A", "B")
        talking(a, b)
        assertTrue(a.calls.setScreen(true))
        eventually { assertEquals(true, a.call?.screen); assertEquals(true, b.call?.peerScreen); assertEquals(true, b.call?.peerCamera, "there is a picture to show") }
        assertTrue("screen:true" in a.media.log)
        assertEquals(false, a.call?.camera); assertEquals(false, b.call?.screen); assertEquals(false, a.call?.peerScreen)
        assertTrue(a.calls.setScreen(true), "asking again changes nothing")
        assertEquals(1, a.media.log.count { it == "screen:true" })
        assertTrue(a.calls.setScreen(false))
        eventually { assertEquals(false, a.call?.screen); assertEquals(false, b.call?.peerScreen); assertEquals(false, b.call?.peerCamera, "a voice call again") }
        assertTrue("screen:false" in a.media.log)
        assertEquals(CallPhase.ACTIVE, b.phase)
    }

    @Test fun `the screen takes the camera's place and gives it back`() = server {
        val (a, b) = people("A", "B")
        talking(a, b, video = true)
        assertEquals(true, a.call?.camera)
        assertTrue(a.calls.setScreen(true))
        eventually { assertEquals(true, b.call?.peerScreen) }
        assertEquals(false, a.call?.camera, "one picture at a time"); assertEquals(true, b.call?.peerCamera)
        assertTrue(a.media.log.indexOf("screen:true") < a.media.log.lastIndexOf("camera:false"), "the camera goes off once the screen is shown: ${a.media.log}")
        assertTrue(a.calls.setScreen(false))
        eventually { assertEquals(false, b.call?.peerScreen); assertEquals(true, b.call?.peerCamera) }
        assertEquals(true, a.call?.camera); assertEquals("camera:true", a.media.log.last { it.startsWith("camera:") })
    }

    @Test fun `turning the camera on ends the showing of the screen`() = server {
        val (a, b) = people("A", "B")
        talking(a, b)
        assertTrue(a.calls.setScreen(true))
        eventually { assertEquals(true, b.call?.peerScreen) }
        a.calls.setCamera(true)
        eventually { assertEquals(false, b.call?.peerScreen); assertEquals(true, b.call?.peerCamera) }
        assertEquals(true, a.call?.camera); assertEquals(false, a.call?.screen)
        assertTrue("screen:false" in a.media.log)
        // and what was before the screen is forgotten: stopping "again" brings no camera state back
        a.calls.setCamera(false)
        assertTrue(a.calls.setScreen(false))
        eventually { assertEquals(false, b.call?.peerCamera) }
        assertEquals(false, a.call?.camera)
    }

    @Test fun `a screen is shown only in a call that runs, and only if the phone lets it`() = server {
        val (a, b) = people("A", "B")
        assertFalse(a.calls.setScreen(true), "no call")
        assertTrue(a.calls.call(b.userId, false))
        eventually { assertEquals(CallPhase.RINGING_HERE, b.phase) }
        assertFalse(a.calls.setScreen(true), "it still rings"); assertFalse(b.calls.setScreen(true))
        b.calls.accept()
        eventually { assertEquals(CallPhase.ACTIVE, a.phase); assertEquals(CallPhase.ACTIVE, b.phase) }
        a.media.screenAllowed = false
        assertFalse(a.calls.setScreen(true), "the phone refuses")
        assertEquals(false, a.call?.screen)
        delay(300)
        assertEquals(false, b.call?.peerScreen); assertEquals(false, b.call?.peerCamera, "nothing was said to the other phone")
        assertTrue(a.media.log.none { it.startsWith("screen:") })
    }

    @Test fun `in a group's call everyone sees whose picture is a screen - also who comes in later`() = server {
        val (g, all) = family("A", "B", "C"); val (a, b, c) = all
        assertTrue(a.calls.callGroup(g.id, video = false))
        eventually { assertEquals(CallPhase.RINGING_HERE, b.phase); assertEquals(CallPhase.RINGING_HERE, c.phase) }
        b.calls.accept(); together(a, b)
        assertTrue(a.calls.setScreen(true))
        eventually { assertEquals(true, b.sees(a)?.screen); assertEquals(true, b.sees(a)?.camera) }
        assertEquals(true, a.call?.screen); assertEquals(false, a.sees(b)?.screen)
        c.calls.accept(); together(a, b, c)
        eventually { assertEquals(true, c.sees(a)?.screen); assertEquals(true, c.sees(a)?.camera); assertEquals(false, c.sees(b)?.screen) }
        assertTrue(a.calls.setScreen(false))
        eventually { assertEquals(false, b.sees(a)?.screen); assertEquals(false, c.sees(a)?.screen); assertEquals(false, c.sees(a)?.camera) }
    }

    @Test fun `two people can show their screens in a group's call, each to all`() = server {
        val (g, all) = family("A", "B", "C"); val (a, b, c) = all
        assertTrue(a.calls.callGroup(g.id, video = true))
        eventually { assertEquals(CallPhase.RINGING_HERE, b.phase); assertEquals(CallPhase.RINGING_HERE, c.phase) }
        b.calls.accept(); c.calls.accept(); together(a, b, c)
        assertTrue(a.calls.setScreen(true)); assertTrue(b.calls.setScreen(true))
        eventually {
            assertEquals(true, c.sees(a)?.screen); assertEquals(true, c.sees(b)?.screen)
            assertEquals(true, a.sees(b)?.screen); assertEquals(true, b.sees(a)?.screen)
        }
        assertEquals(false, a.call?.camera)
        assertTrue(b.calls.setScreen(false))
        eventually { assertEquals(false, c.sees(b)?.screen); assertEquals(true, c.sees(b)?.camera, "her camera is back"); assertEquals(true, c.sees(a)?.screen) }
    }

    @Test fun `a screen can be shown in the call of a link, once someone is there to see it`() = server {
        val (a, b) = people("A", "B")
        val link = CallLink.new(video = false)
        assertEquals(RoomEntry.IN, a.calls.joinRoom(link))
        assertFalse(a.calls.setScreen(true), "nobody there to see it")
        assertEquals(RoomEntry.IN, b.calls.joinRoom(link))
        together(a, b)
        assertTrue(a.calls.setScreen(true))
        eventually { assertEquals(true, b.sees(a)?.screen) }
    }

    @Test fun `a call that ends takes the showing with it`() = server {
        val (a, b) = people("A", "B")
        talking(a, b)
        assertTrue(a.calls.setScreen(true))
        eventually { assertEquals(true, b.call?.peerScreen) }
        b.calls.hangUp()
        eventually { assertEquals(CallPhase.ENDED, a.phase) }
        assertTrue("close" in a.media.log)
        assertFalse(a.calls.setScreen(true), "the call is over")
        talking(a, b)
        assertEquals(false, a.call?.screen); assertEquals(false, b.call?.peerScreen); assertEquals(false, b.call?.peerCamera)
    }
}
