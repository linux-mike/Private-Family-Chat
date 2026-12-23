package app.familychat.e2e

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.buffer
import app.familychat.core.crypto.CryptoEngine
import app.familychat.core.crypto.InMemorySignalStore
import app.familychat.core.crypto.KeyMaterial
import app.familychat.core.crypto.PeerAddress
import app.familychat.core.msg.EngineEvent
import app.familychat.core.msg.InMemoryMessageStore
import app.familychat.core.msg.MessageEngine
import app.familychat.core.msg.registerAccount
import app.familychat.core.net.ChatConnection
import app.familychat.core.net.ServerApi
import app.familychat.protocol.InviteKind
import app.familychat.protocol.RegisterResponse
import app.familychat.server.Config
import app.familychat.server.Db
import app.familychat.server.Deps
import app.familychat.server.Migrations
import app.familychat.server.familyChat
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.testcontainers.containers.PostgreSQLContainer
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/** One Postgres for the whole test JVM: a container, or with FC_TEST_DB=embedded an ordinary process (no Docker needed). */
object Pg {
    val jdbcUrl: String; val username: String; val password: String
    init {
        if (System.getenv("FC_TEST_DB") == "embedded") {
            val pg = io.zonky.test.db.postgres.embedded.EmbeddedPostgres.builder().start()
            jdbcUrl = pg.getJdbcUrl("postgres", "postgres"); username = "postgres"; password = "postgres"
        } else {
            val c = PostgreSQLContainer("postgres:17-alpine").apply { start() }
            jdbcUrl = c.jdbcUrl; username = c.username; password = c.password
        }
    }
}

fun tempDir(name: String): java.io.File = java.nio.file.Files.createTempDirectory("fc-$name").toFile()

class TestServer(mediaQuotaBytes: Long = 50_000_000) : AutoCloseable {
    val config = Config(dbUrl = Pg.jdbcUrl, dbUser = Pg.username, dbPassword = Pg.password,
        mediaDir = tempDir("server-media").path, mediaQuotaBytes = mediaQuotaBytes)
    /** Makes every upload fail with a server error (its folder becomes unusable), until [repairMedia]. */
    fun breakMedia() { java.io.File(config.mediaDir).deleteRecursively(); java.io.File(config.mediaDir).writeText("not a folder") }
    fun repairMedia() { java.io.File(config.mediaDir).delete(); java.io.File(config.mediaDir).mkdirs() }
    /** The encrypted files the server holds right now. */
    fun storedMedia(): List<java.io.File> = java.io.File(config.mediaDir).walkTopDown().filter { it.isFile }.toList()
    val db = Db(config).also { d ->
        d.tx { c -> c.createStatement().use { it.execute("DROP SCHEMA public CASCADE; CREATE SCHEMA public;") } }
        Migrations.run(d)
    }
    val deps = Deps(db, config, registerLimitPerHour = 100_000)
    private val engine = embeddedServer(Netty, port = 0, host = "127.0.0.1") { familyChat(deps) }.start(wait = false)
    val url: String = runBlocking { "http://127.0.0.1:${engine.engine.resolvedConnectors().first().port}" }

    private val clients = CopyOnWriteArrayList<TestClient>()

    suspend fun client(name: String, kind: InviteKind = InviteKind.MEMBER, typingTimeoutMs: Long = 6000,
                       retryIntervalMs: Long = 30_000, inFlightTimeoutMs: Long = 20_000,
                       maxAttachmentBytes: Long = app.familychat.protocol.MAX_ATTACHMENT_BYTES, deleteAfterDownload: Boolean = true,
                       uploadAttempts: Int = 4, uploadBackoffMs: (Int) -> Long = { 30_000L shl (it - 1) },
                       pieceBytes: Int = app.familychat.protocol.UPLOAD_PIECE_BYTES, freeSpace: (java.io.File) -> Long = { it.usableSpace }): TestClient {
        val code = deps.invites.create(kind, null).code
        return TestClient.register(url, code, name, typingTimeoutMs, retryIntervalMs, inFlightTimeoutMs, maxAttachmentBytes, deleteAfterDownload, uploadAttempts, uploadBackoffMs, pieceBytes, freeSpace)
            .also { clients += it; it.start() }
    }

