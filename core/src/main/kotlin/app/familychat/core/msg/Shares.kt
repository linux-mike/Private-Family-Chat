package app.familychat.core.msg

import app.familychat.protocol.Share
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val DAY_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.ROOT)
private val TIME = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)

/** A coordinate as it is written in a web address: plain digits, six places at most. */
fun coordinate(v: Double): String = String.format(Locale.ROOT, "%.6f", v).trimEnd('0').trimEnd('.')

/** Where a place is on the free map of the world, as a web address anyone can open. */
fun mapAddress(lat: Double, lon: Double): String =
    "https://www.openstreetmap.org/?mlat=${coordinate(lat)}&mlon=${coordinate(lon)}#map=16/${coordinate(lat)}/${coordinate(lon)}"

/** What a place that has no name is called — in the language of the phone that shows it. */
data class PlaceWords(val place: String = "Location", val live: String = "Live location")

/**
 * A share in plain words: what the message says to an app that does not know about shares, and what the chat
 * list, a notification, a quote and the search go by. [zone]: the times of an event are written as the sender sees them.
 * [words]: what a place without a name is called.
 */
fun shareWords(share: Share, zone: ZoneId = ZoneId.systemDefault(), words: PlaceWords = PlaceWords()): String {
    share.location?.let { p ->
        val title = p.name.ifEmpty { if (p.liveUntil != null) words.live else words.place }
        return "📍 $title\n${mapAddress(p.lat, p.lon)}"
    }
    share.contact?.let { c -> return (listOf("👤 ${c.name}") + c.phones + c.emails).joinToString("\n") }
    share.poll?.let { p -> return (listOf("📊 ${p.question}") + p.options.map { "• $it" }).joinToString("\n") }
    share.event?.let { e ->
        val start = Instant.ofEpochMilli(e.startsAt).atZone(zone)
        val end = e.endsAt?.let { Instant.ofEpochMilli(it).atZone(zone) }
        val time = DAY_TIME.format(start) + when {
            end == null -> ""
            end.toLocalDate() == start.toLocalDate() -> " – " + TIME.format(end)
            else -> " – " + DAY_TIME.format(end)
        }
        // The clock the time is on goes with it: these words are also read far away, and are all an older app shows.
        val seconds = start.offset.totalSeconds
        val clock = if (seconds == 0) "UTC" else "UTC%s%d%s".format(Locale.ROOT, if (seconds < 0) "-" else "+", Math.abs(seconds) / 3600,
            (Math.abs(seconds) % 3600 / 60).let { if (it == 0) "" else ":%02d".format(Locale.ROOT, it) })
        return listOf("📅 ${e.title}", "$time ($clock)", e.place, e.description).filter { it.isNotEmpty() }.joinToString("\n")
    }
    return ""
}

/** The first line of a message's words: all the chat list and a notification show of a share. */
fun firstLine(body: String): String = body.substringBefore('\n')

/** Who chose which answer of a poll ([voters], one list per answer), and how many [people] voted at all. */
data class PollTally(val voters: List<List<String>>, val people: Int) {
    /** How full each answer's bar is: its share of the people who voted. */
    val shares: List<Float> get() = voters.map { if (people == 0) 0f else it.size.toFloat() / people }
}

/** The answers of [poll] that [answer] names (see [app.familychat.protocol.Content.Change.vote]); what it does not have is left out. */
fun chosen(poll: app.familychat.protocol.Poll, answer: String?): Set<Int> =
    answer.orEmpty().split(',').mapNotNull { it.toIntOrNull() }.filter { it in poll.options.indices }.toSet()

fun tally(poll: app.familychat.protocol.Poll, answers: Map<String, String>): PollTally {
    val picks = answers.mapValues { chosen(poll, it.value) }.filterValues { it.isNotEmpty() }
    return PollTally(poll.options.indices.map { i -> picks.filterValues { i in it }.keys.sorted() }, picks.size)
}

/** What someone who had chosen [mine] has chosen after a tap on answer [option]. */
fun tapped(poll: app.familychat.protocol.Poll, mine: Set<Int>, option: Int): Set<Int> = when {
    option in mine -> mine - option
    poll.multiple -> mine + option
    else -> setOf(option)
}

/** Who comes to an event. */
data class Attendance(val going: List<String>, val maybe: List<String>, val notGoing: List<String>)

fun attendance(answers: Map<String, String>): Attendance {
    fun who(answer: String) = answers.filterValues { it == answer }.keys.sorted()
    return Attendance(who(app.familychat.protocol.Content.Change.GOING), who(app.familychat.protocol.Content.Change.MAYBE), who(app.familychat.protocol.Content.Change.NOT_GOING))
}
