package app.familychat.protocol

import kotlinx.serialization.encodeToString
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PresenceFramesTest {
    private inline fun <reified T> again(f: T): T = WireJson.decodeFromString<T>(WireJson.encodeToString<T>(f))

    @Test fun `a phone says whether its owner has the app open, and whom it wants to hear about`() {
        assertEquals(ClientFrame.Presence(true), again<ClientFrame>(ClientFrame.Presence(true)))
        assertEquals(ClientFrame.Presence(false, share = false), again<ClientFrame>(ClientFrame.Presence(false, share = false)))
        assertEquals(ClientFrame.Watch(listOf("u1", "u2")), again<ClientFrame>(ClientFrame.Watch(listOf("u1", "u2"))))
        assertEquals(ClientFrame.Blocked(listOf("u1")), again<ClientFrame>(ClientFrame.Blocked(listOf("u1"))))
        assertEquals("""{"t":"blocked","userIds":[]}""", WireJson.encodeToString<ClientFrame>(ClientFrame.Blocked(emptyList())))
        assertTrue((WireJson.decodeFromString<ClientFrame>("""{"t":"presence","online":true}""") as ClientFrame.Presence).share)
    }

    @Test fun `the server says who is online, or when they were last`() {
        assertEquals(ServerFrame.Presence("u1", true), again<ServerFrame>(ServerFrame.Presence("u1", true)))
        assertEquals(ServerFrame.Presence("u1", false, 1234L), again<ServerFrame>(ServerFrame.Presence("u1", false, 1234L)))
        assertNull((WireJson.decodeFromString<ServerFrame>("""{"t":"presence","userId":"u1","online":false}""") as ServerFrame.Presence).lastSeen)
    }
}
