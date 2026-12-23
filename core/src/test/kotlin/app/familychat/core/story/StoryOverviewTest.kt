package app.familychat.core.story

import app.familychat.protocol.STORY_MS
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StoryOverviewTest {
    private val now = 10 * STORY_MS
    private fun theirs(id: String, by: String, minutesAgo: Long, seen: Boolean = false) =
        Story(id, by, false, "t-$id", postedAt = now - minutesAgo * 60_000, seenAt = if (seen) now - 1000 else null)
    private fun mine(id: String, minutesAgo: Long) = Story(id, "me", true, "m-$id", postedAt = now - minutesAgo * 60_000)

    @Test fun `one's own come first, the others by person - whoever has something new before those all looked at`() {
        val all = listOf(
            theirs("a1", "anna", 300, seen = true), theirs("a2", "anna", 20),
            theirs("b1", "ben", 10, seen = true),
            theirs("c1", "cleo", 5),
            mine("m2", 1), mine("m1", 50),
            theirs("d1", "dora", 90, seen = true), theirs("d2", "dora", 60, seen = true),
        )
        val o = storyOverview(all, muted = emptySet(), now = now)
        assertEquals(listOf("m1", "m2"), o.mine.map { it.id }, "oldest first, as they are shown")
        assertEquals(listOf("cleo", "anna"), o.recent.map { it.authorId }, "the newest word first")
        assertEquals(listOf("a1", "a2"), o.recent[1].stories.map { it.id })
        assertEquals(1, o.recent[1].unseen); assertEquals(1, o.recent[1].startAt, "it opens at the first not looked at")
        assertEquals(listOf("ben", "dora"), o.viewed.map { it.authorId })
        assertEquals(0, o.viewed[1].unseen); assertEquals(0, o.viewed[1].startAt, "all looked at: from the beginning again")
        assertEquals(now - 60 * 60_000, o.viewed[1].latestAt)
        assertTrue(o.muted.isEmpty())
        assertEquals(2, o.unseenPeople)
    }

    @Test fun `what is over is not there, and neither is a person with nothing left`() {
        val all = listOf(theirs("a1", "anna", 24 * 60 + 1), theirs("b1", "ben", 24 * 60 - 1), mine("m1", 25 * 60))
        val o = storyOverview(all, emptySet(), now)
        assertTrue(o.mine.isEmpty())
        assertEquals(listOf("ben"), o.recent.map { it.authorId })
    }

    @Test fun `muted people stand apart and are not counted`() {
        val all = listOf(theirs("a1", "anna", 20), theirs("b1", "ben", 10), theirs("c1", "cleo", 5, seen = true))
        val o = storyOverview(all, muted = setOf("anna", "cleo"), now = now)
        assertEquals(listOf("ben"), o.recent.map { it.authorId })
        assertTrue(o.viewed.isEmpty())
        assertEquals(listOf("anna", "cleo"), o.muted.map { it.authorId }, "something new first")
        assertEquals(1, o.unseenPeople)
    }

    @Test fun `after the last status of one person comes the next person with something new`() {
        val o = storyOverview(listOf(theirs("a1", "anna", 20), theirs("b1", "ben", 10), theirs("c1", "cleo", 5, seen = true), theirs("d1", "dora", 30)), setOf("dora"), now)
        // recent: ben, anna — viewed: cleo — muted: dora
        assertEquals("anna", o.after("ben")?.authorId)
        assertNull(o.after("anna"), "from the new ones it does not go on into those already looked at")
        assertNull(o.after("cleo"))
        assertNull(o.after("dora"))
        assertNull(o.after("nobody"))
        assertEquals("ben", o.before("anna")?.authorId)
        assertNull(o.before("ben"))
        assertEquals("anna", o.group("anna")?.authorId); assertEquals("dora", o.group("dora")?.authorId); assertNull(o.group("me"))
    }

    @Test fun `how long ago a status was posted is said the way people say it`() {
        val zone = java.time.ZoneId.of("Europe/Berlin")
        val noon = java.time.ZonedDateTime.of(2026, 12, 23, 12, 0, 0, 0, zone).toInstant().toEpochMilli()
        assertEquals(StoryAge.JustNow, storyAge(noon - 20_000, noon, zone))
        assertEquals(StoryAge.JustNow, storyAge(noon + 5_000, noon, zone), "a clock that differs a little")
        assertEquals(StoryAge.Minutes(1), storyAge(noon - 60_000, noon, zone))
        assertEquals(StoryAge.Minutes(59), storyAge(noon - 59 * 60_000 - 30_000, noon, zone))
        assertEquals(StoryAge.Today(noon - 60 * 60_000), storyAge(noon - 60 * 60_000, noon, zone))
        assertEquals(StoryAge.Today(noon - 11 * 3600_000L), storyAge(noon - 11 * 3600_000L, noon, zone), "01:00 the same day")
        assertEquals(StoryAge.Yesterday(noon - 13 * 3600_000L), storyAge(noon - 13 * 3600_000L, noon, zone), "23:00 the day before")
    }

    @Test fun `a status stays on screen long enough to be read or watched`() {
        fun words(n: Int) = Story("s", "a", false, "x".repeat(n), postedAt = 0)
        fun file(kind: app.familychat.protocol.AttachmentKind, ms: Long? = null, caption: String = "") =
            Story("s", "a", false, caption, attachment = app.familychat.core.msg.MessageAttachment(kind, "x/y", null, 10, durationMs = ms), postedAt = 0)
        assertEquals(5_000, words(5).showMs())
        assertEquals(3_000 + 60 * 100, words(100).showMs())
        assertEquals(15_000, words(700).showMs())
        assertEquals(5_000, file(app.familychat.protocol.AttachmentKind.IMAGE).showMs())
        assertEquals(3_000 + 60 * 100, file(app.familychat.protocol.AttachmentKind.IMAGE, caption = "y".repeat(100)).showMs())
        assertEquals(20_000, file(app.familychat.protocol.AttachmentKind.VIDEO, 20_000).showMs())
        assertEquals(15_000, file(app.familychat.protocol.AttachmentKind.VIDEO, null).showMs(), "a video that does not say how long it is")
        assertEquals(1_000, file(app.familychat.protocol.AttachmentKind.VIDEO, 200).showMs())
    }
}
