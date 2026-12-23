package app.familychat.protocol

import kotlinx.serialization.Serializable

/** How long a status is shown: a day from when it was posted. */
const val STORY_MS = 24L * 3600 * 1000
const val MAX_STORY_TEXT = 700
/** The longest video a status takes. */
const val MAX_STORY_VIDEO_MS = 60_000L
/** How many background colours a status of words alone can have; which colours they are is the app's affair. */
const val STORY_BACKGROUNDS = 8
/** The largest photo or video a status takes: it goes up in one piece. */
const val MAX_STORY_BYTES = 100L * 1024 * 1024
/** How long the server is asked to keep the file of a status: the day it is shown, and a little for clocks that differ. */
/** What the name of a status looks like (see [Content.Change.STORY]). */
internal val STORY_ID = Regex("[A-Za-z0-9_-]{1,64}")

/** How many statuses of one person a phone holds at a time: what a busy day can hold. More are not taken. */
const val MAX_STORIES_PER_PERSON = 60

const val STORY_KEEP_HOURS = 25

/**
 * A status ("story" in the code, to keep it apart from the status of a message): words on a coloured background, or
 * a photo or a video with words beneath it, shown to the people it is sent to for a day ([STORY_MS]).
 *
 * It travels inside a [Content.Change] of kind [Content.Change.STORY], one to each person: an app from before 0.12.0
 * does not know that kind and leaves it aside without a word.
 */
@Serializable
data class StoryPost(val text: String = "", val background: Int = 0, val attachment: Attachment? = null) {
    /** This post as far as it can be trusted, or null if nothing of it can be shown. */
    fun sanitized(): StoryPost? {
        val file = attachment?.let { a ->
            val ok = a.sanitized()?.takeIf {
                !it.round && it.size <= MAX_STORY_BYTES && when (it.kind) {
                    AttachmentKind.IMAGE -> true
                    AttachmentKind.VIDEO -> it.durationMs?.let { ms -> ms in 1..MAX_STORY_VIDEO_MS + VIDEO_SLACK_MS } == true
                    else -> false   // a voice status comes later; documents never
                }
            }
            ok ?: return null   // a file was meant: without it the words alone would be a different status
        }
        val words = text.trim().take(MAX_STORY_TEXT)
        if (file == null && words.isEmpty()) return null
        return StoryPost(words, background.takeIf { it in 0 until STORY_BACKGROUNDS } ?: 0, file)
    }
    fun toJson(): String = WireJson.encodeToString(serializer(), this)
    companion object {
        /** Longer than any post that passes [sanitized] (the small picture of a photo is the largest part). */
        const val MAX_JSON_CHARS = 24_000
        /** What cutting a video to length may leave over. */
        private const val VIDEO_SLACK_MS = 1_500L
        /** The post [json] holds as far as it can be trusted, or null. */
        fun fromJson(json: String): StoryPost? =
            if (json.length > MAX_JSON_CHARS) null else try { WireJson.decodeFromString(serializer(), json).sanitized() } catch (e: Exception) { null }
    }
}
