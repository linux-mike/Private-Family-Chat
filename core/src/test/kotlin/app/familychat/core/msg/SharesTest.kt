package app.familychat.core.msg

import app.familychat.protocol.Content
import app.familychat.protocol.Event
import app.familychat.protocol.Poll
import app.familychat.protocol.Share
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals

class SharesTest {
    @Test fun `a place without a name is called by the words of the phone's language`() {
        val here = Share(location = app.familychat.protocol.SharedLocation(48.137, 11.575))
        val live = Share(location = app.familychat.protocol.SharedLocation(48.137, 11.575, liveUntil = 5_000_000))
        assertEquals("📍 Location", shareWords(here).substringBefore('\n'))
        assertEquals("📍 Live location", shareWords(live).substringBefore('\n'))
        val german = PlaceWords("Standort", "Live-Standort")
        assertEquals("📍 Standort", shareWords(here, words = german).substringBefore('\n'))
        assertEquals("📍 Live-Standort", shareWords(live, words = german).substringBefore('\n'))
        // a place that has a name keeps it, in any language
        assertEquals("📍 Marienplatz", shareWords(Share(location = app.familychat.protocol.SharedLocation(48.137, 11.575, name = "Marienplatz")), words = german).substringBefore('\n'))
    }

    private val poll = Poll("When?", listOf("Sat", "Sun", "Never"))

    @Test fun `a poll counts who chose which answer, in the order of the answers`() {
        val t = tally(poll, mapOf("a" to "0,1", "b" to "1", "c" to "", "d" to "7", "e" to "x"))
        assertEquals(listOf(listOf("a"), listOf("a", "b"), emptyList()), t.voters)
        assertEquals(2, t.people, "only who chose something counts as having voted")
        assertEquals(listOf(0.5f, 1f, 0f), t.shares, "an answer's bar: its share of the people who voted")
    }

    @Test fun `a poll nobody answered has empty bars`() {
        assertEquals(listOf(0f, 0f, 0f), tally(poll, emptyMap()).shares)
    }

    @Test fun `tapping an answer chooses it, tapping it again takes it back`() {
        assertEquals(setOf(1), tapped(poll, emptySet(), 1))
        assertEquals(setOf(0, 1), tapped(poll, setOf(1), 0))
        assertEquals(setOf(0), tapped(poll, setOf(0, 1), 1))
        val one = poll.copy(multiple = false)
        assertEquals(setOf(2), tapped(one, setOf(0), 2), "where only one answer is allowed, the new one replaces the old")
        assertEquals(emptySet(), tapped(one, setOf(2), 2))
    }

    @Test fun `what someone chose is read from their answer`() {
        assertEquals(setOf(0, 2), chosen(poll, "0,2"))
        assertEquals(emptySet(), chosen(poll, null))
        assertEquals(setOf(1), chosen(poll, "1,9"), "an answer the poll does not have is not one")
    }

    @Test fun `an event knows who comes, who may come and who does not`() {
        val a = attendance(mapOf("a" to Content.Change.GOING, "b" to Content.Change.MAYBE, "c" to Content.Change.NOT_GOING, "d" to Content.Change.GOING, "e" to "whatever"))
        assertEquals(listOf("a", "d"), a.going); assertEquals(listOf("b"), a.maybe); assertEquals(listOf("c"), a.notGoing)
    }

    @Test fun `the words of an event give its day and time and say which clock they are on`() {
        // the words are all an older app shows, and they are read far away too: a time without its clock is a wrong time
        val zone = ZoneId.of("Europe/Berlin")
        val start = java.time.ZonedDateTime.of(2026, 12, 24, 18, 0, 0, 0, zone).toInstant().toEpochMilli()
        assertEquals("📅 Christmas\n2026-12-24 18:00 – 21:30 (UTC+1)\nAt home\nBring cake",
            shareWords(Share(event = Event("Christmas", "Bring cake", start, start + 210 * 60_000, "At home")), zone))
        assertEquals("📅 Trip\n2026-12-24 18:00 – 2026-12-26 18:00 (UTC+1)", shareWords(Share(event = Event("Trip", startsAt = start, endsAt = start + 48 * 3_600_000L)), zone))
        assertEquals("📅 Call\n2026-12-24 18:00 (UTC+1)", shareWords(Share(event = Event("Call", startsAt = start)), zone))
        assertEquals("📅 Call\n2026-12-24 14:00 (UTC-3)", shareWords(Share(event = Event("Call", startsAt = start)), ZoneId.of("America/Sao_Paulo")))
        assertEquals("📅 Call\n2026-12-24 17:00 (UTC)", shareWords(Share(event = Event("Call", startsAt = start)), java.time.ZoneOffset.UTC))
        assertEquals("📅 Call\n2026-12-24 22:30 (UTC+5:30)", shareWords(Share(event = Event("Call", startsAt = start)), ZoneId.of("Asia/Kolkata")))
    }

    @Test fun `the first line of its words is what the chat list shows of a share`() {
        assertEquals("📊 When?", firstLine("📊 When?\n• Sat\n• Sun"))
        assertEquals("plain", firstLine("plain"))
    }
}
