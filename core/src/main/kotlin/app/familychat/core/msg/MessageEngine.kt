package app.familychat.core.msg

import app.familychat.protocol.Position
import app.familychat.protocol.Share
import app.familychat.core.presence.PresenceTracker
import app.familychat.protocol.MAX_PIN_MS
import app.familychat.protocol.LinkPreview
import app.familychat.core.crypto.AttachmentCipher
import app.familychat.core.crypto.AttachmentInvalidException
import app.familychat.core.net.MediaRejectedException
import app.familychat.protocol.b64
import app.familychat.protocol.unb64
import app.familychat.protocol.AttachmentKind
import app.familychat.core.story.quote
import app.familychat.protocol.MAX_ATTACHMENT_BYTES
import java.io.File
import app.familychat.core.crypto.CryptoEngine
import app.familychat.core.crypto.Decrypted
import app.familychat.core.crypto.KeyMaterial
import app.familychat.core.crypto.PeerAddress
import app.familychat.core.net.ApiCallException
import app.familychat.core.net.ChatConnection
import app.familychat.core.net.ConnState
import app.familychat.core.net.ServerApi
import app.familychat.protocol.ClientFrame
import app.familychat.protocol.GroupAction
import app.familychat.protocol.GroupMemberWire
import app.familychat.protocol.MAX_GROUP_MEMBERS
import app.familychat.protocol.contentFromJson
import app.familychat.protocol.groupIdOf
import app.familychat.protocol.isGroupChat
import app.familychat.protocol.toJson
import app.familychat.protocol.Content
import app.familychat.protocol.Quote
import app.familychat.protocol.ReceiptKind
import app.familychat.protocol.RegisterRequest
import app.familychat.protocol.RegisterResponse
import app.familychat.protocol.ServerFrame
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.signal.libsignal.protocol.state.SignalProtocolStore
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

private const val PRIMARY_DEVICE = 1
private val GROUP_ID = Regex("[0-9a-fA-F-]{36}")
/** How many messages from not-yet-known group members are held back, and for how long. */
private const val EARLY_KEPT = 200
private const val EARLY_KEPT_MS = 3_600_000L
private const val PREKEY_LOW_WATER = 20
/** So many answers in a row that leave a large upload where it was, and the try is given up. */
private const val STALLED_PIECES = 3
private const val DOWNLOADS_BY_THEMSELVES = 2
private const val PREKEY_BATCH = 100
private const val RESYNC_MIN_INTERVAL_MS = 60_000L
const val MAX_BODY_CHARS = 16_000
private const val MAX_ID_CHARS = 64
/** Sending takes a moment: a change made at the last second of its time still counts. */
private const val CLOCK_SLACK_MS = 60_000L

/** Generates this device's keys, registers with the invite, and returns the new account. */
suspend fun registerAccount(api: ServerApi, signalStore: SignalProtocolStore, inviteCode: String, displayName: String): RegisterResponse =
    api.register(RegisterRequest(inviteCode, displayName, KeyMaterial.generateInitial(signalStore)))

/**
 * The client's send/receive pipeline: encrypts and queues outgoing messages, decrypts incoming ones,
 * keeps ticks up to date, and recovers by itself from reconnects, duplicates and broken sessions.
 */
