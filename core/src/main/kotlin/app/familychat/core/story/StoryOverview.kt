package app.familychat.core.story

/** The statuses of one person that can be seen now, oldest first. */
data class StoryGroup(val authorId: String, val stories: List<Story>) {
    /** How many of them this phone's owner has not looked at. */
    val unseen: Int get() = stories.count { it.seenAt == null }
    val latestAt: Long get() = stories.maxOf { it.postedAt }
    /** Where looking at them begins: at the first not looked at, or from the beginning if there is none. */
    val startAt: Int get() = stories.indexOfFirst { it.seenAt == null }.coerceAtLeast(0)
}

/**
 * What the Updates tab shows: one's own statuses ([mine], oldest first), then the other people's, each person once —
 * those with something not looked at yet ([recent]), those all looked at ([viewed]), and apart from both the people
 * whose statuses this phone's owner does not want to be shown ([muted]). Within each, the newest word first.
 */
data class StoryOverview(val mine: List<Story>, val recent: List<StoryGroup>, val viewed: List<StoryGroup>, val muted: List<StoryGroup>) {
    /** How many people have something new: what the tab says about itself. Muted people are not counted. */
    val unseenPeople: Int get() = recent.size
    fun group(authorId: String): StoryGroup? = (recent + viewed + muted).firstOrNull { it.authorId == authorId }
    /**
     * Who comes after [authorId] when their last status has been shown: the next person with something new. Having
     * started among those already looked at, or among the muted, it ends there.
     */
    fun after(authorId: String): StoryGroup? = recent.indexOfFirst { it.authorId == authorId }.takeIf { it >= 0 }?.let { recent.getOrNull(it + 1) }
    /** Who comes before [authorId], going back from their first status. */
    fun before(authorId: String): StoryGroup? = recent.indexOfFirst { it.authorId == authorId }.takeIf { it > 0 }?.let { recent[it - 1] }
}

/** [stories] as the Updates tab shows them at [now]; [muted]: the people whose statuses stand apart. */
fun storyOverview(stories: List<Story>, muted: Set<String>, now: Long): StoryOverview {
    val live = stories.filter { !it.over(now) }.sortedBy { it.postedAt }
    val groups = live.filter { !it.mine }.groupBy { it.authorId }.map { (author, list) -> StoryGroup(author, list) }
    val newestFirst = compareByDescending<StoryGroup> { it.latestAt }.thenBy { it.authorId }
    val (apart, shown) = groups.partition { it.authorId in muted }
    return StoryOverview(
        mine = live.filter { it.mine },
        recent = shown.filter { it.unseen > 0 }.sortedWith(newestFirst),
        viewed = shown.filter { it.unseen == 0 }.sortedWith(newestFirst),
        muted = apart.sortedWith(compareByDescending<StoryGroup> { it.unseen > 0 }.then(newestFirst)),
    )
}

/** How long ago a status was posted, as the screens say it. */
sealed interface StoryAge {
    data object JustNow : StoryAge
    data class Minutes(val count: Int) : StoryAge
    /** Earlier today: the time of day says it. */
    data class Today(val at: Long) : StoryAge
    data class Yesterday(val at: Long) : StoryAge
}

fun storyAge(postedAt: Long, now: Long, zone: java.time.ZoneId): StoryAge {
    val minutes = (now - postedAt) / 60_000
    if (minutes < 1) return StoryAge.JustNow
    if (minutes < 60) return StoryAge.Minutes(minutes.toInt())
    fun day(ms: Long) = java.time.Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()
    return if (day(postedAt) == day(now)) StoryAge.Today(postedAt) else StoryAge.Yesterday(postedAt)
}

/** How long this status stays on screen before the next one comes, in milliseconds. */
fun Story.showMs(): Long {
    val reading = (3_000L + 60L * text.length).coerceIn(5_000L, 15_000L)
    val a = attachment ?: return reading
    return if (a.kind == app.familychat.protocol.AttachmentKind.VIDEO) (a.durationMs ?: 15_000L).coerceIn(1_000L, app.familychat.protocol.MAX_STORY_VIDEO_MS + 1_500L) else reading
}
