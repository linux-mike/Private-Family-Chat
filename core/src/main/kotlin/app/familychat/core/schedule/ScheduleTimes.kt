package app.familychat.core.schedule

import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime

/** The times offered with one tap when a message is to be sent later. */
enum class QuickTime { IN_AN_HOUR, THIS_EVENING, TOMORROW_MORNING }

private val EVENING: LocalTime = LocalTime.of(20, 0)
private val MORNING: LocalTime = LocalTime.of(8, 0)

/** What is offered at [now], soonest first. "This evening" only while it is still more than an hour away. */
fun quickTimes(now: ZonedDateTime): List<Pair<QuickTime, ZonedDateTime>> = buildList {
    add(QuickTime.IN_AN_HOUR to now.plusHours(1))
    val evening = now.with(EVENING)
    if (evening.isAfter(now.plusHours(1))) add(QuickTime.THIS_EVENING to evening)
    add(QuickTime.TOMORROW_MORNING to now.plusDays(1).with(MORNING))
}

/**
 * The moment meant by a day picked in a calendar ([dayUtcMillis]: that day's midnight in world time, the way date
 * pickers hand it over) and a time of day, on a clock in [zone]. A time that clock skips is moved on by Java's rule.
 */
fun pickedTime(dayUtcMillis: Long, hour: Int, minute: Int, zone: ZoneId): Long =
    ZonedDateTime.of(Instant.ofEpochMilli(dayUtcMillis).atZone(ZoneOffset.UTC).toLocalDate(), LocalTime.of(hour, minute), zone).toInstant().toEpochMilli()

/** A message can be set for [at] if that is at least a minute ahead of [now] and no more than a year. */
fun canSchedule(at: Long, now: Long): Boolean = at - now in 60_000L..(366L * 24 * 3600_000)
