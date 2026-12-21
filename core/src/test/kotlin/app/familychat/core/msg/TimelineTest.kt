package app.familychat.core.msg

import java.time.LocalDate
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals

class TimelineTest {
    private val dayMs = 86_400_000L
    private fun out(id: String, at: Long) = ChatMessage(id, "peer", true, "x", at, null, MsgStatus.SENT)
    private fun inc(id: String, serverAt: Long) = ChatMessage(id, "peer", false, "x", serverAt, serverAt, MsgStatus.RECEIVED)

    @Test fun `a date line appears where the day changes`() {
        val items = chatTimeline(listOf(out("a", 10), out("b", 20), inc("c", dayMs + 5)), ZoneOffset.UTC)
        assertEquals(
            listOf("day 1970-01-01", "a", "b", "day 1970-01-02", "c"),
            items.map { if (it is TimelineItem.Day) "day ${it.date}" else (it as TimelineItem.Msg).message.id },
        )
    }

    // Stored order is arrival order: a message typed offline today sits before yesterday's backlog, so a day can come back.
    @Test fun `every row keeps a unique key when the same day shows up twice`() {
        val items = chatTimeline(listOf(out("typed-offline", dayMs + 100), inc("backlog", 50), out("later", dayMs + 200)), ZoneOffset.UTC)
        assertEquals(listOf(LocalDate.of(1970, 1, 2), LocalDate.of(1970, 1, 1), LocalDate.of(1970, 1, 2)),
            items.filterIsInstance<TimelineItem.Day>().map { it.date })
        assertEquals(items.size, items.map { it.key }.toSet().size, "duplicate keys: ${items.map { it.key }}")
    }

    @Test fun `an incoming and an outgoing message with the same id are different rows`() {
        val items = chatTimeline(listOf(out("same", 10), inc("same", 20)), ZoneOffset.UTC)
        assertEquals(items.size, items.map { it.key }.toSet().size)
    }
}
