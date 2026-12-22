package app.familychat.core.presence

import app.familychat.protocol.ClientFrame
import app.familychat.protocol.ServerFrame
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.test.Test
import kotlin.test.assertEquals

class PresenceTrackerTest {
    private val sent = ArrayList<ClientFrame>()
    private var connected = true
    private val t = PresenceTracker { f -> if (connected) sent += f; connected }
    private fun sentNow(): List<ClientFrame> = sent.toList().also { sent.clear() }

    @Test fun `after connecting the phone says how things are and whom it wants to hear about`() {
        t.setOpen(true); t.watch("bob"); sentNow()
        t.onConnected()
        assertEquals(listOf(ClientFrame.Presence(true), ClientFrame.Watch(listOf("bob"))), sentNow())
    }

    @Test fun `opening and closing the app is told once each`() {
        t.onConnected(); sentNow()
        t.setOpen(true); t.setOpen(true); t.setOpen(false)
        assertEquals(listOf<ClientFrame>(ClientFrame.Presence(true), ClientFrame.Presence(false)), sentNow())
    }

    @Test fun `what the server says about the watched person is kept, about anyone else it is not`() {
        t.onConnected(); t.watch("bob")
        t.onFrame(ServerFrame.Presence("bob", true))
        t.onFrame(ServerFrame.Presence("eve", true))
        assertEquals(mapOf("bob" to Seen(true, null)), t.seen.value)
        t.onFrame(ServerFrame.Presence("bob", false, 500))
        assertEquals(mapOf("bob" to Seen(false, 500)), t.seen.value)
    }

    @Test fun `leaving the chat ends the watch and forgets what was known`() {
        t.onConnected(); t.watch("bob"); t.onFrame(ServerFrame.Presence("bob", true)); sentNow()
        t.watch(null)
        assertEquals(listOf<ClientFrame>(ClientFrame.Watch(emptyList())), sentNow())
        assertEquals(emptyMap(), t.seen.value)
        t.onFrame(ServerFrame.Presence("bob", true))
        assertEquals(emptyMap(), t.seen.value, "a late answer is not kept")
    }

    @Test fun `without a connection nothing is known - it is asked again on the next`() {
        t.onConnected(); t.watch("bob"); t.onFrame(ServerFrame.Presence("bob", true))
        connected = false; t.onDisconnected(); sentNow()
        assertEquals(emptyMap(), t.seen.value)
        t.setOpen(true)
        connected = true; t.onConnected()
        assertEquals(listOf(ClientFrame.Presence(true), ClientFrame.Watch(listOf("bob"))), sentNow())
    }

    @Test fun `who keeps it to themselves says so, asks about nobody and keeps nothing`() {
        t.onConnected(); t.setOpen(true); t.watch("bob"); t.onFrame(ServerFrame.Presence("bob", true)); sentNow()
        t.setSharing(false)
        assertEquals(listOf<ClientFrame>(ClientFrame.Presence(true, share = false), ClientFrame.Watch(emptyList())), sentNow())
        assertEquals(emptyMap(), t.seen.value)
        t.onFrame(ServerFrame.Presence("bob", true))
        assertEquals(emptyMap(), t.seen.value)
        t.onConnected()
        assertEquals(listOf<ClientFrame>(ClientFrame.Presence(true, share = false)), sentNow())
        t.setSharing(true)
        assertEquals(listOf(ClientFrame.Presence(true), ClientFrame.Watch(listOf("bob"))), sentNow())
    }

    @Test fun `last seen is told by the day it was`() {
        val zone = ZoneId.of("Europe/Berlin")
        val now = ZonedDateTime.of(2026, 12, 22, 9, 30, 0, 0, zone)
        fun day(at: ZonedDateTime) = seenDay(at.toInstant().toEpochMilli(), now.toInstant().toEpochMilli(), zone)
        assertEquals(SeenDay.TODAY, day(now.minusMinutes(5)))
        assertEquals(SeenDay.TODAY, day(now.withHour(0).withMinute(1)))
        assertEquals(SeenDay.YESTERDAY, day(now.minusHours(10)))
        assertEquals(SeenDay.EARLIER, day(now.minusDays(2)))
        assertEquals(SeenDay.TODAY, day(now.plusMinutes(3)), "the server's clock may be a little ahead")
    }
}
