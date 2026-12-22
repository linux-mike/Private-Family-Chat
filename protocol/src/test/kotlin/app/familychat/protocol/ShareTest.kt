package app.familychat.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ShareTest {
    private fun text(share: Share?) = Content.Text("m1", "words", 5, share = share)
    private fun roundTrip(c: Content) = contentFromPaddedBytes(c.toPaddedBytes())

    @Test fun `a message carries a place, a contact, a poll or an event`() {
        val place = Share(location = SharedLocation(48.137, 11.575, 12f, "Marienplatz"))
        assertEquals(text(place), roundTrip(text(place)))
        val poll = Share(poll = Poll("Pizza or pasta?", listOf("Pizza", "Pasta"), multiple = false))
        assertEquals(text(poll), roundTrip(text(poll)))
        val event = Share(event = Event("Birthday", "Bring cake", 1_800_000_000_000, 1_800_000_360_000, "At home"))
        assertEquals(text(event), roundTrip(text(event)))
        val card = Share(contact = ContactCard("Anna Example", listOf("+49 170 0000000"), listOf("anna@example.org")))
        assertEquals(text(card), roundTrip(text(card)))
    }

    @Test fun `an app that does not know about shares reads the words and nothing else`() {
        // what an older app does: unknown keys are skipped
        val json = """{"t":"text","id":"m1","body":"📊 Pizza or pasta?","sentAt":5,"share":{"poll":{"question":"Pizza or pasta?","options":["Pizza","Pasta"]}},"somethingNewer":{"a":1}}"""
        val c = contentFromJson(json) as Content.Text
        assertEquals("📊 Pizza or pasta?", c.body)
        assertEquals(listOf("Pizza", "Pasta"), c.share?.poll?.options)
        // and a share of a kind this version does not know leaves an empty share behind, not a broken message
        val newer = contentFromJson("""{"t":"text","id":"m1","body":"words","sentAt":5,"share":{"hologram":{"x":1}}}""") as Content.Text
        assertNull(newer.share?.sanitized())
    }

    @Test fun `a place must be on the globe`() {
        assertNotNull(Share(location = SharedLocation(-90.0, 180.0)).sanitized())
        assertNull(Share(location = SharedLocation(90.5, 0.0)).sanitized())
        assertNull(Share(location = SharedLocation(0.0, -181.0)).sanitized())
        assertNull(Share(location = SharedLocation(Double.NaN, 0.0)).sanitized())
        val s = Share(location = SharedLocation(1.0, 2.0, accuracy = -5f, name = " x".repeat(400), map = "not base64!")).sanitized()!!.location!!
        assertNull(s.accuracy); assertNull(s.map)
        assertTrue(s.name.length <= MAX_PLACE_NAME)
    }

    @Test fun `a live place says until when, for eight hours at most`() {
        val now = 1_000_000L
        assertEquals(now + 3_600_000, Share(location = SharedLocation(1.0, 2.0, liveUntil = now + 3_600_000)).sanitized(now)!!.location!!.liveUntil)
        assertEquals(now + MAX_LIVE_MS, Share(location = SharedLocation(1.0, 2.0, liveUntil = now + 99 * 3_600_000L)).sanitized(now)!!.location!!.liveUntil, "cut down to the longest there is")
        assertNull(Share(location = SharedLocation(1.0, 2.0, liveUntil = -4)).sanitized(now)!!.location!!.liveUntil)
    }

    @Test fun `a poll has a question and two to twelve different answers`() {
        assertNull(Share(poll = Poll("", listOf("a", "b"))).sanitized())
        assertNull(Share(poll = Poll("q", listOf("a"))).sanitized())
        assertNull(Share(poll = Poll("q", listOf("a", " a "))).sanitized(), "the same answer twice is one answer")
        assertNull(Share(poll = Poll("q", (1..13).map { "o$it" })).sanitized())
        val p = Share(poll = Poll("  q  ", listOf(" a ", "", "b", "c".repeat(500)))).sanitized()!!.poll!!
        assertEquals("q", p.question)
        assertEquals(listOf("a", "b", "c".repeat(MAX_POLL_OPTION)), p.options)
    }

    @Test fun `an event has a name and a time, and ends after it starts`() {
        assertNull(Share(event = Event(" ", startsAt = 10)).sanitized())
        assertNull(Share(event = Event("x", startsAt = -1)).sanitized())
        val e = Share(event = Event("x".repeat(500), "d".repeat(5000), 100, 50, "p".repeat(900))).sanitized()!!.event!!
        assertEquals(MAX_EVENT_TITLE, e.title.length); assertEquals(MAX_EVENT_DESCRIPTION, e.description.length); assertEquals(MAX_PLACE_NAME, e.place.length)
        assertNull(e.endsAt, "an end before the start is no end")
    }

    @Test fun `a contact card has a name and keeps only what looks like numbers and addresses`() {
        assertNull(Share(contact = ContactCard(" ")).sanitized())
        val c = Share(contact = ContactCard(" Anna ", listOf("+49 (170) 00-00", "call me", ""), listOf("anna@example.org", "nonsense", "a b@c.de"), userId = "not-a-user-id")).sanitized()!!.contact!!
        assertEquals("Anna", c.name)
        assertEquals(listOf("+49 (170) 00-00"), c.phones)
        assertEquals(listOf("anna@example.org"), c.emails)
        assertNull(c.userId)
        assertEquals("0f8fad5b-d9cb-469f-a165-70867728950e", Share(contact = ContactCard("B", userId = "0f8fad5b-d9cb-469f-a165-70867728950e")).sanitized()!!.contact!!.userId)
    }

    @Test fun `a share is one thing`() {
        val both = Share(poll = Poll("q", listOf("a", "b")), event = Event("x", startsAt = 10)).sanitized()!!
        assertNotNull(both.poll); assertNull(both.event)
    }

    @Test fun `votes, answers to an event and a new position are changes to the message`() {
        fun change(kind: String, value: String) = Content.Change("c1", "m1", kind, value, sentAt = 7).sanitized()
        assertEquals(setOf(0, 2), change(Content.Change.VOTE, "0,2")!!.votes())
        assertEquals(emptySet(), change(Content.Change.VOTE, "")!!.votes())
        assertNull(change(Content.Change.VOTE, "0,x"))
        assertNull(change(Content.Change.VOTE, "0,99"))
        assertNotNull(change(Content.Change.RSVP, Content.Change.GOING))
        assertNotNull(change(Content.Change.RSVP, Content.Change.MAYBE))
        assertNotNull(change(Content.Change.RSVP, Content.Change.NOT_GOING))
        assertNotNull(change(Content.Change.RSVP, ""))
        assertNull(change(Content.Change.RSVP, "perhaps"))
        assertEquals("", change(Content.Change.CANCEL, "anything")!!.value)
        assertEquals(Position(48.5, 11.25, 8f), change(Content.Change.MOVED, "48.5,11.25,8.0")!!.position())
        assertNull(change(Content.Change.MOVED, "")!!.position(), "empty: sharing has stopped")
        assertNull(change(Content.Change.MOVED, "91,0,1"))
        assertNull(change(Content.Change.MOVED, "a,b,c"))
    }

    @Test fun `a message without a share is written exactly as before`() {
        val json = Content.Text("m1", "words", 5).toJson()
        assertTrue("share" !in json, json)
        assertTrue("\"share\":{" in text(Share(poll = Poll("q", listOf("a", "b")))).toJson())
    }

    @Test fun `a share this version cannot read leaves the message with its words`() {
        // a later version may write a kind of share differently: the message must still arrive, as its words
        for (share in listOf("""{"poll":{"question":"q"}}""", """{"poll":{"question":7,"options":"x"}}""", """{"event":{"title":"t"}}""",
                             """{"location":{"name":"somewhere"}}""", """{"contact":{}}""", """"soon"""", "[1,2]")) {
            val read = contentFromJson("""{"t":"text","id":"m1","body":"words","sentAt":5,"share":$share}""") as Content.Text
            assertEquals("words", read.body, share)
            assertNull(read.share, share)
        }
        val fine = contentFromJson("""{"t":"text","id":"m1","body":"words","sentAt":5,"share":{"poll":{"question":"q","options":["a","b"]}}}""") as Content.Text
        assertEquals(Poll("q", listOf("a", "b")), fine.share?.poll)
        assertNull((contentFromJson("""{"t":"text","id":"m1","body":"words","sentAt":5,"share":null}""") as Content.Text).share)
    }

    @Test fun `what was checked once reads the same on every phone`() {
        // the answers of a poll are named by their place: every phone must count the same places
        val long = "x".repeat(MAX_POLL_OPTION - 1) + "  tail"
        val poll = Share(poll = Poll(" q".repeat(200), listOf(long, "x".repeat(MAX_POLL_OPTION - 1), "b"))).sanitized()!!
        assertEquals(poll, poll.sanitized())
        val event = Share(event = Event("t".repeat(MAX_EVENT_TITLE - 1) + "  z", "d", 1_800_000_000_000, place = "p".repeat(MAX_PLACE_NAME - 1) + "  z")).sanitized()!!
        assertEquals(event, event.sanitized())
        val card = Share(contact = ContactCard("n".repeat(MAX_CONTACT_NAME - 1) + "  z", listOf("+49 170 0000000"))).sanitized()!!
        assertEquals(card, card.sanitized())
    }

    @Test fun `an event can carry a call, and only a real call link counts as one`() {
        val link = CallLink("3f2a9c1e-5b7d-4e8a-9f01-23456789abcd", video = true)
        val e = Share(event = Event("Family call", startsAt = 1_800_000_000_000, call = link.code())).sanitized()!!.event!!
        assertEquals(link.code(), e.call)
        assertEquals(link, e.callLink())
        assertEquals(text(Share(event = e)), roundTrip(text(Share(event = e))))
        for (bad in listOf("hello", "https://elsewhere.example.org/c/#" + link.code(), link.code().uppercase(), link.code() + "x", link.code().dropLast(1), " " + link.code())) {
            val cleaned = Share(event = Event("t", startsAt = 1_800_000_000_000, call = bad)).sanitized()!!.event!!
            assertEquals("", cleaned.call, bad); assertNull(cleaned.callLink(), bad)
        }
        assertNull(Event("t", startsAt = 1_800_000_000_000).callLink())
        // a phone that does not know of calls in events reads the event all the same
        val old = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }.decodeFromString(Share.serializer(), """{"event":{"title":"t","startsAt":1800000000000,"call":"${link.code()}","later":1}}""")
        assertEquals("t", old.event?.title)
    }

    @Test fun `an event its writer sends as called off stays called off`() {
        // only its writer sends an event, and sends it again to a phone that missed it
        assertEquals(true, Share(event = Event("t", startsAt = 1_800_000_000_000, cancelled = true)).sanitized()?.event?.cancelled)
    }

    @Test fun `a position whose accuracy is no number of metres is no position`() {
        assertTrue(Position(1.0, 2.0, 15f).valid()); assertTrue(Position(1.0, 2.0).valid())
        for (bad in listOf(Float.NaN, Float.POSITIVE_INFINITY, -1f, 1e9f)) assertTrue(!Position(1.0, 2.0, bad).valid(), "$bad")
        fun moved(v: String) = Content.Change("c1", "m1", Content.Change.MOVED, v, 5).sanitized()?.position()
        assertEquals(Position(1.0, 2.0, 15f), moved("1.0,2.0,15.0"))
        for (bad in listOf("1.0,2.0,NaN", "1.0,2.0,Infinity", "1.0,2.0,-3", "NaN,2.0", "1.0,2.0,1e12")) assertNull(moved(bad), bad)
    }
}
