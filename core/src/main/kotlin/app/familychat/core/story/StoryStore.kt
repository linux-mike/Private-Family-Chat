package app.familychat.core.story

import app.familychat.core.msg.MessageAttachment
import app.familychat.protocol.STORY_MS
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** How far a status of one's own has got: on its way, with the people it is for, or stuck. */
enum class StoryState { SENDING, SENT, FAILED }

/** Someone looked at a status of this phone's owner. */
data class StoryView(val userId: String, val at: Long, val liked: Boolean = false)

/**
 * A status ("story" in the code, to keep it apart from the status of a message): one's own ([mine]) or one that
 * someone sent. Shown for a day from [postedAt].
 */
data class Story(
    val id: String,
    val authorId: String,
    val mine: Boolean,
    val text: String = "",
    /** Which of the background colours, for a status of words alone. */
    val background: Int = 0,
    val attachment: MessageAttachment? = null,
    val postedAt: Long,
    /** Someone else's: when this phone's owner looked at it. */
    val seenAt: Long? = null,
    /** Someone else's: this phone's owner likes it. */
    val liked: Boolean = false,
    /** One's own. */
    val state: StoryState = StoryState.SENT,
    /** One's own: why it is stuck (a [app.familychat.core.msg.TransferFailure] word), if it is. */
    val failure: String? = null,
    /** One's own: the people it was sent to. */
    val audience: List<String> = emptyList(),
    /** One's own: who has looked at it, first come first. */
    val views: List<StoryView> = emptyList(),
) {
    val expiresAt: Long get() = postedAt + STORY_MS
    fun over(now: Long): Boolean = now >= expiresAt
}

/** What an answer to this status carries along, to show above the answer in the chat with its writer. */
fun Story.quote(): app.familychat.protocol.Quote =
    app.familychat.protocol.Quote(id, authorId, text.take(app.familychat.protocol.MAX_QUOTE_CHARS), attachment?.kind?.name, story = true)

/** Where statuses are kept on this phone. */
interface StoryStore {
    suspend fun all(): List<Story>
    suspend fun story(id: String): Story?
    suspend fun put(story: Story)
    /** Changes the status [id] if it is there, and returns it as it is now. */
    suspend fun update(id: String, change: (Story) -> Story): Story?
    /** Takes the status [id] away, and returns it as it last was. */
    suspend fun remove(id: String): Story?
}

class InMemoryStoryStore : StoryStore {
    private val lock = Mutex()
    private val stories = LinkedHashMap<String, Story>()
    override suspend fun all(): List<Story> = lock.withLock { stories.values.toList() }
    override suspend fun story(id: String): Story? = lock.withLock { stories[id] }
    override suspend fun put(story: Story) { lock.withLock { stories[story.id] = story } }
    override suspend fun update(id: String, change: (Story) -> Story): Story? = lock.withLock { stories[id]?.let(change)?.also { stories[id] = it } }
    override suspend fun remove(id: String): Story? = lock.withLock { stories.remove(id) }
}