class MessageEngine(
    private val self: PeerAddress,
    private val api: ServerApi,
    private val connection: ChatConnection,
    private val crypto: CryptoEngine,
    private val signalStore: SignalProtocolStore,
    private val store: MessageStore,
    private val scope: CoroutineScope,
    /** Reserves [count] unused prekey ids and returns the first; must survive restarts. */
    private val preKeyIds: suspend (count: Int) -> Int,
    private val clock: () -> Long = System::currentTimeMillis,
    private val typingTimeoutMs: Long = 6_000,
    /** Where storage and encryption run. Callers may be on a UI thread; the engine never works there. */
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
    /** How often unsent messages and receipts are tried again while connected. */
    private val retryIntervalMs: Long = 30_000,
    /** How long to wait for the server's answer to a send before sending it again. */
    private val inFlightTimeoutMs: Long = 20_000,
    /** Where received files are kept, readable. Nothing but finished, verified files is ever in here. */
    private val mediaDir: File = File(System.getProperty("java.io.tmpdir"), "familychat/${self.userId}/media"),
    /** Scratch space for files being encrypted, uploaded, downloaded or checked. Emptied on start. */
    private val tempDir: File = File(System.getProperty("java.io.tmpdir"), "familychat/${self.userId}/tmp"),
    /** How many times in a row a file upload may fail before the message is marked as not sent. */
    private val uploadAttempts: Int = 4,
    /** How long to wait after the [attempt]-th failed upload (1 = first) before the next try. */
    private val uploadBackoffMs: (attempt: Int) -> Long = { attempt -> 30_000L shl (attempt - 1) },
    /** Which received files are fetched without asking. */
    private val autoDownload: (MessageAttachment) -> Boolean = { (it.kind == AttachmentKind.IMAGE || it.kind == AttachmentKind.VOICE || it.round) && it.size <= 16L * 1024 * 1024 },
    private val maxAttachmentBytes: Long = MAX_ATTACHMENT_BYTES,
    /**
     * What must outlast a restart: the encrypted copies of large files on their way up, and the beginnings of files
     * on their way down. Cleared of what nothing waits for any more, never wholesale.
     */
    private val transferDir: File = File(tempDir.parentFile ?: tempDir, "transfers"),
    /** A file whose encrypted form is longer than this goes up in pieces of this size. */
    private val pieceBytes: Int = app.familychat.protocol.UPLOAD_PIECE_BYTES,
    /** How much room there is where this folder lies. */
    private val freeSpace: (File) -> Long = { it.usableSpace },
    /** Ask the server to drop its copy once a file is safely here. Off for a peer that passes files on unopened. */
    private val deleteAfterDownload: Boolean = true,
    private val groups: GroupStore = InMemoryGroupStore(),
    private val storyStore: app.familychat.core.story.StoryStore = app.familychat.core.story.InMemoryStoryStore(),
    /** Where the photos and videos of statuses are kept, one's own and the ones received. */
    private val storyDir: File = File(mediaDir.parentFile ?: mediaDir, "stories"),
) {
    private val _events = MutableSharedFlow<EngineEvent>(extraBufferCapacity = 512, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val events: SharedFlow<EngineEvent> = _events
    /** The groups this person asked to join since the app started: only for those is a "no" believed. */
    private val asked: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** The people this phone's owner has blocked; null until the owner's list is known. */
    @Volatile private var blocked: Set<String>? = null

    /**
     * From now on these people are blocked, and nobody else. What they write to this phone's owner alone, their
     * changes to such messages, their typing and their calls are not let in, and nothing answers them: for them a
     * message stays at one tick. In a group they share they are heard as before. The server is told the list as
     * well, so that neither side sees whether the other is online.
     */
    fun setBlocked(userIds: Set<String>) {
        blocked = userIds
        connection.send(ClientFrame.Blocked(userIds.toList()))
    }

    private fun shutOut(userId: String) = blocked?.contains(userId) == true

    /** What a place without a name is called on this phone. The app sets it to the words of its language. */
    @Volatile var placeWords: () -> PlaceWords = { PlaceWords() }

    /** Statuses: one's own, and the ones other people sent. Each goes out like a change to a message, one to each person. */
    val stories = app.familychat.core.story.Stories(self.userId, api, storyStore, scope, dispatcher, clock, storyDir, tempDir,
        send = { to, c -> queue(ChatMessage(c.id, to, true, c.toJson(), c.sentAt, null, MsgStatus.PENDING, MsgKind.CHANGE)) },
        shutOut = ::shutOut, emit = { _events.emit(it) }, freeSpace = freeSpace,
        // A status's photo comes by itself where a chat's photo would; its video waits until someone wants to see it.
        autoLoad = { it.kind == AttachmentKind.IMAGE && autoDownload(it) })

    /** Where call signalling goes. Without it, calls are ignored. */
    @Volatile var calls: app.familychat.core.call.CallSignals? = null
    /**
     * Sends one call signal now. Not kept for later like a message: a call that cannot be arranged now is over.
     * False if there is no connection or the other phone's keys could not be fetched.
     */
    suspend fun sendCallSignal(toUserId: String, signal: Content.Call): Boolean = withContext(dispatcher) {
        if (connection.state.value != ConnState.CONNECTED) return@withContext false
        sendLock.withLock {
            try { sendEncrypted(toUserId, signal, "c:${signal.id}") } catch (e: ApiCallException) { false } catch (e: IOException) { false }
        }
    }

    /** A reaction or a raised hand, to one person in the call: now or not at all, like the signals of the call. */
    suspend fun sendCallExtra(toUserId: String, change: Content.Change): Boolean = withContext(dispatcher) {
        if (connection.state.value != ConnState.CONNECTED) return@withContext false
        sendLock.withLock {
            try { sendEncrypted(toUserId, change, "c:${change.id}") } catch (e: ApiCallException) { false } catch (e: IOException) { false }
        }
    }

    /** News about a group's call, to one member of the group. */
    suspend fun sendGroupCall(toUserId: String, signal: Content.GroupCall): Boolean = withContext(dispatcher) {
        if (connection.state.value != ConnState.CONNECTED) return@withContext false
        sendLock.withLock {
            try { sendEncrypted(toUserId, signal, "c:${signal.id}") } catch (e: ApiCallException) { false } catch (e: IOException) { false }
        }
    }

    /** Keeps the line of a call (made, taken or missed) in its chat. */
    suspend fun recordCall(message: ChatMessage) = withContext(dispatcher) {
        if (store.insert(message)) _events.emit(EngineEvent.MessageReceived(message))
    }

    /** Keeps the line of a call, in place of the one already kept for it: missed at first, then joined after all. */
    suspend fun replaceCall(message: ChatMessage) = withContext(dispatcher) {
        if (!store.setBody(message.peerUserId, message.outgoing, message.id, message.body) && store.insert(message)) _events.emit(EngineEvent.MessageReceived(message))
    }

    /** Which connection the frames handled last came over, and whether what waited on the server is still arriving. */
    private var seenConnection = -1
    private var backlog = true

    private val sendLock = Mutex()
    /** What a send in flight belongs to (a message id or a receipt id) and when it left, on [monotonicMs]. */
    /** [to] is set for one member's copy of a group message. */
    private class InFlight(val id: String, val at: Long, val to: String? = null)
    /** clientMsgId → send awaiting the server's answer. An entry older than [inFlightTimeoutMs] counts as lost. */
    private val inFlight = ConcurrentHashMap<String, InFlight>()
    private val receiptsInFlight = ConcurrentHashMap<String, InFlight>()
    private val lastResync = ConcurrentHashMap<String, Long>()
    private val lastResyncServed = ConcurrentHashMap<String, Long>()
    private fun monotonicMs() = System.nanoTime() / 1_000_000
    private val typingTimers = ConcurrentHashMap<String, Job>()
    /** Uploads ("up:id") and downloads ("down:peer/id") that are running right now. */
    private val transfers: MutableSet<String> = ConcurrentHashMap.newKeySet()
    /** Per message whose upload failed: how often in a row, and the earliest moment (on [monotonicMs]) for the next try. */
    private class UploadTry(val count: Int, val notBefore: Long)
    private val notInGroupSaid = ConcurrentHashMap<String, Long>()
    private val uploadTries = ConcurrentHashMap<String, UploadTry>()
    private val journal = UploadJournal(transferDir)
    private val _progress = kotlinx.coroutines.flow.MutableStateFlow<Map<String, Float>>(emptyMap())
    /**
     * How far the file transfers running right now are, from 0 to 1, by [transferKey]. A transfer that is not
     * listed is not running, or its length is not known yet.
     */
    val progress: kotlinx.coroutines.flow.StateFlow<Map<String, Float>> = _progress

    private fun showProgress(key: String, done: Long, of: Long) {
        val now = if (of <= 0) 0f else (done.toDouble() / of).toFloat().coerceIn(0f, 1f)
        val before = _progress.value[key]
        // Whole percents are enough; a large download would otherwise report tens of thousands of times.
        if (before != null && now < 1f && now - before < 0.01f) return
        // Several transfers report from their own threads: each change is made on top of the newest state.
        _progress.update { it + (key to maxOf(now, it[key] ?: 0f)) }
    }
    private fun clearProgress(key: String) { _progress.update { it - key } }
    /** How far each large upload had got when it was last seen to move: a try that gets no further counts as failed. */
    private val uploadReached = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /** The name of a message's file transfer in [progress]. */
    fun transferKey(outgoing: Boolean, messageId: String): String = (if (outgoing) "o" else "i") + messageId

    /** A large file of a deleted message is no longer wanted: neither its copy here nor what the server has of it. */
    private suspend fun abandonUpload(messageId: String, uploadId: String? = journal.uploadId(messageId)) {
        journal.drop(messageId)
        uploadReached.remove(messageId)
        if (uploadId != null) try { api.cancelUpload(uploadId) } catch (e: IOException) { } catch (e: ApiCallException) { }
    }
    private var jobs: List<Job> = emptyList()

    @Synchronized fun start() {
        if (jobs.any { it.isActive }) return
        // Whatever is in the scratch folder belongs to transfers that died with the previous run.
        if (transfers.isEmpty()) tempDir.listFiles()?.forEach { it.delete() }
        scope.launch(dispatcher) {
            guarded("tidy transfers") {
                journal.keepOnly(store.pendingOutgoing().map { it.id })
                // The beginning of a download nobody came back for in a week.
                val old = clock() - 7L * 24 * 3600 * 1000
                transferDir.listFiles()?.filter { it.name.startsWith("down-") && it.lastModified() < old }?.forEach { it.delete() }
            }
        }
        jobs = listOf(
            scope.launch { connection.incoming.collect { frame -> guarded("frame") { handle(frame) } } },
            // A status is over after a day, whether or not anything else happens on this phone.
            scope.launch { while (isActive) { guarded("stories") { stories.sweep() }; delay(STORY_SWEEP_MS) } },
            scope.launch {
                connection.state.collect { state ->
                    when (state) {
                        ConnState.CONNECTED -> {
                            // first of all, so that what the server answers next already leaves blocked people out
                            blocked?.let { connection.send(ClientFrame.Blocked(it.toList())) }
                            presence.onConnected(); guarded("connect") { onConnected() }
                        }
                        ConnState.UNAUTHORIZED -> { presence.onDisconnected(); _events.emit(EngineEvent.Unauthorized) }
                        else -> { presence.onDisconnected(); inFlight.clear(); receiptsInFlight.clear() }
                    }
                }
            },
            scope.launch {
                while (isActive) {
                    delay(retryIntervalMs)
                    if (connection.state.value == ConnState.CONNECTED) guarded("retry") { flushOutbox(); flushReceipts() }
                }
            },
        )
        connection.start()
    }

    @Synchronized fun stop() {
        connection.stop()
        jobs.forEach { it.cancel() }
        jobs = emptyList()
        typingTimers.values.forEach { it.cancel() }
        typingTimers.clear()
    }

    /**
     * Stores the message first (so it survives anything), then sends it now or as soon as there is a connection.
     * [id] is given by whoever must be able to tell later whether this very message went out (one that was set for
     * a later time); it has to be new.
     */
    suspend fun sendText(peerUserId: String, body: String, replyTo: Quote? = null, forwarded: Boolean = false,
                         id: String = UUID.randomUUID().toString(), preview: LinkPreview? = null, mentions: List<String> = emptyList()): ChatMessage {
        require(body.isNotEmpty() && body.length <= MAX_BODY_CHARS) { "message must be 1 to $MAX_BODY_CHARS characters" }
        val msg = ChatMessage(id, peerUserId, true, body, clock(), null, MsgStatus.PENDING,
            replyTo = replyTo?.sanitized(), forwarded = forwarded, preview = preview?.sanitized(),
            mentions = withContext(dispatcher) { meant(peerUserId, mentions) }).let { it.copy(preview = it.shownPreview()) }
        withContext(dispatcher) { queue(msg) }
        return msg
    }

    /**
     * Sends a place, a contact, a poll or an event. Its words ([shareWords]) go along for apps that do not know
     * about shares. Like [sendText], the message is stored first and goes out now or later.
     */
    suspend fun sendShare(peerUserId: String, share: Share, replyTo: Quote? = null, forwarded: Boolean = false,
                          id: String = UUID.randomUUID().toString()): ChatMessage {
        val now = clock()
        val clean = requireNotNull(share.sanitized(now)) { "nothing to share" }
        val msg = ChatMessage(id, peerUserId, true, shareWords(clean, words = placeWords()), now, null, MsgStatus.PENDING,
            replyTo = replyTo?.sanitized(), forwarded = forwarded, share = clean)
        withContext(dispatcher) { queue(msg) }
        return msg
    }

    /** This person's answer to a poll: the answers chosen, by their place in it. None takes the vote back. */
    suspend fun vote(chatId: String, messageId: String, picked: Set<Int>) = withContext(dispatcher) {
        val m = checkNotNull(store.find(chatId, messageId)) { "no such message" }
        val poll = checkNotNull(m.share?.poll?.takeIf { !m.deleted }) { "not a poll" }
        require(picked.all { it in poll.options.indices } && (poll.multiple || picked.size <= 1)) { "not an answer this poll allows" }
        answer(chatId, m, Content.Change.VOTE, Content.Change.vote(picked))
    }

    /**
     * This person tapped answer number [option] of a poll: chosen if it was not, taken back if it was; where only one
     * answer is allowed it replaces the other. Taps are taken one after the other, each from what the one before left.
     */
    suspend fun toggleVote(chatId: String, messageId: String, option: Int) = withContext(dispatcher) {
        answerLock.withLock {
            val m = checkNotNull(store.find(chatId, messageId)) { "no such message" }
            val poll = checkNotNull(m.share?.poll?.takeIf { !m.deleted }) { "not a poll" }
            require(option in poll.options.indices) { "not an answer of this poll" }
            answer(chatId, m, Content.Change.VOTE, Content.Change.vote(tapped(poll, chosen(poll, m.answers[self.userId]), option)))
        }
    }
    private val answerLock = Mutex()

    /** Whether this person comes to an event: one of [Content.Change.GOING], MAYBE, NOT_GOING, or empty to take the answer back. */
    suspend fun rsvp(chatId: String, messageId: String, answer: String) = withContext(dispatcher) {
        val m = checkNotNull(store.find(chatId, messageId)) { "no such message" }
        val event = checkNotNull(m.share?.event?.takeIf { !m.deleted }) { "not an event" }
        check(!event.cancelled) { "the event is off" }
        require(Content.Change("x", "x", Content.Change.RSVP, answer, 0).sanitized() != null) { "not an answer to an event" }
        answer(chatId, m, Content.Change.RSVP, answer)
    }

    private suspend fun answer(chatId: String, m: ChatMessage, kind: String, value: String) {
        val me = self.userId
        store.update(chatId, m.outgoing, m.id) { it.copy(answers = if (value.isEmpty()) it.answers - me else it.answers + (me to value)) }
        _events.emit(EngineEvent.MessageChanged(chatId, m.id))
        queueChange(chatId, m.id, kind, value, clock())
    }

    /**
     * This person has listened to a received voice message (or watched a video note). Its writer is told, once —
     * and in a group nobody else is.
     */
    suspend fun markPlayed(chatId: String, messageId: String) = withContext(dispatcher) {
        val m = store.message(chatId, false, messageId) ?: return@withContext
        val me = self.userId
        if (m.kind != MsgKind.TEXT || m.deleted || m.attachment?.playable != true || m.played(me)) return@withContext
        val at = clock()
        store.update(chatId, false, messageId) { it.copy(answers = it.answers + (me to playedMark(at))) }
        _events.emit(EngineEvent.MessageChanged(chatId, messageId))
        // Someone who is blocked is not told that what they sent earlier was listened to, as with "read". (In a group they are.)
        if (groupIdOf(chatId) == null && shutOut(m.author(me))) return@withContext
        // To the writer alone, in the chat between the two: the change names the group, so their phone finds the message.
        val c = Content.Change(UUID.randomUUID().toString(), messageId, Content.Change.PLAYED, "", at, groupIdOf(chatId))
        queue(ChatMessage(c.id, m.author(me), true, c.toJson(), at, null, MsgStatus.PENDING, MsgKind.CHANGE))
    }

    /** Calls off an event this person wrote. */
    suspend fun cancelEvent(chatId: String, messageId: String) = withContext(dispatcher) {
        val m = checkNotNull(store.message(chatId, true, messageId)) { "not a message of yours" }
        val event = checkNotNull(m.share?.event?.takeIf { !m.deleted }) { "not an event" }
        if (event.cancelled) return@withContext
        store.update(chatId, true, messageId) { it.copy(share = Share(event = event.copy(cancelled = true))) }
        _events.emit(EngineEvent.MessageChanged(chatId, messageId))
        queueChange(chatId, messageId, Content.Change.CANCEL, "", clock())
    }

    /**
     * Where the writer of a live place is now; null ends the sharing. A position goes out at once or not at all —
     * an old one is worth nothing later — and the answer says whether it went out. The end is told reliably.
     * Throws [IllegalStateException] when the sharing is over for good: the message is gone or was never a live
     * place, the other person is blocked, or the group was left.
     */
    suspend fun moved(chatId: String, messageId: String, position: Position?): Boolean = withContext(dispatcher) {
        val m = checkNotNull(store.message(chatId, true, messageId)) { "not a message of yours" }
        val place = checkNotNull(m.share?.location?.takeIf { it.liveUntil != null && !m.deleted }) { "not a live place" }
        val until = place.liveUntil ?: 0
        val now = clock()
        // What is written is worked out from what is stored at that moment: a position on its way must not undo a stop.
        suspend fun endHere() {
            var ended = false
            store.update(chatId, true, messageId) { cur ->
                val p = cur.share?.location
                if (p == null || (p.liveUntil ?: 0) <= now) cur else { ended = true; cur.copy(share = Share(location = p.copy(liveUntil = now))) }
            }
            if (ended) _events.emit(EngineEvent.MessageChanged(chatId, messageId))
        }
        if (position == null) {
            if (until > now) endHere()
            queueChange(chatId, messageId, Content.Change.MOVED, "", now)
            return@withContext true
        }
        require(position.valid()) { "not a place on the globe" }
        if (now >= until) return@withContext false
        // Someone who is blocked is told nothing, least of all where one is; and a group one has left neither.
        // Either ends the sharing for good — it does not quietly go on when the block is lifted.
        val groupId = groupIdOf(chatId)
        val recipients = if (groupId == null) {
            if (shutOut(chatId)) { endHere(); error("blocked: the sharing is over") }
            listOf(chatId)
        } else {
            groups.group(groupId)?.takeIf { it.has(self.userId) }?.members?.map { it.userId }?.minus(self.userId)
                ?: run { endHere(); error("no longer in the group: the sharing is over") }
        }
        if (connection.state.value != ConnState.CONNECTED) return@withContext false
        var live = false
        store.update(chatId, true, messageId) { cur ->
            val p = cur.share?.location
            if (p == null || cur.deleted || (p.liveUntil ?: 0) <= now) cur
            else { live = true; cur.copy(share = Share(location = p.copy(lat = position.lat, lon = position.lon, accuracy = position.accuracy, at = now))) }
        }
        if (!live) return@withContext false
        _events.emit(EngineEvent.MessageChanged(chatId, messageId))
        var sent = false
        for (to in recipients) {
            val c = Content.Change(UUID.randomUUID().toString(), messageId, Content.Change.MOVED, Content.Change.moved(position), now, groupIdOf(chatId))
            sendLock.withLock {
                try { if (sendEncrypted(to, c, "p:${c.id}")) sent = true } catch (e: ApiCallException) { } catch (e: IOException) { }
            }
        }
        sent
    }

    /**
     * Sends [file] with an optional [caption]. The file must stay where it is: it is what the chat shows for this message.
     * Like [sendText], the message is stored first and goes out now or later.
     */
    suspend fun sendAttachment(peerUserId: String, file: File, meta: OutgoingAttachment, caption: String = "",
                               replyTo: Quote? = null, forwarded: Boolean = false, mentions: List<String> = emptyList()): ChatMessage {
        require(caption.length <= MAX_BODY_CHARS) { "caption must be at most $MAX_BODY_CHARS characters" }
        val attachment = MessageAttachment(meta.kind, meta.mime, meta.fileName, file.length(), meta.width, meta.height, meta.durationMs,
            meta.preview, localPath = file.absolutePath, round = meta.round && meta.kind == AttachmentKind.VIDEO,
            waveform = meta.waveform?.takeIf { meta.kind == AttachmentKind.VOICE && app.familychat.core.media.Waveform.decode(it) != null })
        val msg = ChatMessage(UUID.randomUUID().toString(), peerUserId, true, caption, clock(), null, MsgStatus.PENDING, attachment = attachment,
            replyTo = replyTo?.sanitized(), forwarded = forwarded, mentions = withContext(dispatcher) { meant(peerUserId, mentions) })
        withContext(dispatcher) { queue(msg) }
        return msg
    }

    /**
     * Sends on a file that is already on the server, without fetching or uploading it again. Only works while the
     * server still has it, so it suits a peer that passes files on unopened (the echo contact).
     */
    suspend fun forwardAttachment(peerUserId: String, attachment: MessageAttachment, caption: String = ""): ChatMessage {
        require(caption.length <= MAX_BODY_CHARS) { "caption must be at most $MAX_BODY_CHARS characters" }
        requireNotNull(attachment.toWire()) { "the file is not on the server" }
        val msg = ChatMessage(UUID.randomUUID().toString(), peerUserId, true, caption, clock(), null, MsgStatus.PENDING,
            attachment = attachment.copy(localPath = null, transfer = TransferState.DONE, failure = null))
        withContext(dispatcher) { queue(msg) }
        return msg
    }

    // ---- what happens to a message afterwards ----

    /** How long after sending its writer may still change a message, and delete it for everyone. */
    @Volatile var editWindowMs: Long = 15 * 60_000L
    @Volatile var deleteWindowMs: Long = 60 * 3600_000L
    /**
     * How much later than that a change may still reach the server: it may have waited on a phone without a
     * connection. The time a phone writes into its own change is not believed beyond this.
     */
    @Volatile var lateArrivalMs: Long = 24 * 3600_000L

    /** Puts this person's reaction on a message; an empty [emoji] takes it back. One reaction per person and message. */
    suspend fun react(chatId: String, messageId: String, emoji: String) = withContext(dispatcher) {
        require(emoji.length <= Content.Change.MAX_REACTION_CHARS) { "a reaction is one emoji" }
        val m = checkNotNull(store.find(chatId, messageId)) { "no such message" }
        check(m.kind == MsgKind.TEXT && !m.deleted) { "nothing to react to" }
        val me = self.userId
        store.update(chatId, m.outgoing, m.id) { it.copy(reactions = if (emoji.isEmpty()) it.reactions - me else it.reactions + (me to emoji)) }
        _events.emit(EngineEvent.MessageChanged(chatId, messageId))
        queueChange(chatId, messageId, Content.Change.REACT, emoji, clock())
    }

    /** Replaces the text of one of this person's own messages, while [editWindowMs] has not passed. */
    suspend fun edit(chatId: String, messageId: String, body: String) = withContext(dispatcher) {
        require(body.length <= MAX_BODY_CHARS) { "message must be at most $MAX_BODY_CHARS characters" }
        val m = checkNotNull(store.message(chatId, true, messageId)) { "not a message of yours" }
        require(body.isNotEmpty() || m.attachment != null) { "a message needs words" }
        check(m.kind == MsgKind.TEXT && !m.deleted) { "nothing to edit" }
        check(m.share == null) { "a share has no words to edit" }
        val at = clock()
        check(at - m.sentAt <= editWindowMs) { "too late to edit" }
        store.update(chatId, true, messageId) { it.copy(body = body, editedAt = at) }
        _events.emit(EngineEvent.MessageChanged(chatId, messageId))
        queueChange(chatId, messageId, Content.Change.EDIT, body, at)
    }

    /**
     * Takes a message back on every phone, while [deleteWindowMs] has not passed: one of this person's own, or, as
     * an admin of the group, anyone's (it then says who took it back).
     */
    suspend fun deleteForEveryone(chatId: String, messageId: String) = withContext(dispatcher) {
        val own = store.message(chatId, true, messageId)
        val m = own ?: checkNotNull(store.message(chatId, false, messageId)?.takeIf { asAdmin(chatId) }) { "not a message of yours" }
        check(m.kind == MsgKind.TEXT && !m.deleted) { "nothing to delete" }
        val at = clock()
        check(at - m.sentAt <= deleteWindowMs) { "too late to delete for everyone" }
        store.update(chatId, m.outgoing, messageId) { it.asDeleted(by = self.userId.takeIf { own == null }) }
        _events.emit(EngineEvent.MessageChanged(chatId, messageId, m.attachment?.localPath))
        queueChange(chatId, messageId, Content.Change.DELETE, "", at)
    }

    /**
     * Pins a message to the top of its chat for everyone in it, until [until]; null takes the pin off. Anyone in the
     * chat may do either. A chat shows [MAX_PINS] pins: one more takes the place of the oldest.
     */
    suspend fun pin(chatId: String, messageId: String, until: Long?) = withContext(dispatcher) {
        val m = checkNotNull(store.find(chatId, messageId)) { "no such message" }
        check(m.kind == MsgKind.TEXT && !m.deleted) { "nothing to pin" }
        // never older than what this phone already knows of: the other phone's clock may be a little ahead
        val at = maxOf(clock(), (m.pinnedAt ?: 0) + 1)
        require(until == null || (until > at && until - at <= MAX_PIN_MS)) { "a pin lasts up to a month" }
        setPin(chatId, m, until, at, self.userId, null)
        queueChange(chatId, messageId, Content.Change.PIN, until?.toString().orEmpty(), at)
    }

    /** Puts a pin on [m] or takes it off, as [by] decided at [at]. False if this phone already knows of a later decision. */
    private suspend fun setPin(chatId: String, m: ChatMessage, until: Long?, at: Long, by: String, serverTimestamp: Long?): Boolean {
        if (at <= (m.pinnedAt ?: Long.MIN_VALUE)) return false
        val already = m.pinned(at)
        store.update(chatId, m.outgoing, m.id) { it.copy(pinnedUntil = until, pinnedAt = at) }
        if (until != null) {
            // The oldest make room; their time stays, so that the pin that was replaced does not come back late.
            // Counted as of when the pin was made, not as of now: a phone that hears of it days later must end
            // up with the same pins as the phones that were there.
            for (old in pinnedMessagesBeyond(store.pinned(chatId), at)) {
                store.update(chatId, old.outgoing, old.id) { it.copy(pinnedUntil = null) }
                _events.emit(EngineEvent.MessageChanged(chatId, old.id))
            }
            val mine = by == self.userId
            // a line in the chat — not again for a message that is pinned already and only stays longer
            if (!already) store.insert(ChatMessage("pin-${UUID.randomUUID()}", chatId, mine, m.id, at, serverTimestamp, if (mine) MsgStatus.SENT else MsgStatus.RECEIVED_READ,
                MsgKind.PIN_NOTE, senderUserId = by.takeIf { !mine && chatId != by }))
        }
        _events.emit(EngineEvent.MessageChanged(chatId, m.id))
        return true
    }

    /** Takes a message off this phone only. */
    suspend fun deleteForMe(chatId: String, outgoing: Boolean, messageId: String) = withContext(dispatcher) {
        val m = store.message(chatId, outgoing, messageId) ?: return@withContext
        store.delete(chatId, outgoing, messageId)
        _events.emit(EngineEvent.MessageChanged(chatId, messageId, m.attachment?.localPath))
        if (outgoing && m.attachment != null) abandonUpload(messageId)
    }

    /** Stars a message on this phone, or takes the star away. Nobody else learns of it. */
    suspend fun star(chatId: String, outgoing: Boolean, messageId: String, starred: Boolean) = withContext(dispatcher) {
        if (store.update(chatId, outgoing, messageId) { it.copy(starred = starred) }) _events.emit(EngineEvent.MessageChanged(chatId, messageId))
    }

    /**
     * Sends a change to a message as it is, to the chat's other phones. Nothing is checked here and nothing changes
     * on this phone: [react], [edit] and [deleteForEveryone] do that. Every receiving phone checks for itself.
     */
    suspend fun sendChange(chatId: String, messageId: String, kind: String, value: String, sentAt: Long = clock()) = withContext(dispatcher) {
        queueChange(chatId, messageId, kind, value, sentAt)
    }

    private suspend fun queueChange(chatId: String, messageId: String, kind: String, value: String, at: Long) {
        val c = Content.Change(UUID.randomUUID().toString(), messageId, kind, value, at, groupIdOf(chatId))
        queue(ChatMessage(c.id, chatId, true, c.toJson(), at, null, MsgStatus.PENDING, MsgKind.CHANGE))
    }

    /** Whether this person is an admin of the group whose chat [chatId] is. */
    private suspend fun asAdmin(chatId: String): Boolean = groupIdOf(chatId)?.let { groups.group(it) }?.isAdmin(self.userId) == true

    /** The people a message in [chatId] may call by name: members of that group, or everybody. Nobody between two people. */
    private suspend fun meant(chatId: String, raw: List<String>?): List<String> {
        val group = groupIdOf(chatId)?.let { groups.group(it) } ?: return emptyList()
        return app.familychat.protocol.cleanMentions(raw).filter { it == app.familychat.protocol.MENTION_ALL || group.has(it) }
    }

    private fun ChatMessage.asDeleted(by: String? = null) = copy(deletedBy = by, mentions = emptyList(), body = "", attachment = null, replyTo = null, preview = null, pinnedUntil = null, reactions = emptyMap(), deleted = true, editedAt = null, starred = false, share = null, answers = emptyMap())

    /** Fetches the file of a received message. Does nothing if it is already here or being fetched. */
    suspend fun download(peerUserId: String, messageId: String) = withContext(dispatcher) {
        guarded("download") { fetch(peerUserId, messageId) }
    }

    /** Puts a FAILED message back in the queue. */
    suspend fun retry(messageId: String) = withContext(dispatcher) {
        uploadTries.remove(messageId)   // asked for by a person: no waiting, and the count of failed tries starts again
        if (store.setOutgoingStatus(messageId, MsgStatus.PENDING)) _events.emit(EngineEvent.StatusChanged(messageId, MsgStatus.PENDING))
        store.outgoing(messageId)?.takeIf { it.status == MsgStatus.PENDING }?.let { guarded("send") { transmit(it) } }
    }

    suspend fun markRead(peerUserId: String) = withContext(dispatcher) {
        val marks = store.markIncomingRead(peerUserId)
        if (marks.isEmpty()) return@withContext
        // Each sender is told about their own messages: in a group that is several people.
        // Someone who is blocked is not told that what they wrote earlier has now been read. (In a group they are.)
        for ((sender, theirs) in marks.groupBy({ it.senderUserId }, { it.id })) if (!(sender == peerUserId && shutOut(sender))) store.enqueueReceipt(sender, ReceiptKind.READ, theirs)
        guarded("receipt") { flushReceipts() }
    }

    // ---- groups ----

    /** Creates a group with this person as its admin and tells the members. [photo] is a small JPEG, base64. */
    suspend fun createGroup(name: String, memberIds: List<String>, description: String = "", photo: String? = null): Group = withContext(dispatcher) {
        val me = self.userId
        val others = memberIds.distinct().filter { it != me }
        val group = Group(UUID.randomUUID().toString(), name, description, photo,
            listOf(GroupMember(me, true, since = 1)) + others.map { GroupMember(it, since = 1) }, 1, me, clock(), selfSince = 1,
            settings = app.familychat.protocol.GroupSettings.OPEN)
        publish(null, group, GroupAction.CREATED, others)
    }

    suspend fun renameGroup(groupId: String, name: String): Group = change(groupId, GroupAction.RENAMED) { it.copy(name = name) }
    suspend fun describeGroup(groupId: String, description: String): Group = change(groupId, GroupAction.DESCRIPTION) { it.copy(description = description) }
    suspend fun setGroupPhoto(groupId: String, photo: String?): Group = change(groupId, GroupAction.PHOTO) { it.copy(photo = photo) }

    /** [history]: the newcomers are also given what was said in the group lately ([shareHistory]). */
    suspend fun addMembers(groupId: String, userIds: List<String>, history: Boolean = false): Group {
        val fresh = userIds.distinct()
        val before = groups.group(groupId)
        // Each newcomer's membership is dated with the revision it starts at: see Content.GroupUpdate.memberSince.
        val next = change(groupId, GroupAction.ADDED, fresh) { g -> g.copy(members = g.members + fresh.filterNot(g::has).map { GroupMember(it, since = g.revision + 1) }) }
        if (history) shareHistory(next, fresh.filter { before?.has(it) != true })
        return next
    }

    /** Makes the group's invitation link — or a new one, after which the old one opens nothing. An admin's to do. */
    suspend fun newGroupLink(groupId: String): Group =
        change(groupId, GroupAction.DESCRIPTION, kind = Content.GroupUpdate.LINK) { it.copy(settings = it.settings.copy(link = newLinkToken())) }

    /**
     * Asks to be let into the group of [invite]: each admin the link names is asked, the first phone to see it
     * answers. False if this person is in the group already. What comes of it arrives like any news of a group —
     * or as [EngineEvent.JoinRefused] if the link opens nothing any more.
     */
    suspend fun askToJoin(invite: GroupInvite): Boolean = withContext(dispatcher) {
        val me = self.userId
        if (groups.group(invite.groupId)?.has(me) == true) return@withContext false
        asked += invite.groupId
        val at = clock()
        for (admin in invite.admins.filter { it != me }.distinct().take(MAX_INVITE_ADMINS)) {
            val c = Content.Change(UUID.randomUUID().toString(), invite.groupId, Content.Change.JOIN, invite.token, at)
            queue(ChatMessage(c.id, admin, true, c.toJson(), at, null, MsgStatus.PENDING, MsgKind.CHANGE))
        }
        true
    }

    /** Lets in someone who waits for an admin's yes ([GroupStore.requests]). */
    suspend fun admit(groupId: String, userId: String, history: Boolean = false): Group {
        check(withContext(dispatcher) { groups.requests(groupId).any { it.userId == userId } }) { "nobody of that name is waiting" }
        val next = letIn(groupId, userId)
        withContext(dispatcher) { groups.dropRequest(groupId, userId) }
        _events.emit(EngineEvent.GroupChanged(groupId))
        if (history) shareHistory(next, listOf(userId))
        return next
    }

    /** Says no to someone who waits: they are not told, and may ask again. */
    suspend fun turnAway(groupId: String, userId: String) {
        withContext(dispatcher) { groups.dropRequest(groupId, userId) }
        _events.emit(EngineEvent.GroupChanged(groupId))
    }

    /**
     * Every admin the link names is asked, so two phones may let the same person in at the same moment. Both then
     * make the same change under the same name: phones settle on one of them as always, and write one line.
     */
    private suspend fun letIn(groupId: String, userId: String): Group {
        val since = (groups.group(groupId)?.revision ?: 0) + 1
        val id = UUID.nameUUIDFromBytes("joined|$groupId|$userId|$since".toByteArray()).toString()
        return change(groupId, GroupAction.ADDED, listOf(userId), kind = Content.GroupUpdate.JOINED, id = id) { g ->
            if (g.has(userId)) g else g.copy(members = g.members + GroupMember(userId, since = g.revision + 1))
        }
    }

    /**
     * Gives the newcomers [to] what was written in the group in the last two weeks, the last [HISTORY_MESSAGES]
     * messages at most. Each goes to them alone, saying who wrote it and when; their phones mark it as passed on
     * by this person. A file travels as what the server still holds of it.
     */
    private suspend fun shareHistory(g: Group, to: List<String>) = withContext(dispatcher) {
        val me = self.userId
        val from = clock() - HISTORY_MS
        // (What this phone itself was only told of is not told on, and a file that never reached the server cannot be.)
        val recent = store.lastWritten(g.chatId, from, HISTORY_MESSAGES).filter { it.sharedBy == null && (it.attachment == null || it.attachment.toWire() != null) }
        for (userId in to.filter { it != me && g.has(it) }) for (m in recent) {
            val text = (contentOf(m) as? Content.Text ?: continue).copy(groupId = g.id)
            val at = clock()
            val c = Content.Change(UUID.randomUUID().toString(), m.id, Content.Change.HISTORY, historyValue(m.author(me), text), at, g.id)
            if (c.value.length > Content.Change.MAX_HISTORY_CHARS) continue
            store.insert(ChatMessage(c.id, userId, true, c.toJson(), at, null, MsgStatus.PENDING, MsgKind.CHANGE))
            guarded("send") { transmit(store.outgoing(c.id) ?: return@guarded) }
        }
    }

    /** Someone with a link of the group asks this admin's phone to be let in. */
    private suspend fun onJoinAsk(senderId: String, c: Content.Change) {
        // Asked while this phone was away: it answers once it has heard everything that happened since — another
        // admin may have let the person in, the link may be another one by now.
        if (backlog) { if (heldAsks.size < HELD_ASKS) heldAsks.addLast(senderId to c); return }
        val g = groups.group(c.messageId) ?: return
        // Not (or no longer) an admin here: another admin's phone answers. Someone who is blocked gets no answer.
        if (!g.isAdmin(self.userId) || shutOut(senderId) || g.has(senderId)) return
        if (g.settings.link == null || g.settings.link != c.value || g.members.size >= MAX_GROUP_MEMBERS) {
            val at = clock()
            val no = Content.Change(UUID.randomUUID().toString(), g.id, Content.Change.JOIN_REFUSED, "", at)
            store.insert(ChatMessage(no.id, senderId, true, no.toJson(), at, null, MsgStatus.PENDING, MsgKind.CHANGE))
            guarded("send") { transmit(store.outgoing(no.id) ?: return@guarded) }
            return
        }
        if (g.settings.approve) {
            groups.addRequest(JoinRequest(g.id, senderId, clock()))
            _events.emit(EngineEvent.GroupChanged(g.id))
        } else letIn(g.id, senderId)
    }

    /** A message from before this person came, passed on by someone who may add to the group. */
    private suspend fun onHistory(chatId: String, senderId: String, c: Content.Change, serverTimestamp: Long) {
        val g = groups.group(c.groupId ?: return) ?: return
        if (!g.isAdmin(senderId) && !g.mayAdd(senderId)) return
        // Believed only of whoever brought this person into the group, right after that, and no more of it than is
        // ever passed on: otherwise any member could make up, at any time, what another one "said before".
        val brought = broughtIn[g.id]?.takeIf { senderId in it.by && serverTimestamp - it.at in -HISTORY_SLACK_MS..HISTORY_WINDOW_MS && it.left > 0 } ?: return
        val (by, text) = parseHistory(c.value) ?: return
        // Nobody writes in this person's name, and a message is what it says it is. One that is here already stays.
        if (by == self.userId || text.id != c.messageId || text.groupId != g.id || store.find(chatId, text.id) != null) return
        brought.left--
        // It was written before this person came, whatever it says.
        onText(chatId, by, text.copy(sentAt = text.sentAt.coerceAtMost(brought.at)), serverTimestamp, announce = false, sharedBy = senderId)
        _events.emit(EngineEvent.MessageChanged(chatId, text.id))
    }

    suspend fun removeMember(groupId: String, userId: String): Group {
        require(userId != self.userId) { "to go yourself, leave the group" }
        val next = change(groupId, GroupAction.REMOVED, listOf(userId)) { g -> g.copy(members = g.members.filter { it.userId != userId }) }
        // Whoever was removed knows the group's link (every member's phone holds it), and has just been sent the
        // group as it stands. So the link becomes another one, told to those who are still in.
        return if (next.settings.link != null) newGroupLink(groupId) else next
    }

    suspend fun setAdmin(groupId: String, userId: String, admin: Boolean): Group =
        change(groupId, if (admin) GroupAction.PROMOTED else GroupAction.DEMOTED, listOf(userId)) { g ->
            g.copy(members = g.members.map { if (it.userId == userId) it.copy(admin = admin) else it })
        }

    /** Who may do what in the group: an admin decides. */
    suspend fun setGroupSettings(groupId: String, settings: app.familychat.protocol.GroupSettings): Group =
        change(groupId, GroupAction.DESCRIPTION, kind = Content.GroupUpdate.RULES) { it.copy(settings = settings.sanitized()) }

    /** Leaves the group. The chat stays on this phone; nothing more arrives in it. */
    suspend fun leaveGroup(groupId: String): Group = change(groupId, GroupAction.LEFT) { g -> g.withoutMember(self.userId) }

    private companion object {
        const val STORY_SWEEP_MS = 10L * 60 * 1000
        const val HISTORY_MESSAGES = 50
        const val HISTORY_MS = 14L * 24 * 3600 * 1000
        /** How long after bringing someone in their bringer may pass on what was said before (by the server's clock), */
        const val HISTORY_WINDOW_MS = 10L * 60 * 1000
        /** and how far before: the two travel one after the other, and may be stamped within the same moment. */
        const val HISTORY_SLACK_MS = 60_000L
        const val HELD_ASKS = 100
    }

    /** Who brought this person into a group ([by]: the one who sent the news, and the member it repeats), when, and how many messages from before are still taken from them. */
    private class Brought(val by: Set<String>, val at: Long, var left: Int)
    private val broughtIn = java.util.concurrent.ConcurrentHashMap<String, Brought>()
    /** Askings to be let into a group that came while this phone was catching up. */
    private val heldAsks = ArrayDeque<Pair<String, Content.Change>>()

    private suspend fun change(groupId: String, action: GroupAction, subjects: List<String> = emptyList(), kind: String? = null,
                               /** Set where two phones may make the very same change (see [letIn]): then it is one change, with one line in the chat. */
                               id: String? = null, edit: (Group) -> Group): Group = withContext(dispatcher) {
        val me = self.userId
        val current = checkNotNull(groups.group(groupId)) { "no such group" }
        check(current.has(me)) { "you are not in this group" }
        val allowed = when {
            action == GroupAction.LEFT || current.isAdmin(me) -> true
            kind != null -> false
            action == GroupAction.RENAMED || action == GroupAction.DESCRIPTION || action == GroupAction.PHOTO -> current.mayEdit(me)
            action == GroupAction.ADDED -> current.mayAdd(me)
            else -> false
        }
        check(allowed) { "only an admin can change this in the group" }
        // Leaving is not a change of the group's details: it does not count up the revision, on this phone or others.
        val next = if (action == GroupAction.LEFT) edit(current) else edit(current).copy(revision = current.revision + 1, lastEditor = me)
        publish(current, next, action, subjects, kind, id = id)
    }

    /** A call of the group may be under way: whoever is no longer in the group is out of it. Never stops the change itself. */
    private suspend fun callsOnGroupChanged(groupId: String) {
        try { calls?.onGroupChanged(groupId) } catch (e: CancellationException) { throw e } catch (e: Exception) { }
    }

    /** Stores the new state, writes the line for the chat, and sends both to everyone who was or now is a member. */
    private suspend fun publish(before: Group?, wanted: Group, action: GroupAction, subjects: List<String>, kind: String? = null,
                                /** Set when this repeats a member's change ([Content.GroupUpdate.CONFIRMED]): no line of its own in the chat. */
                                origin: String? = null, by: String? = null, id: String? = null): Group {
        val me = self.userId
        if (action == GroupAction.LEFT && wanted.members.isEmpty()) {
            // The last person leaves: there is nobody to tell. The line in the chat is all that is written.
            groups.save(wanted)
            val line = Content.GroupUpdate(UUID.randomUUID().toString(), wanted.id, wanted.revision, wanted.name, "", null, listOf(GroupMemberWire(me)), action, emptyList(), clock())
            store.insert(ChatMessage(line.id, wanted.chatId, true, line.toJson(), line.sentAt, null, MsgStatus.SENT, MsgKind.GROUP_NOTE))
            _events.emit(EngineEvent.GroupChanged(wanted.id))
            callsOnGroupChanged(wanted.id)
            return wanted
        }
        val update = requireNotNull(Content.GroupUpdate(id ?: UUID.randomUUID().toString(), wanted.id, wanted.revision, wanted.name, wanted.description,
            wanted.photo, wanted.members.map { GroupMemberWire(it.userId, it.admin, it.since) }, action, subjects, clock(),
            memberSince = if (action == GroupAction.LEFT) (before?.members?.firstOrNull { it.userId == me }?.since ?: wanted.selfSince) else 0,
            settings = wanted.settings, kind = kind, origin = origin, by = by,
        ).sanitized()) { "a group needs a name and 1 to $MAX_GROUP_MEMBERS members" }
        require(action == GroupAction.LEFT || update.members.any { it.admin }) { "a group needs an admin" }
        val next = wanted.copy(name = update.name, description = update.description, photo = update.photo)
        groups.save(next)
        // (What repeats a member's change travels like a change to a message: it is nothing to read in the chat.)
        val note = ChatMessage(update.id, next.chatId, true, update.toJson(), update.sentAt, null, MsgStatus.PENDING, if (origin != null) MsgKind.CHANGE else MsgKind.GROUP_NOTE)
        store.insert(note)
        val old = before?.members.orEmpty().map { it.userId }
        val now = next.members.map { it.userId }
        // Newcomers first: they must know the group before anyone writes to them in it.
        store.addDeliveries(note.id, ((now - old.toSet()) + old + now).distinct() - me)
        for (gone in old - now.toSet()) stopWaitingFor(next.chatId, gone, except = note.id)
        _events.emit(EngineEvent.GroupChanged(next.id))
        callsOnGroupChanged(next.id)
        guarded("send") { transmit(note) }
        showEarly(next)
        return next
    }

    /** [userId] is out of the group: earlier messages no longer wait for that phone to confirm them. */
    private suspend fun stopWaitingFor(chatId: String, userId: String, except: String? = null) {
        for (id in store.dropOpenDeliveries(chatId, userId, except).distinct()) settle(id)
    }

    /**
     * Someone wrote to this phone in a group it is no longer in — their phone missed that. Tell it (again), at most
     * once in ten minutes per person and group.
     */
    private suspend fun sayNotInGroup(toUserId: String, group: Group) {
        val key = "${group.id}|$toUserId"
        val now = monotonicMs()
        if (notInGroupSaid[key]?.let { now - it < 600_000 } == true) return
        notInGroupSaid[key] = now
        // It says nothing about the group itself: the receiver only takes from it that this person is out.
        val update = Content.GroupUpdate(UUID.randomUUID().toString(), group.id, group.revision.coerceAtLeast(1), "-", "", null,
            listOf(GroupMemberWire(toUserId)), GroupAction.LEFT, emptyList(), clock(), memberSince = group.selfSince)
        sendLock.withLock {
            try { sendEncrypted(toUserId, update, "x:${UUID.randomUUID()}") } catch (e: ApiCallException) { } catch (e: IOException) { }
        }
    }

    /**
     * Someone who is not in the group wrote into it — their phone holds a change that lost against another one, or
     * missed that they were removed. An admin's phone tells them how the group stands, at most once in ten minutes
     * per person and group. (A phone that is merely ahead of this one ignores that: its revision is newer.)
     */
    private suspend fun sayNotAMember(toUserId: String, group: Group) {
        if (!group.isAdmin(self.userId)) return
        val key = "${group.id}|$toUserId|out"
        val now = monotonicMs()
        if (notInGroupSaid[key]?.let { now - it < 600_000 } == true) return
        notInGroupSaid[key] = now
        val update = Content.GroupUpdate(UUID.randomUUID().toString(), group.id, group.revision, group.name, group.description, null,
            group.members.map { GroupMemberWire(it.userId, it.admin, it.since) }, GroupAction.REMOVED, listOf(toUserId), clock()).sanitized() ?: return
        sendLock.withLock {
            try { sendEncrypted(toUserId, update, "x:${UUID.randomUUID()}") } catch (e: ApiCallException) { } catch (e: IOException) { }
        }
    }

    /** Changes to messages that are not here yet: see [onChange]. Kept in memory only, few, and not for long. */
    private class Kept(val senderId: String, val change: Content.Change, val serverTimestamp: Long, val at: Long)
    private val keptChanges = ArrayDeque<Kept>()

    private fun keepForLater(senderId: String, change: Content.Change, serverTimestamp: Long) {
        val now = monotonicMs()
        keptChanges.removeAll { now - it.at > EARLY_KEPT_MS }
        if (keptChanges.size >= EARLY_KEPT) keptChanges.removeFirst()
        keptChanges.addLast(Kept(senderId, change, serverTimestamp, now))
    }

    /** The message [messageId] has arrived: what was said about it before is applied now, in the order it came. */
    private suspend fun applyKept(messageId: String) {
        if (keptChanges.isEmpty()) return
        val due = keptChanges.filter { it.change.messageId == messageId }
        if (due.isEmpty()) return
        keptChanges.removeAll(due)
        val now = monotonicMs()
        for (k in due) if (now - k.at <= EARLY_KEPT_MS) onChange(k.senderId, k.change, k.serverTimestamp, kept = true)
    }

    /** Messages from people this phone does not yet know as members: see [onGroupText]. Kept in memory only, and few. */
    private class Early(val groupId: String, val senderId: String, val content: Content.Text, val serverTimestamp: Long, val at: Long)
    private val early = ArrayDeque<Early>()

    /** The group changed: what its new members wrote before this phone heard of them is shown now. */
    private suspend fun showEarly(group: Group) {
        if (early.isEmpty()) return
        val now = monotonicMs()
        early.removeAll { now - it.at > EARLY_KEPT_MS }
        val due = early.filter { it.groupId == group.id && group.has(it.senderId) }
        early.removeAll(due)
        if (group.has(self.userId)) for (e in due) onText(group.chatId, e.senderId, e.content, e.serverTimestamp)
    }

    private fun Group.withoutMember(userId: String): Group {
        val rest = members.filter { it.userId != userId }
        // A group always has an admin: if the last one goes, the longest-standing member takes over.
        return copy(members = if (rest.isEmpty() || rest.any { it.admin }) rest else listOf(rest.first().copy(admin = true)) + rest.drop(1))
    }

    /** Stores an outgoing message — for a group, with one delivery per member — and sends it if it can go now. */
    private suspend fun queue(msg: ChatMessage) {
        val groupId = groupIdOf(msg.peerUserId)
        val recipients = if (groupId == null) null else {
            val g = checkNotNull(groups.group(groupId)) { "no such group" }
            check(g.has(self.userId)) { "you are not in this group" }
            // Reactions, votes and the like stay open to everybody: only writing is the admins'.
            if (msg.kind == MsgKind.TEXT) check(g.maySend(self.userId)) { "only admins can write in this group" }
            g.members.map { it.userId } - self.userId
        }
        store.insert(msg)
        if (recipients != null) store.addDeliveries(msg.id, recipients)
        guarded("send") { transmit(msg) }
    }

    /** "Online" and "last seen": what this phone tells about its owner, and what it learns about the person whose chat is open. */
    val presence = PresenceTracker { connection.send(it) }

    fun setTyping(peerUserId: String, typing: Boolean) {
        if (isGroupChat(peerUserId)) return   // "is typing" in groups is not there yet
        connection.send(ClientFrame.Typing(peerUserId, typing))
    }

    // ---- outgoing ----

    private suspend fun onConnected() {
        inFlight.clear(); receiptsInFlight.clear()
        flushOutbox()
        flushReceipts()
        resumeDownloads()
        guarded("stories") { stories.resume() }
        topUpPreKeys()
    }

    private suspend fun flushOutbox() {
        // One message that cannot be sent (say, its recipient's keys are broken) must not hold up the ones behind it.
        for (m in store.pendingOutgoing()) guarded("send") { transmit(m) }
    }

    private suspend fun transmit(msg: ChatMessage, clientMsgId: String = msg.id) {
        if (connection.state.value != ConnState.CONNECTED) return
        // Deleted before it went out: it is not sent at all any more (the deletion follows it, in case a copy got out).
        if (msg.kind == MsgKind.TEXT && msg.deleted) { store.setOutgoingStatus(msg.id, MsgStatus.SENT); return }
        val attachment = msg.attachment
        if (attachment != null && attachment.toWire() == null) {
            // The file has to be on the server first. That can take minutes, so it runs on its own and never holds
            // up other messages; when it is done it comes back here.
            startUpload(msg)
            return
        }
        if (!isGroupChat(msg.peerUserId)) { transmitNow(msg, clientMsgId, msg.peerUserId); return }
        val deliveries = store.deliveries(msg.id)
        if (deliveries.none { it.status == MsgStatus.PENDING }) { settle(msg.id); return }
        for (d in deliveries) if (d.status == MsgStatus.PENDING) transmitNow(msg, copyId(msg.id, d.userId), d.userId)
    }

    /**
     * The send id of one member's copy of a group message. The server keeps one message per sender and send id, so
     * every copy needs its own — and it accepts at most 64 characters, which leaves room for a resend suffix.
     */
    private fun copyId(messageId: String, userId: String): String {
        val who = try {
            val u = UUID.fromString(userId)
            java.nio.ByteBuffer.allocate(16).putLong(u.mostSignificantBits).putLong(u.leastSignificantBits).array()
                .let { java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(it) }
        } catch (e: IllegalArgumentException) { userId.take(22) }
        return "${messageId.replace("-", "").take(32)}>$who"
    }

    /** Works out the ticks of a group message from its deliveries: it is as far as the member who is furthest behind. */
    private suspend fun settle(messageId: String) {
        val all = store.deliveries(messageId)
        val live = all.filter { it.status != MsgStatus.FAILED }   // FAILED: that person is gone from the server
        val status = when {
            all.isEmpty() -> MsgStatus.SENT                        // a group of one
            live.isEmpty() -> MsgStatus.FAILED
            live.any { it.status == MsgStatus.PENDING } -> return
            live.all { it.status == MsgStatus.READ } -> MsgStatus.READ
            live.all { it.status == MsgStatus.READ || it.status == MsgStatus.DELIVERED } -> MsgStatus.DELIVERED
            else -> MsgStatus.SENT
        }
        if (store.setOutgoingStatus(messageId, status)) _events.emit(EngineEvent.StatusChanged(messageId, status))
        if (status == MsgStatus.DELIVERED || status == MsgStatus.READ) arrived(messageId)
    }

    /** A change to a message has reached everyone it was for: what carried it is not needed any more. */
    private suspend fun arrived(messageId: String) {
        val m = store.outgoing(messageId) ?: return
        if (m.kind == MsgKind.CHANGE) store.delete(m.peerUserId, true, messageId)
    }

    private suspend fun deliveryFailed(messageId: String, userId: String) {
        if (store.setDelivery(messageId, userId, MsgStatus.FAILED)) settle(messageId)
    }

    /** What goes over the wire for a stored outgoing message. */
    private fun contentOf(msg: ChatMessage): Content =
        if (msg.kind == MsgKind.GROUP_NOTE || msg.kind == MsgKind.CHANGE) contentFromJson(msg.body)
        else Content.Text(msg.id, msg.body, msg.sentAt, msg.attachment?.toWire(), groupIdOf(msg.peerUserId), msg.replyTo, msg.forwarded, msg.preview, msg.share,
            mentions = msg.mentions.takeIf { it.isNotEmpty() })

    /** Sends one copy to [toUserId]: the peer, or one member of the group. */
    private suspend fun transmitNow(msg: ChatMessage, clientMsgId: String, toUserId: String) = sendLock.withLock {
        val group = isGroupChat(msg.peerUserId)
        if (connection.state.value != ConnState.CONNECTED) return@withLock
        val now = monotonicMs()
        val waiting = inFlight[clientMsgId]
        // Still waiting for the server's answer. Past the timeout the frame is taken as lost (a connection can die
        // unnoticed) and goes out again: the server keeps one copy per clientMsgId, so a repeat is harmless.
        if (waiting != null && now - waiting.at < inFlightTimeoutMs) return@withLock
        inFlight[clientMsgId] = InFlight(msg.id, now, toUserId.takeIf { group })
        var sent = false
        try {
            sent = sendEncrypted(toUserId, contentOf(msg), clientMsgId)
        } catch (e: ApiCallException) {
            // the person is no longer on this server
            if (e.status == 404) { if (group) deliveryFailed(msg.id, toUserId) else fail(msg.id) }
        } catch (e: IOException) {
            // offline or the server is unreachable: the retry loop tries again
        } finally {
            // Also on cancellation or an unexpected error: nothing may stay marked as "on its way" when it is not.
            if (!sent) inFlight.remove(clientMsgId)
        }
    }

    // ---- files ----

    /** False if there is no such message with a file any more (it was deleted meanwhile). */
    private suspend fun changeAttachment(peerUserId: String, outgoing: Boolean, id: String, change: (MessageAttachment) -> MessageAttachment): Boolean {
        val changed = store.updateAttachment(peerUserId, outgoing, id, change)
        if (changed) _events.emit(EngineEvent.AttachmentChanged(peerUserId, outgoing, id))
        return changed
    }

    private fun startUpload(msg: ChatMessage) {
        val tag = "up:${msg.id}"
        // After a failed try the next one waits, longer each time: a weak connection must not send the same
        // large file over and over.
        if (uploadTries[msg.id]?.let { monotonicMs() < it.notBefore } == true) return
        if (!transfers.add(tag)) return
        scope.launch(dispatcher) {
            try {
                guarded("upload") { if (upload(msg)) store.outgoing(msg.id)?.let { transmit(it) } }
            } finally {
                transfers.remove(tag)
            }
        }
    }

    /** Encrypts the file and puts it on the server. True if the message is now ready to go out. */
    private suspend fun upload(msg: ChatMessage): Boolean {
        val peer = msg.peerUserId
        suspend fun giveUp(reason: String): Boolean {
            changeAttachment(peer, true, msg.id) { it.copy(transfer = TransferState.FAILED, failure = reason) }
            fail(msg.id)
            return false
        }
        /** The message stays queued for a later try — or, after [uploadAttempts] failures in a row, is marked as not sent. */
        suspend fun tryLater(progressed: Boolean = false): Boolean {
            val failed = if (progressed) 1 else (uploadTries[msg.id]?.count ?: 0) + 1
            if (failed >= uploadAttempts) { uploadTries.remove(msg.id); return giveUp(TransferFailure.UPLOAD) }
            uploadTries[msg.id] = UploadTry(failed, monotonicMs() + uploadBackoffMs(failed))
            changeAttachment(peer, true, msg.id) { it.copy(transfer = TransferState.NONE) }
            return false
        }
        val att = msg.attachment ?: return false
        val source = att.localPath?.let { File(it) }
        if (source == null || !source.isFile) return giveUp(TransferFailure.MISSING)
        val size = source.length()
        if (size > maxAttachmentBytes) return giveUp(TransferFailure.TOO_LARGE)
        val encryptedSize = AttachmentCipher.encryptedSize(size)
        if (encryptedSize > pieceBytes) return uploadInPieces(msg, source, ::giveUp, ::tryLater)
        if (freeSpace(tempDir.also { it.mkdirs() }) < encryptedSize) return giveUp(TransferFailure.NO_SPACE)
        changeAttachment(peer, true, msg.id) { it.copy(transfer = TransferState.IN_PROGRESS, failure = null) }
        tempDir.mkdirs()
        val sealed = File(tempDir, "up-${UUID.randomUUID()}")
        try {
            val key = AttachmentCipher.newKey()
            val digest = source.inputStream().use { input -> sealed.outputStream().use { out -> AttachmentCipher.encrypt(key, input, size, out) } }
            // In a group every member fetches the file: the server keeps it until that many have.
            val readers = if (isGroupChat(peer)) store.deliveries(msg.id).count { it.status != MsgStatus.FAILED }.coerceAtLeast(1) else 1
            val mediaId = api.uploadMedia(sealed, readers)
            changeAttachment(peer, true, msg.id) {
                it.copy(size = size, mediaId = mediaId, key = key.b64(), digest = digest.b64(), transfer = TransferState.DONE, failure = null)
            }
            uploadTries.remove(msg.id)
            return true
        } catch (e: ApiCallException) {
            if (e.status == 413) return giveUp(if (e.code == TransferFailure.QUOTA) TransferFailure.QUOTA else TransferFailure.TOO_LARGE)
            return tryLater()
        } catch (e: IOException) {
            // The connection dropped, the server is busy or full, or the file changed under us.
            return tryLater()
        } finally {
            sealed.delete()
        }
    }

    /**
     * A large file: its encrypted copy is kept until all of it is on the server, and goes up piece by piece. A try that
     * fails goes on, next time, after the last piece the server has. True if the message is now ready to go out.
     */
    private suspend fun uploadInPieces(
        msg: ChatMessage, source: File,
        giveUp: suspend (String) -> Boolean, tryLater: suspend (Boolean) -> Boolean,
    ): Boolean {
        val peer = msg.peerUserId
        val size = source.length()
        val key = transferKey(true, msg.id)
        var uploadId: String? = null
        var progressed = false
        suspend fun stillWanted() = store.message(peer, true, msg.id)?.attachment != null
        try {
            transferDir.mkdirs()
            var entry = journal.find(msg.id, source)
            if (entry == null) {
                if (freeSpace(transferDir) < AttachmentCipher.encryptedSize(size)) return giveUp(TransferFailure.NO_SPACE)
                changeAttachment(peer, true, msg.id) { it.copy(transfer = TransferState.IN_PROGRESS, failure = null) }
                val part = File(transferDir, journal.sealedFile(msg.id).name + ".part")
                val newKey = AttachmentCipher.newKey()
                val digest = source.inputStream().use { input -> part.outputStream().use { out -> AttachmentCipher.encrypt(newKey, input, size, out) } }
                if (!part.renameTo(journal.sealedFile(msg.id))) { part.delete(); throw IOException("could not keep the encrypted copy") }
                entry = journal.put(msg.id, newKey, digest, source)
            } else {
                changeAttachment(peer, true, msg.id) { it.copy(transfer = TransferState.IN_PROGRESS, failure = null) }
            }
            val total = entry.sealed.length()
            uploadId = entry.uploadId
            var offset = 0L
            if (uploadId != null) {
                // Begun before: go on after what the server has, unless it has cleared the upload away meanwhile.
                try { offset = api.uploadState(uploadId).received } catch (e: ApiCallException) { if (e.status == 404) uploadId = null else throw e }
            }
            if (uploadId == null) {
                // In a group every member fetches the file: the server keeps it until that many have.
                val readers = if (isGroupChat(peer)) store.deliveries(msg.id).count { it.status != MsgStatus.FAILED }.coerceAtLeast(1) else 1
                uploadId = api.beginUpload(total, readers).id
                journal.setUploadId(msg.id, uploadId)
                offset = 0L
            }
            /** A count the server cannot have: the upload is dropped there and begun again at the next try. */
            suspend fun distrust(): Nothing {
                uploadId?.let { id -> try { api.cancelUpload(id) } catch (e: IOException) { } catch (e: ApiCallException) { } }
                journal.setUploadId(msg.id, null)
                uploadReached.remove(msg.id)
                throw IOException("the server's count of the file makes no sense")
            }
            if (offset < 0 || offset > total) distrust()
            fun reached(now: Long) { if (now > (uploadReached[msg.id] ?: 0L)) { uploadReached[msg.id] = now; progressed = true } }
            reached(offset)
            showProgress(key, offset, total)
            var stalled = 0
            while (offset < total) {
                if (!stillWanted()) { abandonUpload(msg.id, uploadId); return false }
                val length = minOf(pieceBytes.toLong(), total - offset).toInt()
                val next = try {
                    api.uploadPiece(uploadId, entry.sealed, offset, length).received
                } catch (e: ApiCallException) {
                    // The server's copy ends somewhere else (a piece arrived whose answer never did): ask, and go on from there.
                    if (e.status == 409) api.uploadState(uploadId).received else throw e
                }
                if (next < 0 || next > total) distrust()
                // A server that takes pieces without getting anywhere is not sent the same piece for ever.
                if (next <= offset && ++stalled >= STALLED_PIECES) throw IOException("the upload does not get any further")
                if (next > offset) stalled = 0
                offset = next
                reached(offset)
                showProgress(key, offset, total)
            }
            val mediaId = api.finishUpload(uploadId)
            uploadReached.remove(msg.id)
            val kept = changeAttachment(peer, true, msg.id) {
                it.copy(size = size, mediaId = mediaId, key = entry.key.b64(), digest = entry.digest.b64(), transfer = TransferState.DONE, failure = null)
            }
            journal.drop(msg.id)
            uploadTries.remove(msg.id)
            if (!kept) {
                // Deleted in the last moment: nobody will ever ask for the file.
                try { api.deleteMedia(mediaId) } catch (e: IOException) { } catch (e: ApiCallException) { }
            }
            return kept
        } catch (e: ApiCallException) {
            if (!stillWanted()) { abandonUpload(msg.id, uploadId); return false }
            if (e.status == 413) { abandonUpload(msg.id, uploadId); return giveUp(if (e.code == TransferFailure.QUOTA) TransferFailure.QUOTA else TransferFailure.TOO_LARGE) }
            if (e.status == 404) journal.setUploadId(msg.id, null)   // the server no longer knows the upload: begin it again next time
            return tryLater(progressed)
        } catch (e: IOException) {
            if (!stillWanted()) { abandonUpload(msg.id, uploadId); return false }
            return tryLater(progressed)
        } finally {
            clearProgress(key)
        }
    }

    /** After a (re)connect: fetch what should have loaded by itself, and un-stick what a killed app left "loading". */
    private suspend fun resumeDownloads() {
        for (m in store.incompleteDownloads()) {
            val att = m.attachment ?: continue
            if ("down:${m.peerUserId}/${m.id}" in transfers) continue
            if (autoDownload(att)) startDownload(m.peerUserId, m.id, waitsItsTurn = true)
            else if (att.transfer == TransferState.IN_PROGRESS) changeAttachment(m.peerUserId, false, m.id) { it.copy(transfer = TransferState.NONE) }
        }
    }

    /** Files that load by themselves take turns, so that a pile of them waiting does not all come down at once. */
    private val byItself = kotlinx.coroutines.sync.Semaphore(DOWNLOADS_BY_THEMSELVES)

    /** [waitsItsTurn]: the file loads by itself; one that was tapped starts at once. */
    private fun startDownload(peerUserId: String, messageId: String, waitsItsTurn: Boolean = false) {
        scope.launch(dispatcher) {
            guarded("download") { if (waitsItsTurn) byItself.withPermit { fetch(peerUserId, messageId) } else fetch(peerUserId, messageId) }
        }
    }

    private suspend fun fetch(peerUserId: String, messageId: String) {
        val tag = "down:$peerUserId/$messageId"
        if (!transfers.add(tag)) return
        try {
            val message = store.message(peerUserId, false, messageId) ?: return
            val att = message.attachment ?: return
            if (att.transfer == TransferState.DONE && att.localPath?.let { File(it).isFile } == true) return
            val wire = att.toWire() ?: return
            suspend fun end(state: TransferState, reason: String? = null) =
                changeAttachment(peerUserId, false, messageId) { it.copy(transfer = state, failure = reason) }
            tempDir.mkdirs(); mediaDir.mkdirs(); transferDir.mkdirs()
            // What arrived of the encrypted file stays until all of it is here, so that a second try fetches the rest only.
            val sealed = File(transferDir, "down-" + UUID.nameUUIDFromBytes(wire.mediaId.toByteArray()))
            val opened = File(tempDir, "open-${UUID.randomUUID()}")
            val encryptedSize = AttachmentCipher.encryptedSize(wire.size)
            // Room for the rest of the encrypted file and for the opened one next to it.
            if (freeSpace(transferDir) < (encryptedSize - sealed.length()).coerceAtLeast(0) + wire.size) { end(TransferState.NONE, TransferFailure.NO_SPACE); return }
            changeAttachment(peerUserId, false, messageId) { it.copy(transfer = TransferState.IN_PROGRESS, failure = null) }
            val progressKey = transferKey(false, messageId)
            var complete = false
            try {
                var again = false
                while (true) {
                    val resumed = sealed.length() > 0
                    try {
                        api.downloadMedia(wire.mediaId, sealed, encryptedSize) { got -> showProgress(progressKey, got, encryptedSize) }
                        complete = true
                        opened.outputStream().use { out -> AttachmentCipher.decrypt(wire.key.unb64(), wire.digest.unb64(), wire.size, sealed, out) }
                        break
                    } catch (e: Exception) {
                        // What was kept from an earlier try may have been damaged on this phone while the server's file
                        // is good: before the file is called unusable it is fetched once from the beginning.
                        if (!resumed || again || !(e is AttachmentInvalidException || e is MediaRejectedException)) throw e
                        again = true; complete = false
                        sealed.delete(); opened.delete()
                        clearProgress(progressKey)
                    }
                }
                // The name on disk is ours alone: nothing the sender wrote ever becomes part of a path.
                val kept = File(mediaDir, UUID.randomUUID().toString() + extensionFor(wire.mime))
                if (!opened.renameTo(kept)) { opened.copyTo(kept, overwrite = true) }
                // Deleted while it was on its way: nothing points to the file, so it must not stay.
                if (!changeAttachment(peerUserId, false, messageId) { it.copy(localPath = kept.absolutePath, transfer = TransferState.DONE, failure = null) }) kept.delete()
            } catch (e: AttachmentInvalidException) {
                complete = true; end(TransferState.FAILED, TransferFailure.INVALID); return
            } catch (e: MediaRejectedException) {
                complete = true; end(TransferState.FAILED, TransferFailure.INVALID); return
            } catch (e: IllegalArgumentException) {
                complete = true; end(TransferState.FAILED, TransferFailure.INVALID); return   // key or digest was not base64 after all
            } catch (e: ApiCallException) {
                if (e.status == 404) { complete = true; end(TransferState.FAILED, TransferFailure.EXPIRED) } else end(TransferState.NONE)
                return
            } catch (e: IOException) {
                end(TransferState.NONE); return   // offline or out of space: a tap or the next connect tries again
            } finally {
                // Kept only when the connection broke off: then what is here is the beginning of the right file.
                if (complete) sealed.delete()
                opened.delete()
                clearProgress(progressKey)
            }
            // (A file from before this person came was never kept for them: saying "I have it" could take it away from
            // someone it was sent to who has not fetched it yet.)
            if (deleteAfterDownload && message.sharedBy == null) {
                // The file is safe on this phone, so the server need not keep it. If this fails the server's own clean-up does it later.
                try { api.deleteMedia(wire.mediaId) } catch (e: IOException) { } catch (e: ApiCallException) { }
            }
        } finally {
            transfers.remove(tag)
        }
    }

    /** Caller holds [sendLock]. Starts a session first if there is none. */
    private suspend fun sendEncrypted(peerUserId: String, content: Content, clientMsgId: String): Boolean {
        val peer = PeerAddress(peerUserId, PRIMARY_DEVICE)
        if (!crypto.hasSession(peer)) startSession(peer)
        val (type, ciphertext) = crypto.encrypt(peer, content)
        return connection.send(ClientFrame.Send(clientMsgId, peerUserId, PRIMARY_DEVICE, type, ciphertext))
    }

    private suspend fun startSession(peer: PeerAddress) {
        val bundle = api.bundle(peer.userId, peer.deviceId)
        if (crypto.startSession(bundle)) securityCodeChanged(peer.userId)
    }

    private suspend fun flushReceipts() = sendLock.withLock {
        if (connection.state.value != ConnState.CONNECTED) return@withLock
        val now = monotonicMs()
        receiptsInFlight.entries.removeIf { now - it.value.at >= inFlightTimeoutMs }
        for (r in store.pendingReceipts()) {
            if (receiptsInFlight.values.any { it.id == r.id }) continue
            val clientMsgId = "r:${UUID.randomUUID()}"
            receiptsInFlight[clientMsgId] = InFlight(r.id, now)
            var sent = false
            try {
                sent = sendEncrypted(r.peerUserId, Content.Receipt(r.kind, r.messageIds, clock()), clientMsgId)
            } catch (e: ApiCallException) {
                if (e.status == 404) store.clearReceipt(r.id)
            } catch (e: IOException) {
                // tried again by the retry loop
            } finally {
                if (!sent) receiptsInFlight.remove(clientMsgId)
            }
        }
    }

    private suspend fun topUpPreKeys() {
        try {
            if (api.preKeyCount().oneTime < PREKEY_LOW_WATER) {
                api.replenish(KeyMaterial.generateReplenishment(signalStore, preKeyIds(PREKEY_BATCH), PREKEY_BATCH))
            }
        } catch (e: IOException) {
            // next connect tries again
        } catch (e: ApiCallException) {
            // next connect tries again
        }
    }

    private suspend fun fail(messageId: String) {
        if (store.setOutgoingStatus(messageId, MsgStatus.FAILED)) _events.emit(EngineEvent.StatusChanged(messageId, MsgStatus.FAILED))
    }

    // ---- incoming ----

    private suspend fun handle(frame: ServerFrame) {
        // Every new connection first delivers what waited on the server, then says so (QueueEmpty).
        val conn = connection.generation
        if (conn != seenConnection) { seenConnection = conn; backlog = true }
        when (frame) {
            is ServerFrame.Deliver -> {
                onDeliver(frame)
                connection.send(ClientFrame.Ack(frame.serverMsgId))
                flushReceipts()
            }
            is ServerFrame.SendAck -> {
                receiptsInFlight.remove(frame.clientMsgId)?.let { store.clearReceipt(it.id); return }
                val f = inFlight.remove(frame.clientMsgId) ?: return
                if (f.to != null) { if (store.setDelivery(f.id, f.to, MsgStatus.SENT)) settle(f.id) }
                else if (store.setOutgoingStatus(f.id, MsgStatus.SENT)) _events.emit(EngineEvent.StatusChanged(f.id, MsgStatus.SENT))
            }
            is ServerFrame.SendFailed -> {
                receiptsInFlight.remove(frame.clientMsgId)?.let { store.clearReceipt(it.id); return }
                val f = inFlight.remove(frame.clientMsgId) ?: return
                if (f.to != null) deliveryFailed(f.id, f.to) else fail(f.id)
            }
            is ServerFrame.Typing -> if (!shutOut(frame.fromUserId)) onTyping(frame.fromUserId, frame.typing)
            is ServerFrame.Presence -> presence.onFrame(frame)
            ServerFrame.MembersChanged -> _events.emit(EngineEvent.MembersChanged)
            ServerFrame.QueueEmpty -> {
                backlog = false; calls?.onBacklogDone()
                while (true) { val (who, ask) = heldAsks.removeFirstOrNull() ?: break; guarded("join") { onJoinAsk(who, ask) } }
            }
        }
    }

    private suspend fun onDeliver(d: ServerFrame.Deliver) {
        val peerId = d.fromUserId
        // Someone who is blocked: what they send to this phone's owner alone is read (the keys must stay in step)
        // and then dropped, without a trace and without an answer. Groups go on as before.
        val shut = shutOut(peerId)
        when (val r = crypto.decrypt(PeerAddress(peerId, d.fromDeviceId), d.type, d.ciphertext)) {
            is Decrypted.Ok -> {
                if (r.identityChanged && !shut) securityCodeChanged(peerId)
                when (val c = r.content) {
                    is Content.Text -> if (c.groupId != null) onGroupText(peerId, c, d.serverTimestamp) else if (!shut) onText(peerId, peerId, c, d.serverTimestamp)
                    is Content.Receipt -> onReceipt(peerId, c)
                    is Content.Change ->
                        // An emoji or a raised hand in a call is no change to a message: it goes to the call, and is not kept.
                        if (c.kind == Content.Change.CALL_REACTION || c.kind == Content.Change.CALL_HAND) {
                            if (!shut || c.groupId?.let { groups.group(it)?.has(self.userId) } == true) calls?.onExtra(peerId, c)
                        } else if (c.groupId != null || !shut) onChange(peerId, c, d.serverTimestamp)
                    is Content.Resync -> onResync(peerId)
                    is Content.GroupUpdate -> onGroupUpdate(peerId, c, d.serverTimestamp)
                    is Content.Call -> if (!shut) calls?.onSignal(peerId, c, d.serverTimestamp, backlog)
                    is Content.GroupCall -> if (!shut || groups.group(c.groupId)?.has(self.userId) == true) calls?.onGroupSignal(peerId, c, d.serverTimestamp, backlog)
                }
            }
            is Decrypted.Failed -> {
                if (r.identityChanged && !shut) securityCodeChanged(peerId)
                if (r.reason == "duplicate") return   // a redelivery of something already handled
                if (shut) { if (r.reason != "unsupported_content") requestResync(peerId); return }   // no line in the chat; the keys are still put right, for the groups
                if (r.reason == "unsupported_content") {
                    // A newer app sent something this one cannot show. The keys are fine, so nothing is renewed; and
                    // one line a day per person says it, however many such messages come.
                    val line = ChatMessage("unsupported-$peerId-${d.serverTimestamp / 86_400_000}", peerId, false, "", d.serverTimestamp, d.serverTimestamp,
                        MsgStatus.RECEIVED_READ, MsgKind.UNSUPPORTED)
                    if (store.insert(line)) _events.emit(EngineEvent.MessageReceived(line))
                    return
                }
                val placeholder = ChatMessage("undecryptable-${d.serverMsgId}", peerId, false, "", d.serverTimestamp, d.serverTimestamp,
                    MsgStatus.RECEIVED_READ, MsgKind.UNDECRYPTABLE)
                if (store.insert(placeholder)) _events.emit(EngineEvent.MessageReceived(placeholder))
                requestResync(peerId)
            }
        }
    }

    private suspend fun onGroupText(senderId: String, c: Content.Text, serverTimestamp: Long) {
        val groupId = c.groupId?.takeIf { GROUP_ID.matches(it) } ?: return
        val chatId = app.familychat.protocol.groupChatId(groupId)
        val group = groups.group(groupId)
        // Someone who is blocked is heard in a group both are in, and nowhere else: not in one they try to open with
        // this phone's owner (see onGroupUpdate), and they get no answer either.
        if (shutOut(senderId) && group?.has(self.userId) != true) return
        // Only members write in a group, and only to members. A group this phone has not heard of yet may be one it
        // is just being added to: its messages are kept, unannounced, until the group arrives (see onGroupUpdate).
        // This phone is out of that group (it may even have deleted it): whoever writes to it there is told.
        if (group != null && !group.has(self.userId)) { sayNotInGroup(senderId, group); return }
        if (group != null && !group.has(senderId)) {
            // Not a member as far as this phone knows. Either this phone is behind — the news that they were added is
            // still on its way, and the message is shown when it comes — or theirs is: then an admin's phone says so.
            if (early.size >= EARLY_KEPT) early.removeFirst()
            early.addLast(Early(groupId, senderId, c, serverTimestamp, monotonicMs()))
            sayNotAMember(senderId, group)
            return
        }
        // Only the admins write here, and this is not one of them: taken note of, and not shown.
        if (group != null && !group.maySend(senderId)) { store.enqueueReceipt(senderId, ReceiptKind.DELIVERED, listOf(c.id)); return }
        onText(chatId, senderId, c, serverTimestamp, announce = group != null)
    }

    private suspend fun onGroupUpdate(senderId: String, raw: Content.GroupUpdate, serverTimestamp: Long) {
        val u = raw.sanitized() ?: return
        val me = self.userId
        val current = groups.group(u.groupId)
        // Someone who is blocked cannot bring this phone's owner into a group, new or one they had left. In a group
        // both are in, what they do counts as before.
        if (shutOut(senderId) && current?.has(self.userId) != true) return
        val announced = u.members.map { GroupMember(it.userId, it.admin, it.since) }
        val mine = announced.firstOrNull { it.userId == me }   // this person as the change lists them, if it does
        val fromAnnouncedAdmin = announced.any { it.userId == senderId && it.admin }
        // Whoever brings this person into a group: one of its admins, or a member where the group lets members add.
        // (A group this phone does not know cannot be checked further: it is as its bringer says.)
        val mayBring = fromAnnouncedAdmin || (u.action == GroupAction.ADDED && u.kind == null && announced.any { it.userId == senderId } &&
            u.settings?.let { it.add == app.familychat.protocol.GroupSettings.ALL && !it.approve } == true)
        val rules = u.settings ?: app.familychat.protocol.GroupSettings()
        val next = when {
            current == null ->
                // News of a group: believed only from someone who may add to it, and only if this person is in it.
                if (u.action == GroupAction.LEFT || !mayBring || mine == null) null
                else Group(u.groupId, u.name, u.description, u.photo, announced, u.revision, senderId, u.sentAt, selfSince = mine.since, settings = rules)
            u.action == GroupAction.LEFT ->
                // Anyone may leave, and leaving removes that person and nothing else, whatever the message claims.
                // It does not count as a change of the group's details: an admin's change that crossed with it
                // must still win on every phone.
                // And it counts only for the membership it was sent about: an "I am out" that arrives after the
                // person was added again must not take them out a second time.
                if (current.members.none { it.userId == senderId && u.memberSince >= it.since }) null else current.withoutMember(senderId)
            !current.has(me) ->
                // This person left or was removed. Only being added again brings them back — not a change that
                // merely still lists them because its sender had not heard of the leaving; that sender is told.
                // A repeat of the "added" from an earlier time in the group does not count either.
                if (u.action == GroupAction.ADDED && me in u.subjects && mayBring && mine != null && mine.since > current.selfSince)
                    current.copy(name = u.name, description = u.description, photo = u.photo, members = announced, revision = u.revision, lastEditor = senderId, selfSince = mine.since,
                        settings = rules)
                else { if (mine != null) sayNotInGroup(senderId, current); null }
            !current.isAdmin(senderId) ->
                // A member: what the group lets members do, and of the change only what it names.
                if (u.revision == current.revision && senderId <= current.lastEditor) null
                else current.afterMemberChange(senderId, u.action, u.kind, u.name, u.description, u.photo, announced, u.subjects, u.revision)
            else ->
                if (announced.none { it.admin }) null
                // "You are not in this group", from an admin, with the group as it stands: also believed when this
                // phone holds another change of the same revision (the one that put this person in, and lost).
                else if (mine == null && u.revision >= current.revision)
                    current.copy(name = u.name, description = u.description, photo = u.photo, members = announced, revision = u.revision, lastEditor = senderId,
                        settings = u.settings ?: current.settings)
                else if (u.revision < current.revision || (u.revision == current.revision && senderId <= current.lastEditor)) null
                else current.copy(name = u.name, description = u.description, photo = u.photo, members = announced, revision = u.revision, lastEditor = senderId,
                    selfSince = mine?.since ?: current.selfSince, settings = u.settings ?: current.settings)
        }
        // Confirm receipt either way: a repeat of a change already applied lands here too.
        store.enqueueReceipt(senderId, ReceiptKind.DELIVERED, listOf(u.id))
        if (next == null) return
        groups.save(next)
        for (r in groups.requests(next.id)) if (next.has(r.userId)) groups.dropRequest(next.id, r.userId)   // let in by another admin
        if (current == null) store.dropIncomingNotFrom(next.chatId, next.members.map { it.userId }.toSet())   // early messages from non-members
        else for (gone in current.members.map { it.userId } - next.members.map { it.userId }.toSet()) stopWaitingFor(next.chatId, gone)
        val shown = if (u.action == GroupAction.LEFT) u.copy(subjects = emptyList(), photo = null) else u.copy(photo = null)
        // An admin's phone repeating a member's change: the line is the member's, and it is written once, whichever
        // of the two messages gets here first. (Believed of an admin only: that is who sends these.)
        val repeats = u.kind == Content.GroupUpdate.CONFIRMED && u.origin != null && u.by != null && fromAnnouncedAdmin
        val note = if (repeats) ChatMessage(u.origin!!, next.chatId, false, shown.toJson(), u.sentAt, serverTimestamp, MsgStatus.RECEIVED_READ, MsgKind.GROUP_NOTE, senderUserId = u.by)
            else ChatMessage(u.id, next.chatId, false, shown.toJson(), u.sentAt, serverTimestamp, MsgStatus.RECEIVED_READ, MsgKind.GROUP_NOTE, senderUserId = senderId)
        // (Two admins' phones that let the same person in say the same thing: it is written once, on theirs too.)
        if (note.senderUserId != me && store.find(next.chatId, note.id) == null && store.insert(note)) _events.emit(EngineEvent.MessageReceived(note))
        // Brought into the group just now: for a short while, whoever did it may pass on what was said before.
        if (current?.has(me) != true && next.has(me)) broughtIn[next.id] = Brought(setOfNotNull(senderId, u.by.takeIf { repeats }), serverTimestamp, HISTORY_MESSAGES)
        _events.emit(EngineEvent.GroupChanged(next.id))
        callsOnGroupChanged(next.id)
        showEarly(next)
        // A member changed the group and this is an admin's phone: say it again as the admin. Phones that believe
        // only admins follow that, and all phones end at the same place when two members' changes crossed.
        if (current != null && current.has(me) && current.isAdmin(me) && next.isAdmin(me) && !current.isAdmin(senderId) && u.action != GroupAction.LEFT)
            publish(next, next.copy(revision = next.revision + 1, lastEditor = me), u.action, u.subjects, Content.GroupUpdate.CONFIRMED, origin = u.id, by = senderId)
    }

    /** [chatId] is the sender for a one-to-one message, or the group's chat. */
    private suspend fun onText(chatId: String, peerId: String, c: Content.Text, serverTimestamp: Long, announce: Boolean = true,
                               /** Set for a message from before, passed on by this member: its writer [peerId] did not send it here, and is told nothing. */
                               sharedBy: String? = null) {
        if (c.id.isEmpty() || c.id.length > MAX_ID_CHARS || c.body.length > MAX_BODY_CHARS) return
        // What it carries besides words, as far as it can be trusted. If nothing can, the words stand for it.
        val share = c.share?.sanitized(serverTimestamp)
        if (c.body.isEmpty() && c.attachment == null && share == null) {
            // Nothing to show, and nothing the app could pass on or answer. Confirmed, so that it is not sent again.
            if (sharedBy == null) store.enqueueReceipt(peerId, ReceiptKind.DELIVERED, listOf(c.id))
            return
        }
        // Everything about the file was written by the sender: take only what survives the checks.
        val wire = c.attachment?.sanitized()
        val attachment = wire?.let {
            MessageAttachment(it.kind, it.mime, it.fileName, it.size, it.width, it.height, it.durationMs, it.preview, it.mediaId, it.key, it.digest, round = it.round, waveform = it.waveform)
        }
        // A file that cannot be used, with no words either, leaves nothing to show but "could not be read".
        val kind = if (c.attachment != null && attachment == null && c.body.isEmpty()) MsgKind.UNDECRYPTABLE else MsgKind.TEXT
        // The words beside a share are written here, from the share itself: they then say what the card says (the
        // sender wrote both, and need not have written the same), with the times of an event on this phone's clock.
        val shown = share?.takeIf { kind == MsgKind.TEXT && attachment == null }
        val msg = ChatMessage(c.id, chatId, false, shown?.let { shareWords(it, words = placeWords()) } ?: c.body, c.sentAt, serverTimestamp,
            if (kind == MsgKind.TEXT && sharedBy == null) MsgStatus.RECEIVED else MsgStatus.RECEIVED_READ, kind, attachment,
            senderUserId = peerId.takeIf { chatId != peerId }, sharedBy = sharedBy,
            mentions = if (kind == MsgKind.TEXT) meant(chatId, c.mentions) else emptyList(),
            replyTo = c.replyTo?.sanitized()?.takeIf { kind == MsgKind.TEXT }?.let { checkedQuote(chatId, peerId, it) }, forwarded = c.forwarded,
            preview = c.preview?.sanitized()?.takeIf { kind == MsgKind.TEXT && share == null },
            share = shown).let { it.copy(preview = it.shownPreview()) }   // only for an address that is in the words
        if (store.insert(msg)) {
            if (announce) _events.emit(EngineEvent.MessageReceived(msg))
            applyKept(c.id)
            if (attachment != null && autoDownload(attachment)) startDownload(chatId, c.id, waitsItsTurn = true)   // never in the way of the next message
        }
        if (sharedBy != null) return
        // Confirm delivery even for a duplicate: the first confirmation may be what got lost.
        store.enqueueReceipt(peerId, ReceiptKind.DELIVERED, listOf(c.id))
        if (chatId == peerId) onTyping(peerId, false)
    }

    /**
     * What a reply says it answers, as far as this phone can vouch for it. The sender wrote the quote: if the
     * message is here, its writer and words are taken from it instead; if it is not, the quote stands only for
     * someone who is in this chat.
     */
    private suspend fun checkedQuote(chatId: String, peerId: String, q: Quote): Quote? {
        if (q.story) {
            // A status is answered to its writer, between the two of them. While it is still here, what it said is
            // taken from it; once it is gone, its writer still knows what they wrote.
            if (groupIdOf(chatId) != null || q.sender != self.userId) return null
            return storyStore.story(q.id)?.takeIf { it.mine }?.quote() ?: q
        }
        val known = store.find(chatId, q.id)?.takeIf { it.kind == MsgKind.TEXT }
        if (known != null) return known.quote(self.userId)
        val inChat = groupIdOf(chatId)?.let { groups.group(it)?.has(q.sender) == true } ?: (q.sender == peerId || q.sender == self.userId)
        return q.takeIf { inChat }
    }

    private suspend fun onReceipt(peerId: String, c: Content.Receipt) {
        val status = if (c.kind == ReceiptKind.READ) MsgStatus.READ else MsgStatus.DELIVERED
        for (id in c.messageIds.take(500)) {
            val m = store.outgoing(id) ?: continue
            if (isGroupChat(m.peerUserId)) {
                // Counts only from a member the message went to: there is no delivery for anyone else.
                if (store.setDelivery(id, peerId, status)) settle(id)
                continue
            }
            if (m.peerUserId != peerId) continue   // a receipt only counts from the person the message went to
            if (store.setOutgoingStatus(id, status)) _events.emit(EngineEvent.StatusChanged(id, status))
            arrived(id)
        }
    }

    /**
     * Someone reacted to a message, pinned it, or says that a message was edited or deleted. Anyone in the chat may
     * react and pin; only its writer may change or delete a message, and only for as long as the app lets them.
     */
    private suspend fun onChange(senderId: String, raw: Content.Change, serverTimestamp: Long, kept: Boolean = false) {
        // Confirm receipt whatever comes of it: the sender's phone then stops repeating it. (A position is never
        // repeated, and there may be thousands of them: no answer to those.)
        val position = raw.kind == Content.Change.MOVED && raw.value.isNotEmpty()
        if (!kept && !position && raw.id.isNotEmpty() && raw.id.length <= MAX_ID_CHARS) store.enqueueReceipt(senderId, ReceiptKind.DELIVERED, listOf(raw.id))
        val c = raw.sanitized() ?: return
        if (c.kind in app.familychat.core.story.Stories.KINDS) { stories.onChange(senderId, c, serverTimestamp); return }
        if (c.kind == Content.Change.JOIN) { onJoinAsk(senderId, c); return }
        if (c.kind == Content.Change.JOIN_REFUSED) { if (asked.remove(c.messageId)) _events.emit(EngineEvent.JoinRefused(c.messageId)); return }
        val groupId = c.groupId
        val chatId = if (groupId == null) senderId else {
            val g = groups.group(groupId) ?: run { if (!kept && !position) keepForLater(senderId, raw, serverTimestamp); return }
            if (!g.has(self.userId) || !g.has(senderId)) return
            g.chatId
        }
        if (c.kind == Content.Change.HISTORY) { onHistory(chatId, senderId, c, serverTimestamp); return }
        // The message it is about may still be on its way: another phone's answer can overtake it, and it has been
        // confirmed, so it will not be sent again. It is kept and counted when the message comes.
        val m = store.find(chatId, c.messageId) ?: run { if (!kept && !position) keepForLater(senderId, raw, serverTimestamp); return }
        if (m.kind != MsgKind.TEXT || m.deleted) return
        val byWriter = m.author(self.userId) == senderId
        // The time in the change was written by the sender's phone. What the server saw cannot be made up: a change
        // may reach it late (it may have waited for a connection), but not later than [lateArrivalMs].
        val arrivedAfter = serverTimestamp - (m.serverTimestamp ?: m.sentAt)
        var dropped: String? = null
        when (c.kind) {
            Content.Change.REACT ->
                store.update(chatId, m.outgoing, m.id) { it.copy(reactions = if (c.value.isEmpty()) it.reactions - senderId else it.reactions + (senderId to c.value)) }
            Content.Change.EDIT -> {
                if (!byWriter || c.value.length > MAX_BODY_CHARS || (c.value.isEmpty() && m.attachment == null) || m.share != null) return
                if (c.sentAt - m.sentAt > editWindowMs + CLOCK_SLACK_MS || c.sentAt <= (m.editedAt ?: Long.MIN_VALUE)) return
                if (arrivedAfter > editWindowMs + lateArrivalMs) return
                store.update(chatId, m.outgoing, m.id) { it.copy(body = c.value, editedAt = c.sentAt) }
            }
            Content.Change.DELETE -> {
                // Its writer, or an admin of the group it stands in (then it says who).
                val byAdmin = !byWriter && groupId != null && groups.group(groupId)?.isAdmin(senderId) == true
                if (!(byWriter || byAdmin) || c.sentAt - m.sentAt > deleteWindowMs + CLOCK_SLACK_MS || arrivedAfter > deleteWindowMs + lateArrivalMs) return
                dropped = m.attachment?.localPath
                store.update(chatId, m.outgoing, m.id) { it.asDeleted(by = senderId.takeIf { byAdmin }) }
            }
            Content.Change.PIN -> {
                // The time was written by the sender's phone. One from the future would outrank every later decision.
                if (c.sentAt > serverTimestamp + CLOCK_SLACK_MS) return
                setPin(chatId, m, c.pinUntil(), c.sentAt, senderId, serverTimestamp)
                return   // it has said what changed
            }
            Content.Change.VOTE -> {
                val poll = m.share?.poll ?: return
                val picked = c.votes()
                if (picked.any { it !in poll.options.indices } || (!poll.multiple && picked.size > 1)) return
                store.update(chatId, m.outgoing, m.id) { it.copy(answers = if (picked.isEmpty()) it.answers - senderId else it.answers + (senderId to Content.Change.vote(picked))) }
            }
            Content.Change.RSVP -> {
                val event = m.share?.event ?: return
                if (event.cancelled) return
                store.update(chatId, m.outgoing, m.id) { it.copy(answers = if (c.value.isEmpty()) it.answers - senderId else it.answers + (senderId to c.value)) }
            }
            Content.Change.CANCEL -> {
                val event = m.share?.event ?: return
                if (!byWriter || event.cancelled) return
                store.update(chatId, m.outgoing, m.id) { it.copy(share = Share(event = event.copy(cancelled = true))) }
            }
            Content.Change.PLAYED -> {
                // Only about one's own voice messages and video notes, and only news once.
                if (!m.outgoing || m.attachment?.playable != true || m.played(senderId)) return
                store.update(chatId, true, m.id) { it.copy(answers = it.answers + (senderId to playedMark(c.sentAt))) }
            }
            Content.Change.MOVED -> {
                val place = m.share?.location ?: return
                val until = place.liveUntil ?: return
                // Both times are the server's: once the sharing is over, or was stopped, the place stays where it is.
                if (!byWriter || serverTimestamp >= until) return
                val p = c.position()
                val now = if (p == null) place.copy(liveUntil = serverTimestamp) else place.copy(lat = p.lat, lon = p.lon, accuracy = p.accuracy, at = serverTimestamp)
                store.update(chatId, m.outgoing, m.id) { it.copy(share = Share(location = now)) }
            }
            else -> return
        }
        _events.emit(EngineEvent.MessageChanged(chatId, m.id, dropped))
    }

    /**
     * The other side could not read us and has opened a fresh session: send again whatever they have not confirmed.
     * At most once a minute per person, like asking: otherwise one member could make this phone upload without end.
     */
    private suspend fun onResync(peerId: String) {
        val now = monotonicMs()
        val last = lastResyncServed[peerId]
        if (last != null && now - last < RESYNC_MIN_INTERVAL_MS) return
        lastResyncServed[peerId] = now
        for (m in store.sentUnconfirmed(peerId)) transmit(m, "${m.id}~${UUID.randomUUID().toString().take(8)}")
        if (connection.state.value == ConnState.CONNECTED) {
            for (m in store.sentUnconfirmedTo(peerId)) transmitNow(m, "${copyId(m.id, peerId)}~${UUID.randomUUID().toString().take(8)}", peerId)
        }
    }

    /** We could not decrypt: open a fresh session and ask the sender to send again. At most once a minute per person. */
    private suspend fun requestResync(peerId: String) {
        val now = clock()
        val last = lastResync[peerId]
        if (last != null && now - last < RESYNC_MIN_INTERVAL_MS) return
        lastResync[peerId] = now
        sendLock.withLock {
            try {
                startSession(PeerAddress(peerId, PRIMARY_DEVICE))
                sendEncrypted(peerId, Content.Resync(now), "y:${UUID.randomUUID()}")
            } catch (e: IOException) {
                lastResync.remove(peerId)
            } catch (e: ApiCallException) {
                // the sender is gone; nothing to resync with
            }
        }
    }

    private suspend fun securityCodeChanged(peerId: String) {
        val now = clock()
        val notice = ChatMessage("notice-${UUID.randomUUID()}", peerId, false, "", now, now, MsgStatus.RECEIVED_READ, MsgKind.SECURITY_CODE_CHANGED)
        if (store.insert(notice)) _events.emit(EngineEvent.MessageReceived(notice))
    }

    private suspend fun onTyping(peerId: String, typing: Boolean) {
        typingTimers.remove(peerId)?.cancel()
        _events.emit(EngineEvent.TypingChanged(peerId, typing))
        if (typing) {
            typingTimers[peerId] = scope.launch {
                delay(typingTimeoutMs)
                typingTimers.remove(peerId)
                _events.emit(EngineEvent.TypingChanged(peerId, false))
            }
        }
    }

    /** One bad frame or a hiccup must never take the pipeline down. */
    private suspend fun guarded(what: String, block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // java.util.logging exists on both the JVM and Android (System.getLogger does not exist on Android).
            java.util.logging.Logger.getLogger("familychat").log(java.util.logging.Level.WARNING, "engine: $what failed", e)
        }
    }
}

/** File endings for the types the app itself opens; anything else is kept without one. */
internal fun extensionFor(mime: String): String = when (mime) {
    "image/jpeg" -> ".jpg"
    "image/png" -> ".png"
    "image/webp" -> ".webp"
    "image/gif" -> ".gif"
    "video/mp4" -> ".mp4"
    "video/webm" -> ".webm"
    "video/3gpp" -> ".3gp"
    "audio/mp4", "audio/m4a", "audio/x-m4a" -> ".m4a"
    "audio/aac" -> ".aac"
    "audio/ogg" -> ".ogg"
    "audio/mpeg" -> ".mp3"
    "application/pdf" -> ".pdf"
    else -> ""
}
