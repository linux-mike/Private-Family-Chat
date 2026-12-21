package app.familychat.core.msg

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** One row of a chat screen: a message, or the date line above a run of messages from the same day. */
sealed interface TimelineItem {
    /** Unique within one timeline; list UIs use it to tell rows apart. */
    val key: String
    data class Msg(val message: ChatMessage) : TimelineItem {
        override val key = (if (message.outgoing) "o:" else "i:") + message.id
    }
    /** [firstMessageKey] makes the key unique: the same day can come back later in a chat (stored order is arrival order). */
    data class Day(val date: LocalDate, val firstMessageKey: String) : TimelineItem {
        override val key = "d:$date:$firstMessageKey"
    }
}

/** Shown time is when the message reached this phone's view of the conversation; the sender's clock is not trusted for ordering. */
fun ChatMessage.shownAt(): Long = if (outgoing) sentAt else (serverTimestamp ?: sentAt)

/** Messages in stored order, oldest first, with a date line wherever the day changes. */
fun chatTimeline(messages: List<ChatMessage>, zone: ZoneId): List<TimelineItem> {
    val out = ArrayList<TimelineItem>(messages.size + 8)
    var last: LocalDate? = null
    for (m in messages) {
        val d = Instant.ofEpochMilli(m.shownAt()).atZone(zone).toLocalDate()
        val row = TimelineItem.Msg(m)
        if (d != last) { out += TimelineItem.Day(d, row.key); last = d }
        out += row
    }
    return out
}