    override fun close() {
        clients.forEach { it.close() }
        engine.stop(100, 500)
        db.close()
    }
}

/** The in-memory store, noting which threads touch it. */
class RecordingStore(private val inner: InMemoryMessageStore = InMemoryMessageStore()) : app.familychat.core.msg.MessageStore {
    val threads: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    private fun note() { threads += Thread.currentThread().name }
    suspend fun chat(peerUserId: String) = inner.chat(peerUserId)
    override suspend fun pinned(peerUserId: String) = inner.pinned(peerUserId)
    suspend fun everything(peerUserId: String) = inner.everything(peerUserId)
    override suspend fun update(peerUserId: String, outgoing: Boolean, id: String, change: (app.familychat.core.msg.ChatMessage) -> app.familychat.core.msg.ChatMessage): Boolean { note(); return inner.update(peerUserId, outgoing, id, change) }
    override suspend fun delete(peerUserId: String, outgoing: Boolean, id: String): Boolean { note(); return inner.delete(peerUserId, outgoing, id) }
    override suspend fun insert(m: app.familychat.core.msg.ChatMessage): Boolean { note(); return inner.insert(m) }
    override suspend fun setBody(peerUserId: String, outgoing: Boolean, id: String, body: String): Boolean { note(); return inner.setBody(peerUserId, outgoing, id, body) }
    override suspend fun outgoing(id: String) = inner.outgoing(id).also { note() }
    override suspend fun setOutgoingStatus(id: String, status: app.familychat.core.msg.MsgStatus): Boolean { note(); return inner.setOutgoingStatus(id, status) }
    override suspend fun message(peerUserId: String, outgoing: Boolean, id: String) = inner.message(peerUserId, outgoing, id).also { note() }
    override suspend fun updateAttachment(peerUserId: String, outgoing: Boolean, id: String, change: (app.familychat.core.msg.MessageAttachment) -> app.familychat.core.msg.MessageAttachment): Boolean { note(); beforeAttachmentUpdate?.invoke(inner, id); return inner.updateAttachment(peerUserId, outgoing, id, change) }
    /** For tests: runs right before a file's state is written, e.g. to let something else happen in that very moment. */
    var beforeAttachmentUpdate: (suspend (InMemoryMessageStore, String) -> Unit)? = null
    override suspend fun incompleteDownloads() = inner.incompleteDownloads().also { note() }
    override suspend fun pendingOutgoing() = inner.pendingOutgoing().also { note() }
    override suspend fun sentUnconfirmed(peerUserId: String, limit: Int) = inner.sentUnconfirmed(peerUserId, limit).also { note() }
    override suspend fun lastWritten(peerUserId: String, since: Long, limit: Int) = inner.lastWritten(peerUserId, since, limit).also { note() }
    override suspend fun markIncomingRead(peerUserId: String): List<app.familychat.core.msg.ReadMark> { note(); return inner.markIncomingRead(peerUserId) }
    override suspend fun addDeliveries(messageId: String, userIds: List<String>) { note(); inner.addDeliveries(messageId, userIds) }
    override suspend fun deliveries(messageId: String) = inner.deliveries(messageId).also { note() }
    override suspend fun setDelivery(messageId: String, userId: String, status: app.familychat.core.msg.MsgStatus): Boolean { note(); return inner.setDelivery(messageId, userId, status) }
    override suspend fun sentUnconfirmedTo(userId: String, limit: Int) = inner.sentUnconfirmedTo(userId, limit).also { note() }
    override suspend fun dropOpenDeliveries(peerUserId: String, userId: String, except: String?): List<String> { note(); return inner.dropOpenDeliveries(peerUserId, userId, except) }
    override suspend fun dropIncomingNotFrom(peerUserId: String, senders: Set<String>) { note(); inner.dropIncomingNotFrom(peerUserId, senders) }
    override suspend fun enqueueReceipt(peerUserId: String, kind: app.familychat.protocol.ReceiptKind, messageIds: List<String>) { note(); inner.enqueueReceipt(peerUserId, kind, messageIds) }
    override suspend fun pendingReceipts() = inner.pendingReceipts().also { note() }
    override suspend fun clearReceipt(id: String) { note(); inner.clearReceipt(id) }
}

