package app.familychat.core.story

import app.familychat.core.crypto.AttachmentCipher
import app.familychat.core.crypto.AttachmentInvalidException
import app.familychat.core.msg.EngineEvent
import app.familychat.core.msg.MessageAttachment
import app.familychat.core.msg.OutgoingAttachment
import app.familychat.core.msg.TransferFailure
import app.familychat.core.msg.TransferState
import app.familychat.core.msg.extensionFor
import app.familychat.core.net.ApiCallException
import app.familychat.core.net.MediaRejectedException
import app.familychat.core.net.ServerApi
import app.familychat.protocol.AttachmentKind
import app.familychat.protocol.Content
import app.familychat.protocol.MAX_STORIES_PER_PERSON
import app.familychat.protocol.MAX_STORY_BYTES
import app.familychat.protocol.STORY_KEEP_HOURS
import app.familychat.protocol.StoryPost
import app.familychat.protocol.b64
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Statuses: what this phone's owner shows for a day to the people it is sent to, and what they show.
 *
 * A status is no message and belongs to no chat. It goes out as one small encrypted note to each person (a
 * [Content.Change], through the same queue that carries a reaction or an edit, so it is tried again until it has
 * arrived); its photo or video goes up once, encrypted like any file, and the server deletes it a day later whoever
 * has or has not fetched it. Looking at one, liking it and taking one back are told the same way.
 */
