package app.familychat.core.schedule

import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ScheduleTimesTest {
    private val berlin = ZoneId.of("Europe/Berlin")
    private fun at(day: Int, hour: Int, minute: Int = 0) = ZonedDateTime.of(2026, 12, day, hour, minute, 0, 0, berlin)

    @Test fun `in the morning three quick times are offered`() {
        assertEquals(listOf(QuickTime.IN_AN_HOUR to at(22, 11, 15), QuickTime.THIS_EVENING to at(22, 20), QuickTime.TOMORROW_MORNING to at(23, 8)),
            quickTimes(at(22, 10, 15)))
    }

    @Test fun `this evening is not offered once it is nearly evening`() {
        assertEquals(listOf(QuickTime.IN_AN_HOUR, QuickTime.THIS_EVENING, QuickTime.TOMORROW_MORNING), quickTimes(at(22, 18, 59)).map { it.first })
        assertEquals(listOf(QuickTime.IN_AN_HOUR, QuickTime.TOMORROW_MORNING), quickTimes(at(22, 19)).map { it.first })
        assertEquals(listOf(QuickTime.IN_AN_HOUR to at(23, 0, 30), QuickTime.TOMORROW_MORNING to at(23, 8)), quickTimes(at(22, 23, 30)))
    }

    @Test fun `a day from the calendar and a time of day make the moment on this phone's clock`() {
        // a calendar hands over the day as midnight in world time
        val day = ZonedDateTime.of(2026, 12, 24, 0, 0, 0, 0, ZoneId.of("UTC")).toInstant().toEpochMilli()
        assertEquals(at(24, 18, 30).toInstant().toEpochMilli(), pickedTime(day, 18, 30, berlin))
        assertEquals(ZonedDateTime.of(2026, 12, 24, 18, 30, 0, 0, ZoneId.of("America/Sao_Paulo")).toInstant().toEpochMilli(),
            pickedTime(day, 18, 30, ZoneId.of("America/Sao_Paulo")))
    }

    @Test fun `a time the clock skips when summer time starts moves to the next one that exists`() {
        val day = ZonedDateTime.of(2027, 3, 28, 0, 0, 0, 0, ZoneId.of("UTC")).toInstant().toEpochMilli()
        assertEquals(ZonedDateTime.of(2027, 3, 28, 3, 30, 0, 0, berlin).toInstant().toEpochMilli(), pickedTime(day, 2, 30, berlin))
    }

    @Test fun `only a moment that is still ahead and within a year can be set`() {
        val now = at(22, 10).toInstant().toEpochMilli()
        assertFalse(canSchedule(now - 1, now))
        assertFalse(canSchedule(now, now))
        assertFalse(canSchedule(now + 30_000, now))
        assertTrue(canSchedule(now + 60_000, now))
        assertTrue(canSchedule(now + 365L * 24 * 3600_000, now))
        assertFalse(canSchedule(now + 367L * 24 * 3600_000, now))
    }
}
