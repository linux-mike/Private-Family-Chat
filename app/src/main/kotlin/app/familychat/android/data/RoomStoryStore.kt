package app.familychat.android.data

import app.familychat.core.msg.MessageAttachment
import app.familychat.core.msg.TransferState
import app.familychat.core.story.Story
import app.familychat.core.story.StoryState
import app.familychat.core.story.StoryStore
import app.familychat.core.story.StoryView
import app.familychat.protocol.AttachmentKind
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put

/** core's [StoryStore] on the encrypted Room database, plus what the screens observe. */
class RoomStoryStore(db: AppDb) : StoryStore {
    private val dao = db.storyDao()
    /** Reading a status, changing it and writing it back is one step: two changes never lose each other. */
    private val lock = Mutex()

    override suspend fun all(): List<Story> = dao.all().map { it.toStory() }
    override suspend fun story(id: String): Story? = dao.story(id)?.toStory()
    override suspend fun put(story: Story) = lock.withLock { dao.put(story.toEntity()) }
    override suspend fun update(id: String, change: (Story) -> Story): Story? = lock.withLock {
        val was = dao.story(id)?.toStory() ?: return@withLock null
        change(was).also { if (it != was) dao.put(it.toEntity()) }
    }
    override suspend fun remove(id: String): Story? = lock.withLock { dao.story(id)?.toStory()?.also { dao.remove(id) } }

    /** Every status this phone holds, following every change. What is over is still among them until it is cleared away. */
    fun storiesFlow(): Flow<List<Story>> = dao.flow().map { all -> all.map { it.toStory() } }

    /** The people whose statuses stand apart. */
    fun mutedFlow(): Flow<Set<String>> = dao.mutedFlow().map { it.toSet() }
    suspend fun mute(userId: String, on: Boolean) = if (on) dao.mute(StoryMutedEntity(userId)) else dao.unmute(userId)
}

private val IDS = ListSerializer(String.serializer())

internal fun Story.toEntity(): StoryEntity {
    val a = attachment
    return StoryEntity(id, authorId, mine, text, background, postedAt, seenAt, liked, state.name, failure,
        audience = audience.takeIf { it.isNotEmpty() }?.let { Json.encodeToString(IDS, it) },
        views = views.takeIf { it.isNotEmpty() }?.let { list ->
            buildJsonArray { list.forEach { v -> add(buildJsonObject { put("u", v.userId); put("at", v.at); put("l", v.liked) }) } }.toString()
        },
        attKind = a?.kind?.name, attMime = a?.mime, attSize = a?.size, attWidth = a?.width, attHeight = a?.height, attDurationMs = a?.durationMs,
        attPreview = a?.preview, attMediaId = a?.mediaId, attKey = a?.key, attDigest = a?.digest, attLocalPath = a?.localPath,
        attTransfer = a?.transfer?.name, attFailure = a?.failure)
}

internal fun StoryEntity.toStory(): Story {
    val file = attKind?.let { kind ->
        MessageAttachment(AttachmentKind.entries.firstOrNull { it.name == kind } ?: AttachmentKind.FILE, attMime ?: "application/octet-stream", null, attSize ?: 0,
            attWidth, attHeight, attDurationMs, attPreview, attMediaId, attKey, attDigest, attLocalPath,
            TransferState.entries.firstOrNull { it.name == attTransfer } ?: TransferState.NONE, attFailure)
    }
    // what cannot be read (written by a later version of the app) counts as not there
    val people = audience?.let { runCatching { Json.decodeFromString(IDS, it) }.getOrNull() } ?: emptyList()
    val looked = views?.let { raw ->
        runCatching {
            (Json.parseToJsonElement(raw) as JsonArray).map { e -> e.jsonObject.let { o -> StoryView(o.getValue("u").jsonPrimitive.content, o.getValue("at").jsonPrimitive.long, o["l"]?.jsonPrimitive?.boolean == true) } }
        }.getOrNull()
    } ?: emptyList()
    return Story(id, authorId, mine, text, background, file, postedAt, seenAt, liked, StoryState.entries.firstOrNull { it.name == state } ?: StoryState.SENT, failure, people, looked)
}