class TestClient(
    val url: String,
    val account: RegisterResponse,
    val signal: InMemorySignalStore,
    val store: RecordingStore = RecordingStore(),
    typingTimeoutMs: Long = 6000,
    retryIntervalMs: Long = 30_000,
    inFlightTimeoutMs: Long = 20_000,
    maxAttachmentBytes: Long = app.familychat.protocol.MAX_ATTACHMENT_BYTES,
    deleteAfterDownload: Boolean = true,
    uploadAttempts: Int = 4,
    uploadBackoffMs: (Int) -> Long = { 30_000L shl (it - 1) },
    private val pieceBytes: Int = app.familychat.protocol.UPLOAD_PIECE_BYTES,
    private val freeSpace: (java.io.File) -> Long = { it.usableSpace },
    val mediaDir: java.io.File = tempDir("media"),
    val tempDir: java.io.File = tempDir("tmp"),
    /** What must outlast a restart: files on their way up or down. */
    val transferDir: java.io.File = tempDir("transfers"),
    /** Files the client would hand to the engine for sending live here. */
    val outbox: java.io.File = tempDir("outbox"),
    val stories: app.familychat.core.story.InMemoryStoryStore = app.familychat.core.story.InMemoryStoryStore(),
    val storyDir: java.io.File = tempDir("stories"),
) : AutoCloseable {
    /** How far this phone's clock runs ahead of the real one, in milliseconds: for what takes a day. */
    @Volatile var ahead = 0L
    private val settings = listOf(typingTimeoutMs, retryIntervalMs, inFlightTimeoutMs)
    private val limits = maxAttachmentBytes to deleteAfterDownload
    private val tries = uploadAttempts to uploadBackoffMs
    val userId get() = account.userId
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    /** Every request of this phone to the server, as "METHOD /path", with " @offset" for a piece and " from N" for the rest of a file. */
    val requests = CopyOnWriteArrayList<String>()
    /** Runs before each request; throwing an IOException is a connection that drops. */
    @Volatile var beforeRequest: (String) -> Unit = {}
    /** If it answers, the request never reaches the server: a server gone wrong, or a hostile one. Gets "METHOD /path". */
    @Volatile var fakeAnswer: (String) -> Pair<Int, String>? = { null }
    /** If set, the next download breaks off after this many bytes. Once. */
    @Volatile var cutNextDownloadAfter: Long? = null
    private val http = ServerApi.defaultHttpClient.newBuilder().addInterceptor { chain ->
        val r = chain.request()
        val line = r.method + " " + r.url.encodedPath + (r.header("X-Fc-Offset")?.let { " @$it" } ?: "") +
            (r.header("Range")?.let { " from " + it.removePrefix("bytes=").removeSuffix("-") } ?: "")
        requests += line
        beforeRequest(line)
        fakeAnswer(r.method + " " + r.url.encodedPath)?.let { (code, json) ->
            return@addInterceptor okhttp3.Response.Builder().request(r).protocol(okhttp3.Protocol.HTTP_1_1).code(code).message("fake")
                .body(json.toResponseBody("application/json".toMediaType())).build()
        }
        val resp = chain.proceed(r)
        val cut = cutNextDownloadAfter
        if (cut != null && r.method == "GET" && r.url.encodedPath.startsWith("/v1/media/") && resp.isSuccessful) {
            cutNextDownloadAfter = null
            val body = resp.body
            val source = object : okio.ForwardingSource(body.source()) {
                var passed = 0L
                override fun read(sink: okio.Buffer, byteCount: Long): Long {
                    if (passed >= cut) throw java.io.IOException("connection lost (test)")
                    return super.read(sink, minOf(byteCount, cut - passed)).also { if (it > 0) passed += it }
                }
            }
            resp.newBuilder().body(source.buffer().asResponseBody(body.contentType(), body.contentLength())).build()
        } else resp
    }.build()
    val api = ServerApi(url, http) { account.authToken }
    val connection = ChatConnection(url, { account.authToken }, scope)
    val self = PeerAddress(account.userId, account.deviceId)
    val crypto = CryptoEngine(signal, self)
    val groups = app.familychat.core.msg.InMemoryGroupStore()
    private val nextPreKeyId = AtomicInteger(102)
    val engine = MessageEngine(self, api, connection, crypto, signal, store, scope,
        preKeyIds = { count -> nextPreKeyId.getAndAdd(count) }, typingTimeoutMs = typingTimeoutMs,
        retryIntervalMs = retryIntervalMs, inFlightTimeoutMs = inFlightTimeoutMs,
        mediaDir = mediaDir, tempDir = tempDir, maxAttachmentBytes = maxAttachmentBytes, deleteAfterDownload = deleteAfterDownload,
        uploadAttempts = uploadAttempts, uploadBackoffMs = uploadBackoffMs, groups = groups,
        transferDir = transferDir, pieceBytes = pieceBytes, freeSpace = freeSpace, storyStore = stories, storyDir = storyDir,
        clock = { System.currentTimeMillis() + ahead })
    val events = CopyOnWriteArrayList<EngineEvent>()
    val media = FakeCallMedia()
    val calls = app.familychat.core.call.CallEngine(account.userId, engine::sendCallSignal, media, engine::recordCall, scope,
        sendGroup = engine::sendGroupCall, groupMembers = { id -> groups.group(id)?.members?.map { it.userId } }, replace = engine::replaceCall,
        sendExtra = engine::sendCallExtra,
        blocked = { blockedNow },
        enterRoom = { key, callId, proof ->
            try { api.enterRoom(key, callId, proof) }
            catch (e: app.familychat.core.net.ApiCallException) { if (e.code == "room_full") throw app.familychat.core.call.RoomFull() else null }
            catch (e: java.io.IOException) { null }
        },
        leaveRoom = { key -> try { api.leaveRoom(key) } catch (e: app.familychat.core.net.ApiCallException) { } catch (e: java.io.IOException) { } })
    /** Whom this person has blocked, as the call logic is told it (see [block]). */
    @Volatile var blockedNow: Set<String> = emptySet()
    /** Blocks these people, and nobody else: for messages and for calls. */
    fun block(userIds: Set<String>) { blockedNow = userIds; engine.setBlocked(userIds) }
    /** The emoji that were sent into this phone's calls, as it saw them. */
    val reactions = CopyOnWriteArrayList<app.familychat.core.call.CallReaction>()
    /** Every state the call logic went through, in order. */
    val callStates = CopyOnWriteArrayList<app.familychat.core.call.CallState>()

    fun start() {
        scope.launch { engine.events.collect { events += it } }
        scope.launch { calls.state.collect { if (it != null) callStates += it } }
        scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { calls.reactions.collect { reactions += it } }
        engine.calls = calls
        calls.start()
        engine.start()
    }

    /** Sends [content] to [to] past the engine: what a tampered app could do. */
    suspend fun forge(to: TestClient, content: app.familychat.protocol.Content) {
        val peer = PeerAddress(to.userId, 1)
        if (!crypto.hasSession(peer)) crypto.startSession(api.bundle(to.userId, 1))
        val (type, ciphertext) = crypto.encrypt(peer, content)
        connection.send(app.familychat.protocol.ClientFrame.Send("x:${java.util.UUID.randomUUID()}", to.userId, 1, type, ciphertext))
    }

    suspend fun texts(peer: TestClient): List<String> = store.chat(peer.userId).filter { !it.outgoing && it.kind == app.familychat.core.msg.MsgKind.TEXT }.map { it.body }

    override fun close() { engine.stop(); scope.cancel() }

    /** The same phone after the app was closed and opened again: same account, same messages, same folders. */
    fun reopened(): TestClient {
        close()
        return TestClient(url, account, signal, store, settings[0], settings[1], settings[2], limits.first, limits.second, tries.first, tries.second,
            pieceBytes, freeSpace, mediaDir, tempDir, transferDir, outbox, stories, storyDir).also { it.start() }
    }

    companion object {
        suspend fun register(url: String, code: String, name: String, typingTimeoutMs: Long = 6000,
                             retryIntervalMs: Long = 30_000, inFlightTimeoutMs: Long = 20_000,
                             maxAttachmentBytes: Long = app.familychat.protocol.MAX_ATTACHMENT_BYTES, deleteAfterDownload: Boolean = true,
                             uploadAttempts: Int = 4, uploadBackoffMs: (Int) -> Long = { 30_000L shl (it - 1) },
                             pieceBytes: Int = app.familychat.protocol.UPLOAD_PIECE_BYTES, freeSpace: (java.io.File) -> Long = { it.usableSpace }): TestClient {
            val signal = InMemorySignalStore.create()
            val account = registerAccount(ServerApi(url) { null }, signal, code, name)
            return TestClient(url, account, signal, typingTimeoutMs = typingTimeoutMs, retryIntervalMs = retryIntervalMs, inFlightTimeoutMs = inFlightTimeoutMs,
                maxAttachmentBytes = maxAttachmentBytes, deleteAfterDownload = deleteAfterDownload, uploadAttempts = uploadAttempts, uploadBackoffMs = uploadBackoffMs,
                pieceBytes = pieceBytes, freeSpace = freeSpace)
        }
    }
}