class Stories(
    private val me: String,
    private val api: ServerApi,
    private val store: StoryStore,
    private val scope: CoroutineScope,
    private val dispatcher: CoroutineDispatcher,
    private val clock: () -> Long,
    /** Where the photos and videos are kept, one's own and the ones received. */
    private val dir: File,
    private val tempDir: File,
    /** Queues a note for one person. */
    private val send: suspend (to: String, change: Content.Change) -> Unit,
    /** Whether this phone's owner has blocked that person. */
    private val shutOut: (String) -> Boolean,
    private val emit: suspend (EngineEvent) -> Unit,
    private val freeSpace: (File) -> Long = { it.usableSpace },
    /** What is fetched without being asked for: photos. A video waits until someone wants to see it. */
    private val autoLoad: (MessageAttachment) -> Boolean = { it.kind == AttachmentKind.IMAGE && it.size <= 16L * 1024 * 1024 },
) {
    /** Sending out and taking back never cross: a status taken back while it goes out does not come up again. */
    private val outgoing = Mutex()
    /** The statuses something is being done with right now: one upload, one download at a time for each. */
    private val busy: MutableSet<String> = ConcurrentHashMap.newKeySet()
    /** Statuses whose taking back arrived before they did, by writer and name (only touched under [outgoing]). */
    private val takenBack = LinkedHashMap<String, Long>()

    /**
     * Shows a status to [audience] for a day: [text] alone on the background [background], or the photo or video
     * [file] (described by [meta]) with [text] beneath it. Null if there is nothing to show or nobody to show it to.
     * It goes out in the background; [Story.state] says how far it has got.
     */
    suspend fun post(text: String, background: Int = 0, file: File? = null, meta: OutgoingAttachment? = null, audience: List<String>): Story? = withContext(dispatcher) {
        val people = audience.distinct().filter { it != me && !shutOut(it) }
        if (people.isEmpty()) return@withContext null
        // More than the others' phones take from one person would reach nobody.
        val now = clock()
        if (store.all().count { it.mine && !it.over(now) } >= MAX_STORIES_PER_PERSON) return@withContext null
        val id = UUID.randomUUID().toString()
        val size = file?.length() ?: 0L
        // Asked the same way as the phone that receives it will ask: what would not be let in there does not go out.
        val probe = if (file == null || meta == null) null else
            app.familychat.protocol.Attachment("probe", ByteArray(64).b64(), ByteArray(32).b64(), size, meta.kind, meta.mime, null, meta.width, meta.height, meta.durationMs, meta.preview, meta.round)
        if ((file == null) != (meta == null) || (file != null && !file.isFile)) return@withContext null
        val shown = StoryPost(text, background, probe).sanitized() ?: return@withContext null
        val attachment = if (file == null || meta == null) null else {
            dir.mkdirs()
            val own = File(dir, "$id${extensionFor(meta.mime)}")
            try { file.copyTo(own, overwrite = true) } catch (e: IOException) { own.delete(); return@withContext null }
            MessageAttachment(meta.kind, meta.mime, null, size, meta.width, meta.height, meta.durationMs, shown.attachment?.preview, localPath = own.path)
        }
        val story = Story(id, me, true, shown.text, shown.background, attachment, clock(), state = StoryState.SENDING, audience = people)
        store.put(story)
        emit(EngineEvent.StoriesChanged)
        scope.launch(dispatcher) { dispatch(id) }
        story
    }

    /** What there is to show now, oldest first: one's own, and those of people who are not blocked. */
    suspend fun current(): List<Story> {
        val now = clock()
        return store.all().filter { !it.over(now) && (it.mine || !shutOut(it.authorId)) }.sortedBy { it.postedAt }
    }

    /** This phone's owner has looked at someone's status: its writer is told, once. */
    suspend fun seen(id: String) {
        val now = clock()
        var first = false
        val story = store.update(id) { s -> if (s.mine || s.seenAt != null || s.over(now)) s else s.copy(seenAt = now).also { first = true } } ?: return
        if (!first) return
        emit(EngineEvent.StoriesChanged)
        if (!shutOut(story.authorId)) send(story.authorId, note(id, Content.Change.STORY_SEEN, at = now))
    }

    /** This phone's owner likes someone's status ([on]), or no longer does: its writer is told. */
    suspend fun like(id: String, on: Boolean) {
        val now = clock()
        var changed = false
        val story = store.update(id) { s -> if (s.mine || s.liked == on || s.over(now)) s else s.copy(liked = on, seenAt = s.seenAt ?: now).also { changed = true } } ?: return
        if (!changed) return
        emit(EngineEvent.StoriesChanged)
        if (!shutOut(story.authorId)) send(story.authorId, note(id, Content.Change.STORY_LIKE, if (on) "1" else "", now))
    }

    /** Takes back a status of one's own: it goes from this phone at once, and from the others as soon as they hear. */
    suspend fun delete(id: String) {
        val story = outgoing.withLock {
            if (store.story(id)?.mine != true) return
            store.remove(id)?.also { s -> s.audience.forEach { to -> runCatching { send(to, note(id, Content.Change.STORY_GONE)) }.onFailure { if (it is CancellationException) throw it } } }
        } ?: return
        discard(story)
        emit(EngineEvent.StoriesChanged)
    }

    /** [userId] has been blocked: one's own statuses are taken from them, and they no longer count among those who looked. */
    suspend fun hideFrom(userId: String) {
        var changed = false
        outgoing.withLock {
            for (s in store.all().filter { it.mine && userId in it.audience }) {
                store.update(s.id) { it.copy(audience = it.audience - userId, views = it.views.filter { v -> v.userId != userId }) }
                // Only what went out needs taking back; what is still on its way will not go there.
                if (s.state == StoryState.SENT) runCatching { send(userId, note(s.id, Content.Change.STORY_GONE)) }.onFailure { if (it is CancellationException) throw it }
                changed = true
            }
        }
        if (changed) emit(EngineEvent.StoriesChanged)
    }

    /**
     * Fetches the photo or video of someone's status, if it is not here yet. True once it is. The server's copy is
     * left where it is: it is there for everyone the status was sent to, and goes after its day.
     */
    suspend fun load(id: String): Boolean = withContext(dispatcher) {
        val story = store.story(id) ?: return@withContext false
        val att = story.attachment ?: return@withContext false
        if (att.localPath?.let { File(it).isFile } == true) return@withContext true
        if (story.mine || story.over(clock())) return@withContext false
        val wire = att.toWire() ?: return@withContext false
        if (!busy.add("down:$id")) return@withContext false
        suspend fun end(state: TransferState, reason: String? = null, path: String? = null): Boolean {
            store.update(id) { s -> s.copy(attachment = s.attachment?.copy(transfer = state, failure = reason, localPath = path ?: s.attachment.localPath)) }
            emit(EngineEvent.StoriesChanged)
            return state == TransferState.DONE
        }
        tempDir.mkdirs(); dir.mkdirs()
        val sealed = File(tempDir, "story-down-$id")
        val opened = File(tempDir, "story-open-$id")
        try {
            val encryptedSize = AttachmentCipher.encryptedSize(wire.size)
            if (freeSpace(tempDir) < encryptedSize + wire.size) return@withContext end(TransferState.NONE, TransferFailure.NO_SPACE)
            end(TransferState.IN_PROGRESS)
            api.downloadMedia(wire.mediaId, sealed, encryptedSize)
            val raw = Base64.getDecoder()
            opened.outputStream().use { out -> AttachmentCipher.decrypt(raw.decode(wire.key), raw.decode(wire.digest), wire.size, sealed, out) }
            val kept = File(dir, "$id${extensionFor(wire.mime)}")
            if (!opened.renameTo(kept)) { opened.copyTo(kept, overwrite = true); opened.delete() }
            // Taken back or over while it was on its way: nothing of it stays.
            if (store.story(id) == null) { kept.delete(); return@withContext false }
            end(TransferState.DONE, path = kept.path)
        } catch (e: ApiCallException) {
            end(TransferState.FAILED, if (e.status == 404) TransferFailure.EXPIRED else null)
        } catch (e: MediaRejectedException) {
            sealed.delete(); end(TransferState.FAILED, TransferFailure.INVALID)
        } catch (e: AttachmentInvalidException) {
            sealed.delete(); end(TransferState.FAILED, TransferFailure.INVALID)
        } catch (e: IllegalArgumentException) {   // a key or a check sum that is no base64
            end(TransferState.FAILED, TransferFailure.INVALID)
        } catch (e: IOException) {
            end(TransferState.NONE)   // the connection: what is here of it stays for the next try
        } finally {
            if (store.story(id)?.attachment?.transfer != TransferState.NONE) sealed.delete()
            opened.delete()
            busy.remove("down:$id")
        }
    }

    /** Tries again to send a status of one's own that is stuck. */
    suspend fun retry(id: String) {
        val now = clock()
        var again = false
        store.update(id) { s -> if (s.mine && s.state == StoryState.FAILED && !s.over(now)) s.copy(state = StoryState.SENDING, failure = null).also { again = true } else s } ?: return
        if (!again) return
        emit(EngineEvent.StoriesChanged)
        scope.launch(dispatcher) { dispatch(id) }
    }

    /**
     * The connection is there (again): what was on its way goes on. One's own statuses that did not get out are sent,
     * unless what stopped them will stop them again; photos that did not arrive are fetched.
     */
    suspend fun resume() {
        sweep()
        // A file that was on its way when the app ended is not on its way any more: it can be asked for again.
        for (s in store.all()) {
            if (s.attachment?.transfer == TransferState.IN_PROGRESS && "down:${s.id}" !in busy && "up:${s.id}" !in busy)
                store.update(s.id) { it.copy(attachment = it.attachment?.takeIf { a -> a.transfer == TransferState.IN_PROGRESS }?.copy(transfer = TransferState.NONE) ?: it.attachment) }
        }
        for (s in store.all()) {
            if (s.mine) {
                val stuck = s.state == StoryState.SENDING || (s.state == StoryState.FAILED && (s.failure == null || s.failure == TransferFailure.UPLOAD))
                if (stuck) scope.launch(dispatcher) { dispatch(s.id) }
            } else {
                val att = s.attachment ?: continue
                if (att.localPath == null && att.transfer == TransferState.NONE && att.failure == null && autoLoad(att) && !shutOut(s.authorId)) scope.launch(dispatcher) { load(s.id) }
            }
        }
    }

    /** Clears away what is over: every status older than a day, with its file. Returns how many there were. */
    suspend fun sweep(): Int {
        val now = clock()
        val over = store.all().filter { it.over(now) }
        over.forEach { s -> store.remove(s.id)?.let { discard(it) } }
        // A file nothing knows of any more (the app was closed between writing it and noting it down).
        val known = store.all().map { it.id }.toSet()
        dir.listFiles()?.filter { it.isFile && it.name.substringBefore('.') !in known && it.lastModified() < System.currentTimeMillis() - ORPHAN_MS }?.forEach { it.delete() }
        if (over.isNotEmpty()) emit(EngineEvent.StoriesChanged)
        return over.size
    }

    /** A note about a status has arrived from [from]. [serverTimestamp] is when the server took it in. */
    internal suspend fun onChange(from: String, c: Content.Change, serverTimestamp: Long) {
        if (from == me) return
        val id = c.messageId
        val at = minOf(c.sentAt, serverTimestamp, clock())
        when (c.kind) {
            Content.Change.STORY -> {
                val post = c.story() ?: return
                // Its day begins when it was written, and never later than now: a clock that runs ahead buys no time.
                val story = Story(id, from, false, post.text, post.background, post.attachment?.let { local(it) }, at)
                if (story.over(clock())) return
                // A status is said once: nobody, its writer included, puts another in its place. One that was
                // taken back before it got here stays away, and nobody fills a phone with statuses.
                val isNew = outgoing.withLock {
                    val now = clock()
                    when {
                        store.story(id) != null -> false
                        takenBack.remove("$from/$id") != null -> false
                        store.all().count { it.authorId == from && !it.mine && !it.over(now) } >= MAX_STORIES_PER_PERSON -> false
                        else -> { store.put(story); true }
                    }
                }
                if (!isNew) return
                emit(EngineEvent.StoriesChanged)
                if (story.attachment?.let(autoLoad) == true) scope.launch(dispatcher) { load(id) }
            }
            Content.Change.STORY_GONE -> {
                val gone = outgoing.withLock {
                    val there = store.story(id)
                    // Not here (yet): the status itself may still be on its way, behind the note that takes it back.
                    if (there == null) { takenBack["$from/$id"] = clock(); while (takenBack.size > MAX_TAKEN_BACK) takenBack.remove(takenBack.keys.first()) }
                    there?.takeIf { !it.mine && it.authorId == from }?.let { store.remove(id) }
                } ?: return
                discard(gone)
                emit(EngineEvent.StoriesChanged)
            }
            Content.Change.STORY_SEEN, Content.Change.STORY_LIKE -> {
                var changed = false
                store.update(id) { s ->
                    if (!s.mine || from !in s.audience) return@update s
                    val had = s.views.firstOrNull { it.userId == from }
                    val now = when {
                        c.kind == Content.Change.STORY_LIKE -> (had ?: StoryView(from, at)).copy(liked = c.value == "1")
                        had != null -> had
                        else -> StoryView(from, at)
                    }
                    if (now == had) s
                    else s.copy(views = if (had == null) s.views + now else s.views.map { v -> if (v.userId == from) now else v }).also { changed = true }
                }
                if (changed) emit(EngineEvent.StoriesChanged)
            }
        }
    }

    /** Sends a status of one's own out: its file up, if it has one, then a note to each person it is for. */
    private suspend fun dispatch(id: String) {
        if (!busy.add("up:$id")) return
        try {
            var story = store.story(id)?.takeIf { it.mine && it.state != StoryState.SENT } ?: return
            if (story.over(clock())) return
            suspend fun stuck(reason: String?) {
                store.update(id) { it.copy(state = StoryState.FAILED, failure = reason, attachment = it.attachment?.copy(transfer = TransferState.NONE)) }
                emit(EngineEvent.StoriesChanged)
            }
            val att = story.attachment
            if (att != null && att.mediaId == null) {
                val source = att.localPath?.let { File(it) }
                if (source == null || !source.isFile) return stuck(TransferFailure.MISSING)
                val size = source.length()
                val encryptedSize = AttachmentCipher.encryptedSize(size)
                if (encryptedSize > MAX_STORY_BYTES) return stuck(TransferFailure.TOO_LARGE)
                tempDir.mkdirs()
                if (freeSpace(tempDir) < encryptedSize) return stuck(TransferFailure.NO_SPACE)
                store.update(id) { it.copy(state = StoryState.SENDING, failure = null, attachment = it.attachment?.copy(transfer = TransferState.IN_PROGRESS)) }
                emit(EngineEvent.StoriesChanged)
                val sealed = File(tempDir, "story-up-$id")
                try {
                    val key = AttachmentCipher.newKey()
                    val digest = source.inputStream().use { input -> sealed.outputStream().use { out -> AttachmentCipher.encrypt(key, input, size, out) } }
                    // One copy for everybody it is for; the server lets it go when its day is over.
                    val mediaId = api.uploadMedia(sealed, readers = story.audience.size, keepHours = STORY_KEEP_HOURS)
                    story = store.update(id) { it.copy(attachment = it.attachment?.copy(size = size, mediaId = mediaId, key = key.b64(), digest = digest.b64(), transfer = TransferState.DONE)) } ?: return
                } catch (e: ApiCallException) {
                    return stuck(if (e.status == 413) (if (e.code == TransferFailure.QUOTA) TransferFailure.QUOTA else TransferFailure.TOO_LARGE) else TransferFailure.UPLOAD)
                } catch (e: IOException) {
                    return stuck(TransferFailure.UPLOAD)
                } finally {
                    sealed.delete()
                }
            }
            outgoing.withLock {
                val now = store.story(id) ?: return   // taken back in the meantime
                val post = StoryPost(now.text, now.background, now.attachment?.toWire()).toJson()
                for (to in now.audience) if (!shutOut(to)) send(to, note(id, Content.Change.STORY, post, now.postedAt))
                store.update(id) { it.copy(state = StoryState.SENT, failure = null) }
            }
            emit(EngineEvent.StoriesChanged)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Whatever it was: the status is still here and says that it did not get out.
            runCatching { store.update(id) { if (it.state == StoryState.SENT) it else it.copy(state = StoryState.FAILED, failure = TransferFailure.UPLOAD) } }
            runCatching { emit(EngineEvent.StoriesChanged) }
        } finally {
            busy.remove("up:$id")
        }
    }

    private fun note(id: String, kind: String, value: String = "", at: Long = clock()) = Content.Change(UUID.randomUUID().toString(), id, kind, value, at)

    private fun local(a: app.familychat.protocol.Attachment) =
        MessageAttachment(a.kind, a.mime, null, a.size, a.width, a.height, a.durationMs, a.preview, a.mediaId, a.key, a.digest)

    private fun discard(story: Story) {
        story.attachment?.localPath?.let { File(it) }?.takeIf { it.parentFile == dir }?.delete()
        File(tempDir, "story-down-${story.id}").delete()
    }

    companion object {
        /** The kinds of [Content.Change] that are about a status. */
        val KINDS = setOf(Content.Change.STORY, Content.Change.STORY_GONE, Content.Change.STORY_SEEN, Content.Change.STORY_LIKE)
        private const val ORPHAN_MS = 3600_000L
        /** How many early take-backs are remembered: enough for every status a few people can have in a day. */
        private const val MAX_TAKEN_BACK = 500
    }
}