/** Polls until [check] stops throwing, or fails with its last error after [timeoutMs]. */
suspend fun eventually(timeoutMs: Long = 8000, check: suspend () -> Unit) {
    val deadline = System.currentTimeMillis() + timeoutMs
    while (true) {
        try { check(); return } catch (e: AssertionError) {
            if (System.currentTimeMillis() > deadline) throw e
            delay(25)
        }
    }
}

/** Stands in for WebRTC: remembers what the call logic asked of it and reports what a test tells it to. */
class FakeCallMedia : app.familychat.core.call.CallMedia {
    private val _events = kotlinx.coroutines.flow.MutableSharedFlow<app.familychat.core.call.MediaEvent>(extraBufferCapacity = 64)
    override val events: kotlinx.coroutines.flow.SharedFlow<app.familychat.core.call.MediaEvent> = _events
    val log = CopyOnWriteArrayList<String>()
    /** Group calls: how often the microphone was opened, whom this phone offered a connection, whose offer it took, whom it dropped. */
    val locals = CopyOnWriteArrayList<String>()
    val offered = CopyOnWriteArrayList<String>()
    val accepted = CopyOnWriteArrayList<String>()
    /** For each offer accepted: whether this phone's camera was on from the start. */
    val acceptedWithCamera = java.util.concurrent.CopyOnWriteArrayList<Boolean>()
    val dropped = CopyOnWriteArrayList<String>()
    override suspend fun startLocal(callId: String, video: Boolean) { locals += callId }
    override fun closePeer(callId: String, peerUserId: String) { dropped += peerUserId }
    /** Whether a connection "comes up" by itself once both descriptions are exchanged. */
    @Volatile var connects = true
    /** How long opening the microphone and describing the call takes. */
    @Volatile var offerDelayMs = 0L
    private fun mine(who: String) = listOf(app.familychat.protocol.IceCandidateWire("0", 0, "candidate:$who"))
    override suspend fun createOffer(callId: String, peerUserId: String, video: Boolean): String {
        kotlinx.coroutines.delay(offerDelayMs)
        log += "offer"; offered += peerUserId
        _events.emit(app.familychat.core.call.MediaEvent.LocalCandidates(callId, peerUserId, mine("caller")))
        return "offer-sdp"
    }
    override suspend fun acceptOffer(callId: String, peerUserId: String, sdp: String, video: Boolean): String {
        log += "accept:$sdp"; accepted += peerUserId; acceptedWithCamera += video
        _events.emit(app.familychat.core.call.MediaEvent.LocalCandidates(callId, peerUserId, mine("callee")))
        if (connects) _events.emit(app.familychat.core.call.MediaEvent.Connected(callId, peerUserId))
        return "answer-sdp"
    }
    override suspend fun acceptAnswer(callId: String, peerUserId: String, sdp: String) {
        log += "answer:$sdp"
        if (connects) _events.emit(app.familychat.core.call.MediaEvent.Connected(callId, peerUserId))
    }
    override fun addCandidates(callId: String, peerUserId: String, candidates: List<app.familychat.protocol.IceCandidateWire>) { log += "ice:" + candidates.joinToString(",") { it.sdp } }
    override fun setCamera(callId: String, on: Boolean) { log += "camera:$on" }
    /** Whether this phone lets its screen be shown. */
    @Volatile var screenAllowed = true
    override suspend fun setScreen(callId: String, on: Boolean): Boolean { if (on && !screenAllowed) return false; log += "screen:$on"; return true }
    override fun close(callId: String) { log += "close" }
    fun fail(callId: String, peerUserId: String) = _events.tryEmit(app.familychat.core.call.MediaEvent.Failed(callId, peerUserId))
}
