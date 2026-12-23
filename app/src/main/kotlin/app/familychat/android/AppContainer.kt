package app.familychat.android

import app.familychat.core.msg.ownGroupLink
import app.familychat.core.msg.PlaceWords
import app.familychat.core.msg.GroupInvite
import app.familychat.core.text.mentionedIn
import app.familychat.core.text.mentionable
import app.familychat.core.msg.mentions
import app.familychat.android.media.VoiceNotice
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import app.familychat.core.msg.author
import app.familychat.core.msg.again
import app.familychat.core.msg.followingVoice
import app.familychat.protocol.AttachmentKind
import app.familychat.protocol.MAX_STORY_BYTES
import app.familychat.protocol.MAX_STORY_VIDEO_MS
import app.familychat.android.data.RoomStoryStore
import app.familychat.core.story.Story
import app.familychat.core.story.quote
import app.familychat.core.media.PhotoEdit
import app.familychat.core.media.SendQuality
import app.familychat.android.sync.LiveLocationService
import app.familychat.android.ui.map.TileSource
import app.familychat.core.geo.LiveShare
import app.familychat.core.geo.activeAt
import app.familychat.core.geo.liveSharesFrom
import app.familychat.core.geo.liveSharesText
import app.familychat.protocol.Position
import app.familychat.protocol.Share
import app.familychat.protocol.ContactCard
import app.familychat.core.chats.reportedMessages
import app.familychat.android.data.ContactEntity
import kotlinx.coroutines.flow.first
import app.familychat.android.data.ChatPrefsStore
import app.familychat.core.chats.notifies
import app.familychat.protocol.groupIdOf
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ProcessLifecycleOwner
import app.familychat.android.data.PresenceSetting
import app.familychat.core.presence.Seen
import app.familychat.android.media.linkThumbnail
import app.familychat.android.data.LinkPreviewSetting
import app.familychat.android.data.AutoDownloadSetting
import app.familychat.android.media.networkKind
import app.familychat.core.media.downloadsByItself
import app.familychat.core.net.PreviewFetcher
import app.familychat.protocol.LinkPreview
import app.familychat.android.data.ScheduledStore
import app.familychat.android.sync.ScheduledReceiver
import app.familychat.android.sync.CallReminderReceiver
import app.familychat.android.sync.CallReminders
import app.familychat.android.sync.plannedCalls
import app.familychat.android.sync.showCallReminder
import app.familychat.android.sync.Scheduler
import app.familychat.android.ui.theme.ChatLookSetting
import app.familychat.android.ui.theme.ThemeSetting
import app.familychat.core.msg.TransferState
import app.familychat.core.msg.OutgoingAttachment
import app.familychat.core.msg.ChatMessage
import app.familychat.protocol.Quote
import app.familychat.android.update.UpdateNotice
import app.familychat.android.update.Updater
import app.familychat.android.update.hideUpdateNotification
import app.familychat.android.update.showUpdateNotification
import app.familychat.android.call.Calls
import app.familychat.core.call.CallEngine
import app.familychat.core.call.CallOutcome
import app.familychat.core.call.CallRecord
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import app.familychat.android.media.FilePrep
import app.familychat.android.media.ImagePrep
import app.familychat.android.media.MediaFiles
import app.familychat.android.media.decodePreview
import app.familychat.android.media.MediaTooLargeException
import app.familychat.android.media.MediaUnreadableException
import app.familychat.android.media.Prepared
import app.familychat.android.media.VideoPrep
import app.familychat.android.media.VoicePlayer
import app.familychat.android.media.VoiceRecorder
import app.familychat.protocol.unb64
import java.io.File
import kotlinx.coroutines.flow.MutableSharedFlow

import android.app.Application
import android.graphics.BitmapFactory
import android.net.ConnectivityManager
import android.net.Network
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import app.familychat.android.data.AccountEntity
import app.familychat.android.data.AccountStore
import app.familychat.android.data.AppDb
import app.familychat.android.data.ContactStore
import app.familychat.android.data.RoomMessageStore
import app.familychat.android.data.RoomGroupStore
import app.familychat.core.msg.Group
import app.familychat.protocol.isGroupChat
import app.familychat.android.data.RoomSignalStore
import app.familychat.android.sync.ConnectionService
import app.familychat.android.sync.Notifier
import app.familychat.core.crypto.CryptoEngine
import app.familychat.core.crypto.PeerAddress
import app.familychat.core.crypto.SecurityCode
import app.familychat.core.msg.EngineEvent
import app.familychat.core.msg.MessageEngine
import app.familychat.core.msg.MsgKind
import app.familychat.core.msg.registerAccount
import app.familychat.core.net.ChatConnection
import app.familychat.core.net.ConnState
import app.familychat.core.net.ServerApi
import app.familychat.core.util.runIn
import app.familychat.android.ui.common.decodeAvatar
import app.familychat.protocol.Member
import app.familychat.protocol.ProfileUpdate
import app.familychat.protocol.b64
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.signal.libsignal.protocol.SignalProtocolAddress
import app.familychat.protocol.CallLink
import app.familychat.core.call.RoomFull
import app.familychat.core.net.ApiCallException

sealed interface Session {
    data object Loading : Session
    data object NoAccount : Session
    data class Active(val account: AccountEntity) : Session
    data object Removed : Session
    /** The phone holds chats saved by a newer version than this one: nothing is opened, only an update is offered. */
    data object NewerData : Session
}

/** Everything that lives as long as the app process: storage, the connection, the message engine. */
private const val LIVE_KEY = "live_shares"

class AppContainer(private val app: Application) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val session = MutableStateFlow<Session>(Session.Loading)
    val connState = MutableStateFlow(ConnState.DISCONNECTED)
    val typing = MutableStateFlow<Set<String>>(emptySet())
    /** The chat currently on screen, if any: no notification is shown for it. */
    val openChat = MutableStateFlow<String?>(null)
    val selfMember = MutableStateFlow<Member?>(null)
    val ready = CompletableDeferred<Unit>()

    lateinit var db: AppDb; private set
    lateinit var accounts: AccountStore; private set
    lateinit var contacts: ContactStore; private set
    lateinit var messages: RoomMessageStore; private set
    lateinit var groups: RoomGroupStore; private set
    lateinit var stories: RoomStoryStore; private set
    lateinit var scheduled: ScheduledStore; private set
    /** What the owner set for their chats (archived, pinned, muted, marked unread), their lists, and who is blocked. */
    lateinit var chatPrefs: ChatPrefsStore; private set
    /** Who is blocked, as the screens and the call button need it: at hand without waiting. */
    val blockedIds = MutableStateFlow<Set<String>>(emptySet())
    val notifier = Notifier(app, this)
    val api = ServerApi(BuildConfig.SERVER_URL) { if (::accounts.isInitialized) accounts.cachedToken() else null }

    private class Runtime(val engine: MessageEngine, val connection: ChatConnection, val crypto: CryptoEngine,
                          val signal: RoomSignalStore, val jobs: List<Job>, val scheduler: Scheduler, val reminders: CallReminders)
    @Volatile private var runtime: Runtime? = null
    private val lifecycleLock = Mutex()
    private val avatarCache = LruCache<String, ImageBitmap>(64)

    // ---- files

    val calls = Calls(app, this)
    val updater = Updater(java.io.File(app.cacheDir, "update"), BuildConfig.VERSION_CODE, scope,
        android.os.SystemClock::elapsedRealtime, release = { api.appRelease() }, download = { to, max, progress -> api.downloadApp(to, max, progress) })
    /** The dark or the light look. */
    val theme = ThemeSetting(app.getSharedPreferences("settings", android.content.Context.MODE_PRIVATE))
    /** Tells about a newer version when the app is not on the screen: see ConnectionService. */
    val updateNotice = UpdateNotice(app.getSharedPreferences("settings", android.content.Context.MODE_PRIVATE),
        show = { showUpdateNotification(app, it) }, hide = { hideUpdateNotification(app) })
    val files = MediaFiles(app)
    val linkPreviews = LinkPreviewSetting(app.getSharedPreferences("settings", android.content.Context.MODE_PRIVATE))
    val autoDownload = AutoDownloadSetting(app.getSharedPreferences("settings", android.content.Context.MODE_PRIVATE))
    /** How far the file transfers running right now are, 0 to 1, by direction and message ("o" or "i" + id). */
    val transferProgress = MutableStateFlow<Map<String, Float>>(emptyMap())
    val presenceSetting = PresenceSetting(app.getSharedPreferences("settings", android.content.Context.MODE_PRIVATE))
    /** What is known about the person whose chat is open: online, or when last seen. By user id. */
    val seen = MutableStateFlow<Map<String, Seen>>(emptyMap())
    /** The app is on screen (not merely running to receive messages). */
    private val appOpen = MutableStateFlow(false)
    private val openWatcher = LifecycleEventObserver { _, event ->
        if (event == Lifecycle.Event.ON_START) appOpen.value = true else if (event == Lifecycle.Event.ON_STOP) appOpen.value = false
    }

    /** Asks the server about this person for as long as their chat is open; null ends it. */
    fun watchPresence(userId: String?) { runtime?.engine?.presence?.watch(userId?.takeIf { !isGroupChat(it) }) }
    private val previewFetcher = PreviewFetcher(PreviewFetcher.overHttp(java.util.Locale.getDefault().toLanguageTag()),
        thumbnail = { bytes -> withContext(Dispatchers.Default) { linkThumbnail(bytes) } })
    private val previewsFound = LruCache<String, LinkPreview>(32)

    /**
     * The preview for a web address that is being written, fetched by this phone — or null: there is none, it could
     * not be fetched, or previews are switched off. Found ones are remembered while the app runs.
     */
    suspend fun linkPreview(url: String): LinkPreview? {
        if (!linkPreviews.on.value) return null
        previewsFound.get(url)?.let { return it }
        return previewFetcher.preview(url)?.also { previewsFound.put(url, it) }
    }
    val chatLook = ChatLookSetting(app.getSharedPreferences("settings", android.content.Context.MODE_PRIVATE), java.io.File(app.filesDir, "look"))
    val voiceRecorder = VoiceRecorder(app, files)
    val voicePlayer = VoicePlayer(app).also { p ->
        p.onStarted = { t -> markPlayed(t.chatId, t.messageId) }
        p.onFinished = { t, atEar -> playFollowing(t, atEar) }
    }

    private val voiceNotice = VoiceNotice(app)

    /** This person has listened to a received voice message or watched a video note: its writer is told. */
    fun markPlayed(chatId: String, messageId: String) {
        scope.launch { runtime?.engine?.markPlayed(chatId, messageId) }
    }

    /** Plays the voice message [m] ([path]: its file), from [from] (0 to 1) if given; a tap on the one playing pauses it. */
    fun playVoice(m: ChatMessage, path: String, from: Float? = null) {
        soundNote.value = null
        val loaded = voicePlayer.now.value
        if (loaded?.path == path) { voicePlayer.toggle(path, loaded.track, from); return }
        scope.launch(Dispatchers.Main) { voicePlayer.toggle(path, VoicePlayer.Track(m.peerUserId, m.id, voiceTitle(m)), from) }
    }

    private suspend fun voiceTitle(m: ChatMessage): String =
        if (m.outgoing) app.getString(R.string.you)
        else contacts.get(m.author(selfId.orEmpty()))?.displayName ?: app.getString(R.string.unknown_name)

    /** A voice message has played to its end: if the next message in the chat is one too, it follows by itself. */
    private fun playFollowing(t: VoicePlayer.Track, atEar: Boolean) {
        scope.launch(Dispatchers.Main) {
            val next = followingVoice(messages.messages(t.chatId).first(), t.messageId) ?: return@launch
            val path = next.attachment?.localPath ?: return@launch
            if (voicePlayer.now.value == null) voicePlayer.toggle(path, VoicePlayer.Track(next.peerUserId, next.id, voiceTitle(next)), atEar = atEar)
        }
    }
    /** Per chat: how many picked files are still being made ready (a photo shrunk, a video converted). */
    val preparing = MutableStateFlow<Map<String, Int>>(emptyMap())
    /** One-off messages for whichever screen is showing, as string resources. */
    val notices = MutableSharedFlow<Int>(extraBufferCapacity = 8)
    /** Pictures for the chat, held by how much memory they take: an eighth of what the app may use. */
    private val thumbs = object : LruCache<String, Bitmap>((java.lang.Runtime.getRuntime().maxMemory() / 8 / 1024).toInt()) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount / 1024
    }

    init {
        // A voice message that plays on while the app is not on the screen gets a notification to pause and stop it.
        scope.launch(Dispatchers.Main) {
            combine(voicePlayer.now.map { it?.copy(positionMs = 0) }.distinctUntilChanged(), appOpen) { now, open -> now to open }
                .collect { (now, open) -> voiceNotice.update(now, open) }
        }
        scope.launch(Dispatchers.IO) {
            files.clearScratch()
            try {
                // An older version put over a newer one's data must not touch it (and must not end at every start).
                db = AppDb.openIfReadable(app) ?: run { session.value = Session.NewerData; return@launch }
                accounts = AccountStore(db); contacts = ContactStore(db); messages = RoomMessageStore(db); groups = RoomGroupStore(db); stories = RoomStoryStore(db); scheduled = ScheduledStore(db); chatPrefs = ChatPrefsStore(db)
                blockedIds.value = chatPrefs.blockedNow()
                scope.launch { chatPrefs.blocked().collect { blockedIds.value = it.toSet() } }
                val account = accounts.load()
                if (account != null) activate(account) else session.value = Session.NoAccount
            } finally {
                ready.complete(Unit)
            }
        }
        scope.launch { accounts_flow() }
        app.getSystemService(ConnectivityManager::class.java)?.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { runtime?.connection?.retryNow() }
        })
    }

    private suspend fun accounts_flow() {
        ready.await()
        if (!::accounts.isInitialized) return
        accounts.flow().collect { a -> if (a != null && session.value is Session.Active) session.value = Session.Active(a) }
    }

    /**
     * Generates this phone's keys, registers with the invite and starts the connection. Runs in the app's own scope:
     * once the server has used up the invite, the account must be saved even if the screen that asked is gone.
     */
    suspend fun join(inviteCode: String, displayName: String) = runIn(scope, Dispatchers.IO) {
        val signal = RoomSignalStore.createPending(db)
        val resp = registerAccount(api, signal, inviteCode, displayName)
        val account = AccountEntity(resp.userId, resp.deviceId, resp.authToken, resp.isAdmin, displayName, "",
            registrationId = signal.localRegistrationId, identityKeyPair = signal.identityKeyPair.serialize())
        accounts.save(account)
        activate(account)
    }

    internal suspend fun activate(account: AccountEntity) = lifecycleLock.withLock {
        if (runtime != null) return@withLock
        val self = PeerAddress(account.userId, account.deviceId)
        val signal = RoomSignalStore(db)
        val crypto = CryptoEngine(signal, self)
        val connection = ChatConnection(BuildConfig.SERVER_URL, { accounts.cachedToken() }, scope)
        val engine = MessageEngine(self, api, connection, crypto, signal, messages, scope, preKeyIds = { n -> accounts.reservePreKeyIds(n) },
            mediaDir = files.received, tempDir = files.transfer, transferDir = files.resumable, groups = groups,
            storyStore = stories, storyDir = files.stories,
            autoDownload = { a ->
                downloadsByItself(a.kind, a.round, a.mime, a.size, networkKind(app), autoDownload.rules.value)
            })
        // Asked each time: the app's language can change while it runs.
        engine.placeWords = { PlaceWords(app.getString(R.string.words_location), app.getString(R.string.words_live_location)) }
        val scheduler = Scheduler(scheduled, System::currentTimeMillis, wasSent = { id -> messages.hasOutgoing(id) },
            // nothing is written to someone who is blocked, also not what was set for later before
            send = { m -> m.peerUserId !in chatPrefs.blockedNow() && sendOrRefuse { engine.sendText(m.peerUserId, m.body, id = m.id, mentions = mentionsIn(m.peerUserId, m.body)) } })
        val settings = app.getSharedPreferences("settings", android.content.Context.MODE_PRIVATE)
        val reminders = CallReminders(messages.eventCalls().map { plannedCalls(it, account.userId) }, System::currentTimeMillis,
            remindedUpTo = { settings.getLong("call_reminded_up_to", 0L) }, setRemindedUpTo = { settings.edit().putLong("call_reminded_up_to", it).apply() },
            // whoever is in that call already needs no reminder of it
            remind = { p -> if (calls.state.value?.takeIf { !it.over }?.groupId != p.link.roomId) showCallReminder(app, p) })
        engine.setBlocked(chatPrefs.blockedNow())
        engine.presence.setSharing(presenceSetting.on.value)
        val jobs = listOf(
            scope.launch { presenceSetting.on.collect { engine.presence.setSharing(it) } },
            scope.launch { appOpen.collect { engine.presence.setOpen(it) } },
            scope.launch { engine.presence.seen.collect { seen.value = it } },
            scope.launch(Dispatchers.Main) { ProcessLifecycleOwner.get().lifecycle.let { it.removeObserver(openWatcher); it.addObserver(openWatcher) } },
            scope.launch { scheduler.run(onNext = { at -> ScheduledReceiver.arm(app, at) }) },
            scope.launch { reminders.run(onNext = { at -> CallReminderReceiver.arm(app, at) }) },
            scope.launch { engine.events.collect { e -> runCatching { onEvent(e) } } },
            scope.launch { engine.progress.collect { transferProgress.value = it } },
            scope.launch {
                connection.state.collect { s ->
                    connState.value = s
                    if (s == ConnState.CONNECTED) refreshMembers()
                }
            },
        )
        val callEngine = CallEngine(account.userId, engine::sendCallSignal, calls.media, engine::recordCall, scope,
            sendGroup = engine::sendGroupCall, groupMembers = { id -> groups.group(id)?.members?.map { it.userId } }, replace = engine::replaceCall,
            sendExtra = engine::sendCallExtra,
            blocked = { blockedIds.value },
            enterRoom = { key, callId, proof ->
                try { api.enterRoom(key, callId, proof) }
                catch (e: ApiCallException) { if (e.code == "room_full") throw RoomFull() else null }
                catch (e: java.io.IOException) { null }
            },
            leaveRoom = { key -> try { api.leaveRoom(key) } catch (e: ApiCallException) { } catch (e: java.io.IOException) { } })
        engine.calls = callEngine
        calls.attach(callEngine)
        runtime = Runtime(engine, connection, crypto, signal, jobs, scheduler, reminders)
        session.value = Session.Active(account)
        engine.start()
        ConnectionService.start(app)
    }

    private suspend fun onEvent(e: EngineEvent) {
        when (e) {
            is EngineEvent.MessageReceived -> {
                val m = e.message
                val who = m.senderUserId ?: m.peerUserId
                if (!isGroupChat(who) && contacts.get(who) == null) refreshMembers()
                // a muted chat stays quiet, and so does an archived one: the message is there when its owner looks
                // (being called by name gets through a muted one)
                if (m.kind == MsgKind.TEXT && !m.outgoing && openChat.value != m.peerUserId &&
                    chatPrefs.of(m.peerUserId).notifies(System.currentTimeMillis(), mentioned = m.mentions(selfId.orEmpty()))) notifier.show(m.peerUserId)
                if (m.kind == MsgKind.CALL && !m.outgoing) {
                    val record = CallRecord.parse(m.body)
                    if (record?.outcome == CallOutcome.MISSED) calls.notifier.missed(m.peerUserId, record.video)
                }
            }
            is EngineEvent.TypingChanged -> typing.update { if (e.typing) it + e.peerUserId else it - e.peerUserId }
            EngineEvent.MembersChanged -> refreshMembers()
            EngineEvent.Unauthorized -> scope.launch { onRemoved() }   // its own coroutine: onRemoved cancels the one we are in
            is EngineEvent.StatusChanged -> Unit
            EngineEvent.StoriesChanged -> Unit   // the screens observe the database
            is EngineEvent.AttachmentChanged -> Unit   // the screens observe the database
            // Someone who asks to be let in may be a member of the server this phone has not heard of yet.
            is EngineEvent.GroupChanged -> if (groups.requests(e.groupId).any { contacts.get(it.userId) == null }) refreshMembers()
            is EngineEvent.JoinRefused -> joinNotices.tryEmit(R.string.join_refused)
            is EngineEvent.MessageChanged -> {
                // A message that is gone takes its file with it; a notification that quoted it is brought up to date.
                e.droppedFile?.let { files.delete(listOf(it)) }
                if (openChat.value != e.peerUserId) notifier.refresh(e.peerUserId)
            }
        }
    }

    /**
     * The server no longer knows this phone (removed by an admin, or the server was reset). Stops everything and shows why.
     * What is stored on this phone stays until the owner confirms: a server-side mistake must not erase anyone's chats.
     * Must not run inside one of the runtime's own jobs: it cancels them.
     */
    private suspend fun onRemoved() = lifecycleLock.withLock {
        val r = runtime ?: return@withLock
        runtime = null
        withContext(Dispatchers.Main) { voicePlayer.stop() }
        changeLive { emptyList() }
        calls.detach()
        r.engine.stop()
        r.jobs.forEach { it.cancel() }
        notifier.cancelAll()
        ConnectionService.stop(app)
        connState.value = ConnState.DISCONNECTED
        typing.value = emptySet(); seen.value = emptyMap(); selfMember.value = null
        session.value = Session.Removed
    }

    /** The owner has read the notice: delete what is on this phone and go back to the invite screen. */
    suspend fun acknowledgeRemoved() = runIn(scope) {
        lifecycleLock.withLock {
            if (session.value != Session.Removed) return@withLock
            withContext(Dispatchers.IO) { accounts.clearEverything(); files.deleteAll() }
            avatarCache.evictAll(); thumbs.evictAll()
            session.value = Session.NoAccount
        }
    }

    suspend fun refreshMembers() {
        val account = (session.value as? Session.Active)?.account ?: return
        try {
            val all = withContext(Dispatchers.IO) { api.members() }
            selfMember.value = all.firstOrNull { it.userId == account.userId }
            contacts.replaceAll(all, account.userId)
            all.firstOrNull { it.userId == account.userId }?.let { me ->
                if (me.isAdmin != account.isAdmin) accounts.save(account.copy(isAdmin = me.isAdmin))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // offline: the list refreshes on the next connect
        }
    }

    suspend fun sendText(peerUserId: String, body: String, replyTo: Quote? = null, preview: LinkPreview? = null) {
        sendOrRefuse { runtime?.engine?.sendText(peerUserId, body, replyTo, preview = preview, mentions = mentionsIn(peerUserId, body)) }
    }

    /** Whom the words of a message for [chatId] call by name ("@Anna", "@all"): people of that group, nobody in a chat of two. */
    suspend fun mentionsIn(chatId: String, text: String): List<String> {
        if (!text.contains('@')) return emptyList()
        val group = groupIdOf(chatId)?.let { groups.group(it) } ?: return emptyList()
        val names = contacts.byId().first()
        return mentionedIn(text, mentionable(group, selfId.orEmpty(), app.getString(R.string.mention_all)) { names[it]?.displayName })
    }

    /** Sends a place, a contact card, a poll or an event. A live place is followed from then on ([liveShares]). */
    suspend fun sendShare(peerUserId: String, share: Share, replyTo: Quote? = null) = runIn(scope) {   // in the app's scope: a live place must not go out without being followed
        sendOrRefuse {
            try {
                val sent = runtime?.engine?.sendShare(peerUserId, share, replyTo)
                val until = sent?.share?.location?.liveUntil
                if (sent != null && until != null) {
                    changeLive { list -> list.filter { it.messageId != sent.id } + LiveShare(peerUserId, sent.id, until) }
                    LiveLocationService.start(app)
                }
            } catch (e: IllegalArgumentException) { notices.tryEmit(R.string.contact_unreadable) }
        }
    }

    /** The pictures maps are made of. */
    val tiles by lazy { TileSource(app) }

    /** The messages in which this phone's owner shares where they are right now. Kept, so that it goes on after the app was closed. */
    val liveShares = MutableStateFlow(liveSharesFrom(livePrefs().getString(LIVE_KEY, "").orEmpty()).activeAt(System.currentTimeMillis()))
    private fun livePrefs() = app.getSharedPreferences("settings", android.content.Context.MODE_PRIVATE)
    private val liveLock = Any()
    /** One change at a time, from whatever thread: an addition must not undo a clearing that happens beside it. */
    private fun changeLive(change: (List<LiveShare>) -> List<LiveShare>) = synchronized(liveLock) {
        val list = change(liveShares.value)
        if (list != liveShares.value) {
            liveShares.value = list
            livePrefs().edit().putString(LIVE_KEY, liveSharesText(list)).apply()
        }
    }
    /** Forgets the sharings whose time is up. */
    fun pruneLive() = changeLive { it.activeAt(System.currentTimeMillis()) }

    /** Passes a new position on to one chat. False if it did not go out; a message that is gone or no longer live is no longer followed. */
    suspend fun livePosition(share: LiveShare, position: Position): Boolean {
        val engine = runtime?.engine ?: return false
        return try {
            engine.moved(share.chatId, share.messageId, position)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: IllegalStateException) {
            changeLive { list -> list.filter { it.messageId != share.messageId } }; false   // gone, stopped, blocked or left: over for good
        } catch (e: IllegalArgumentException) {
            false
        }
    }

    /** Stops sharing where one is in one message: on this phone at once, and the others are told. */
    suspend fun stopLive(chatId: String, messageId: String) = runIn(scope) {   // in the app's scope: the others are told even if what asked for it closes
        changeLive { list -> list.filter { it.messageId != messageId } }
        sendOrRefuse { runtime?.engine?.moved(chatId, messageId, null) }
    }
    suspend fun stopAllLive() { for (s in liveShares.value) stopLive(s.chatId, s.messageId) }
    /** Sends the card of a member to each of [targets]. */
    suspend fun shareContact(userId: String, name: String, targets: List<String>) {
        val card = Share(contact = ContactCard(name, userId = userId))
        for (target in targets) sendShare(target, card)
    }
    /** A tap on answer number [option] of a poll: see [app.familychat.core.msg.MessageEngine.toggleVote]. */
    suspend fun vote(chatId: String, messageId: String, option: Int) = change { it.toggleVote(chatId, messageId, option) }
    suspend fun rsvp(chatId: String, messageId: String, answer: String) = change { it.rsvp(chatId, messageId, answer) }
    suspend fun cancelEvent(chatId: String, messageId: String) = change { it.cancelEvent(chatId, messageId) }

    // ---- messages set for a later time: see Scheduler

    suspend fun schedule(peerUserId: String, body: String, sendAt: Long) { scheduled.add(peerUserId, body, sendAt) }
    /** Sends everything whose time has come (the timer does that by itself; this is for the alarm that wakes the app). */
    suspend fun sendDueScheduled() { runtime?.scheduler?.sendDue() }

    /** Announces the planned calls that begin now (the alarm for one went off). */
    suspend fun remindOfCalls() { runtime?.reminders?.remindDueWhenRead() }
    /** Sends this one now. Says so if the chat does not take it. */
    suspend fun sendScheduledNow(id: String) {
        val scheduler = runtime?.scheduler ?: return
        val waiting = scheduled.get(id) ?: return
        if (!scheduler.sendNow(id) && scheduled.get(id) != null) notices.tryEmit(R.string.scheduled_refused)
        else if (!isGroupChat(waiting.peerUserId)) setTyping(waiting.peerUserId, false)
    }

    // ---- what happens to a message afterwards

    /** The message to bring into view when its chat opens (from the starred list). */
    val focus = MutableStateFlow<Pair<String, String>?>(null)
    val editWindowMs: Long get() = runtime?.engine?.editWindowMs ?: (15 * 60_000L)
    val deleteWindowMs: Long get() = runtime?.engine?.deleteWindowMs ?: (60 * 3600_000L)

    /** Runs a change to a message; says so if the message does not allow it any more (too late, already deleted). */
    private suspend fun change(what: suspend (MessageEngine) -> Unit): Boolean {
        val engine = runtime?.engine ?: return false
        return try { what(engine); true }
        catch (e: IllegalStateException) { notices.tryEmit(R.string.too_late_to_change); false }
        catch (e: IllegalArgumentException) { notices.tryEmit(R.string.too_late_to_change); false }
    }
    suspend fun react(chatId: String, messageId: String, emoji: String) = change { it.react(chatId, messageId, emoji) }
    /** Pins a message for everyone in the chat until [until]; null takes the pin off. */
    suspend fun pin(chatId: String, messageId: String, until: Long?) = change { it.pin(chatId, messageId, until) }
    suspend fun editMessage(chatId: String, messageId: String, body: String) = change { it.edit(chatId, messageId, body) }
    suspend fun deleteForEveryone(chatId: String, messages: List<ChatMessage>) = runIn(scope) { for (m in messages) change { it.deleteForEveryone(chatId, m.id) } }
    suspend fun deleteForMe(chatId: String, messages: List<ChatMessage>) = runIn(scope) { for (m in messages) runtime?.engine?.deleteForMe(chatId, m.outgoing, m.id) }
    suspend fun star(chatId: String, messages: List<ChatMessage>, starred: Boolean) { for (m in messages) runtime?.engine?.star(chatId, m.outgoing, m.id, starred) }

    /**
     * Passes [messages] on to the chats [targets], marked as forwarded. A file is copied, so that each chat keeps its own.
     * A message whose file is not on this phone (yet) cannot go: the person is told.
     */
    fun forward(messages: List<ChatMessage>, targets: List<String>) {
        val engine = runtime?.engine ?: return
        scope.launch {
            var skipped = false
            for (m in messages) {
                if (m.deleted || m.kind != MsgKind.TEXT) continue
                val a = m.attachment
                val path = a?.localPath?.takeIf { m.outgoing || a.transfer == TransferState.DONE }
                if (a != null && path == null) { skipped = true; continue }
                if (a == null && m.body.isBlank()) { skipped = true; continue }   // nothing in it to pass on
                val share = m.share
                if (share != null) {
                    // a poll and an event stay in their chat; a place is passed on as where it was, not as someone's live position
                    if (share.poll != null || share.event != null) { skipped = true; continue }
                    val still = share.copy(location = share.location?.copy(liveUntil = null, at = null))
                    for (target in targets) sendOrRefuse { engine.sendShare(target, still, forwarded = true) }
                    continue
                }
                for (target in targets) {
                    if (a == null || path == null) { sendOrRefuse { engine.sendText(target, m.body, forwarded = true) }; continue }
                    val copy = try {
                        withContext(Dispatchers.IO) { files.newOutgoing("." + File(path).extension.ifEmpty { "bin" }).also { File(path).copyTo(it, overwrite = true) } }
                    } catch (e: java.io.IOException) { skipped = true; null } ?: continue
                    sendOrRefuse({ copy.delete() }) { engine.sendAttachment(target, copy, a.again(), m.body, forwarded = true) }
                }
            }
            if (skipped) notices.tryEmit(R.string.forward_skipped)
        }
    }
    suspend fun retry(messageId: String) { sendOrRefuse { runtime?.engine?.retry(messageId) } }
    fun setTyping(peerUserId: String, typing: Boolean) { if (!isGroupChat(peerUserId)) runtime?.engine?.setTyping(peerUserId, typing) }

    // ---- groups. Each returns the group as it is now, or null if there is no connection to work with.
    suspend fun createGroup(name: String, memberIds: List<String>, photo: String?): Group? = runtime?.engine?.createGroup(name, memberIds, photo = photo)
    suspend fun renameGroup(groupId: String, name: String) = runtime?.engine?.renameGroup(groupId, name)
    suspend fun describeGroup(groupId: String, description: String) = runtime?.engine?.describeGroup(groupId, description)
    suspend fun setGroupPhoto(groupId: String, photo: String?) = runtime?.engine?.setGroupPhoto(groupId, photo)
    /** [history]: the newcomers are also given what was written in the group lately. */
    suspend fun addGroupMembers(groupId: String, userIds: List<String>, history: Boolean = false) = runtime?.engine?.addMembers(groupId, userIds, history)

    /** Makes the group's invitation link, or a new one in place of the old. */
    suspend fun newGroupLink(groupId: String) = runtime?.engine?.newGroupLink(groupId)

    /** A group's invitation someone followed, waiting for this person's yes or no ([askToJoin], [dropGroupInvite]). */
    val groupInvite = MutableStateFlow<GroupInvite?>(null)

    /** Takes [link] if it is a group's invitation of this server (or the app's own form of one): the app then asks whether to join. */
    fun offerGroupInvite(link: String): Boolean {
        val invite = ownGroupLink(link, BuildConfig.SERVER_URL) ?: return false
        groupInvite.value = invite
        return true
    }

    fun dropGroupInvite() { groupInvite.value = null }

    /** A call link someone followed, waiting for this person's yes or no. */
    val callLink = MutableStateFlow<CallLink?>(null)

    /** Takes [link] if it is a call link of this server (or the app's own form of one): the app then asks whether to join. */
    fun offerCallLink(link: String): Boolean {
        callLink.value = CallLink.own(link, BuildConfig.SERVER_URL) ?: return false
        return true
    }

    /**
     * Who is in the call of [link] right now, or null if the server cannot be asked: those the server lists who show
     * that they have the link, without whomever this person has blocked (to them the call is not gone into either).
     */
    suspend fun roomPeople(link: CallLink): List<String>? =
        try { api.peekRoom(link.key()).proven(link).filter { it !in blockedIds.value } } catch (e: ApiCallException) { null } catch (e: java.io.IOException) { null }

    fun dropCallLink() { callLink.value = null }

    /** Asks the admins the invitation names to let this person in. What comes of it is said as a notice ([joinNotices]). */
    fun askToJoin(invite: GroupInvite) {
        groupInvite.value = null
        scope.launch {
            val asked = try { runtime?.engine?.askToJoin(invite) } catch (e: IllegalStateException) { null } catch (e: IllegalArgumentException) { null }
            joinNotices.tryEmit(when (asked) { true -> R.string.join_asked; false -> R.string.join_already; null -> R.string.group_failed })
        }
    }

    /** What to tell someone who asked to join a group, wherever in the app they are. */
    val joinNotices = MutableSharedFlow<Int>(extraBufferCapacity = 4)

    suspend fun admitToGroup(groupId: String, userId: String) = runtime?.engine?.admit(groupId, userId)

    suspend fun turnAwayFromGroup(groupId: String, userId: String) = runtime?.engine?.turnAway(groupId, userId)
    suspend fun removeGroupMember(groupId: String, userId: String) = runtime?.engine?.removeMember(groupId, userId)
    suspend fun setGroupAdmin(groupId: String, userId: String, admin: Boolean) = runtime?.engine?.setAdmin(groupId, userId, admin)
    suspend fun leaveGroup(groupId: String) = runtime?.engine?.leaveGroup(groupId)
    suspend fun setGroupSettings(groupId: String, settings: app.familychat.protocol.GroupSettings) = runtime?.engine?.setGroupSettings(groupId, settings)

    /** This person's own id, or null while there is no account. */
    val selfId: String? get() = (session.value as? Session.Active)?.account?.userId

    suspend fun markRead(peerUserId: String) {
        runtime?.engine?.markRead(peerUserId)
        chatPrefs.markUnread(listOf(peerUserId), false)   // looking at a chat takes the "read it later" mark off
        notifier.cancel(peerUserId)
    }

    /** A group chat can be deleted from the phone only by someone who is no longer in the group — as in WhatsApp: leave first. */
    suspend fun mayDeleteChat(chatId: String): Boolean {
        val groupId = groupIdOf(chatId) ?: return true
        return groups.group(groupId)?.has(selfId.orEmpty()) != true
    }

    suspend fun deleteChat(peerUserId: String) = runIn(scope) {   // in the app's scope: the screen asking for it closes at once
        withContext(Dispatchers.Main) { voicePlayer.stopIn(peerUserId) }
        val kept = messages.localFiles(peerUserId)
        messages.deleteChat(peerUserId)
        chatPrefs.forget(peerUserId)
        withContext(Dispatchers.IO) { files.delete(kept) }   // only files in the app's own media folders are ever removed
        notifier.cancel(peerUserId)
    }

    // ---- blocked people

    /** From now on [userId] cannot write to or call this phone's owner, and neither sees the other online. */
    suspend fun block(userId: String) = runIn(scope) {
        chatPrefs.block(userId)
        blockedIds.value = chatPrefs.blockedNow()
        runtime?.engine?.setBlocked(blockedIds.value)
        // Someone blocked no longer sees this phone's owner's statuses, the ones already out included.
        runtime?.engine?.stories?.hideFrom(userId)
        notifier.cancel(userId)
    }

    // ---- status

    /** How many statuses are being made ready right now (a photo shrunk, a video converted). */
    val statusPreparing = MutableStateFlow(0)

    /** The people a status goes to: everyone on the server but those this phone's owner has blocked. */
    private suspend fun statusAudience(): List<String> {
        val shut = chatPrefs.blockedNow()
        return contacts.contacts().first().map { it.userId }.filter { it !in shut }
    }

    /** Shows [text] on the background [background] as a status, for a day. */
    fun postStatus(text: String, background: Int) {
        scope.launch {
            val posted = runtime?.engine?.stories?.post(text, background, audience = statusAudience())
            if (posted == null) notices.tryEmit(R.string.story_not_posted)
        }
    }

    /**
     * Makes a photo or video ready and shows it as a status with [caption] beneath it. Runs in the app's own scope,
     * like sending into a chat. [scratch] is deleted afterwards (a camera shot).
     */
    fun postStatusMedia(uri: Uri, video: Boolean, caption: String = "", scratch: File? = null, quality: SendQuality = SendQuality.STANDARD, edit: PhotoEdit = PhotoEdit()) {
        statusPreparing.update { it + 1 }
        scope.launch {
            try {
                prepLock.withLock {
                    // Asked before the work of converting it: a status takes a short video only.
                    if (video && (videoLengthMs(uri) ?: 0L) > MAX_STORY_VIDEO_MS) { notices.tryEmit(R.string.story_video_too_long); return@withLock }
                    val prepared = if (video) VideoPrep.prepare(app, uri, files, maxBytes = MAX_STORY_BYTES - 64 * 1024, quality = quality)
                        else withContext(Dispatchers.IO) { ImagePrep.prepare(app, uri, files, quality, edit) }
                    try {
                        val posted = runtime?.engine?.stories?.post(caption, file = prepared.file, meta = prepared.meta, audience = statusAudience())
                        if (posted == null) notices.tryEmit(R.string.story_not_posted)
                    } finally {
                        prepared.file.delete()   // the status keeps a copy of its own, for the day it is shown
                    }
                }
            } catch (e: MediaTooLargeException) {
                notices.tryEmit(R.string.media_too_large)
            } catch (e: MediaUnreadableException) {
                notices.tryEmit(R.string.media_unreadable)
            } finally {
                scratch?.delete()
                statusPreparing.update { (it - 1).coerceAtLeast(0) }
            }
        }
    }

    private suspend fun videoLengthMs(uri: Uri): Long? = withContext(Dispatchers.IO) {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(app, uri)
            r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
        } catch (e: Exception) {
            null
        } finally {
            try { r.release() } catch (e: Exception) { }
        }
    }

    /** This phone's owner has looked at the status [id]. */
    fun statusSeen(id: String) { scope.launch { runtime?.engine?.stories?.seen(id) } }
    fun statusLike(id: String, on: Boolean) { scope.launch { runtime?.engine?.stories?.like(id, on) } }
    /** Takes back a status of one's own. */
    fun statusDelete(id: String) { scope.launch { runtime?.engine?.stories?.delete(id) } }
    fun statusRetry(id: String) { scope.launch { runtime?.engine?.stories?.retry(id) } }
    /** Fetches the photo or video of a status. In the app's scope: closing the status does not break it off. */
    fun statusLoad(id: String): Deferred<Boolean> = scope.async { runtime?.engine?.stories?.load(id) ?: false }
    /** Whether the statuses of [userId] stand apart from the others' ([on]). */
    fun statusMute(userId: String, on: Boolean) { scope.launch { stories.mute(userId, on) } }

    /** Answers the status [story]: a message to its writer that shows what it answers. False if it could not be written. */
    suspend fun statusReply(story: Story, body: String): Boolean {
        val engine = runtime?.engine ?: return false
        if (body.isBlank() || story.mine) return false
        return sendOrRefuse { engine.sendText(story.authorId, body.trim(), replyTo = story.quote()) }
    }

    suspend fun unblock(userId: String) = runIn(scope) {
        chatPrefs.unblock(userId)
        blockedIds.value = chatPrefs.blockedNow()
        runtime?.engine?.setBlocked(blockedIds.value)
    }

    /** The administrators a report about [userId] can go to: not that person, and not this phone's owner. */
    suspend fun reportTargets(userId: String): List<ContactEntity> =
        contacts.contacts().first().filter { it.isAdmin && !it.removed && it.userId != userId && it.userId != selfId }

    /** What a report about [userId] would carry. */
    suspend fun messagesToReport(userId: String): List<ChatMessage> = reportedMessages(messages.messages(userId).first())

    /**
     * Sends [text] — the report about [userId] — to the administrators, as a message like any other. With
     * [alsoBlock] the person is blocked and the chat with them deleted. False if there was nobody to send it to.
     */
    suspend fun report(userId: String, text: String, alsoBlock: Boolean): Boolean = runIn(scope) {
        val engine = runtime?.engine ?: return@runIn false
        var sent = false
        for (admin in reportTargets(userId)) if (sendOrRefuse { engine.sendText(admin.userId, text) }) sent = true
        if (sent && alsoBlock) { block(userId); deleteChat(userId) }
        sent
    }

    /** Empties a chat on this phone. The other side keeps its copy; the chat stays in the list. */
    suspend fun clearChat(peerUserId: String, keepStarred: Boolean) = runIn(scope) {
        withContext(Dispatchers.Main) { voicePlayer.stopIn(peerUserId) }
        val gone = messages.clearChat(peerUserId, keepStarred)
        withContext(Dispatchers.IO) { files.delete(gone) }
        notifier.cancel(peerUserId)
    }

    /** [NOTE]: a round video note recorded in the chat. */
    enum class Pick { PHOTO, VIDEO, DOCUMENT, NOTE }

    /** The round video note (its file) that is playing with sound; all others run silently. */
    val soundNote = MutableStateFlow<String?>(null)

    /** A tap on a round video note: it plays with sound from the start, or falls silent again. Nothing else sounds meanwhile. */
    fun toggleNote(path: String) {
        voicePlayer.stop()
        soundNote.value = if (soundNote.value == path) null else path
    }
    private val prepLock = Mutex()

    /**
     * Makes a picked item ready (shrinks a photo, converts a video, copies a document) and sends it. Runs in the app's
     * own scope: leaving the chat while a video converts must not lose it. [scratch] is deleted afterwards (a camera shot).
     * [quality]: how good a photo or video is sent. [edit]: what was done to a photo before sending.
     */
    fun sendPicked(peerUserId: String, uri: Uri, kind: Pick, caption: String = "", scratch: File? = null, replyTo: Quote? = null,
                   quality: SendQuality = SendQuality.STANDARD, edit: PhotoEdit = PhotoEdit()) {
        // Not lazily: the count goes up at once, and the launches queue on the lock in the order they were picked.
        preparing.update { it + (peerUserId to (it[peerUserId] ?: 0) + 1) }
        scope.launch {
            try {
                // One at a time: ten photos picked together are sent in order, and never ten decoded in memory at once.
                prepLock.withLock {
                    val prepared = when (kind) {
                        Pick.PHOTO -> withContext(Dispatchers.IO) { ImagePrep.prepare(app, uri, files, quality, edit) }
                        Pick.VIDEO -> VideoPrep.prepare(app, uri, files, quality = quality)
                        Pick.DOCUMENT -> withContext(Dispatchers.IO) { FilePrep.prepare(app, uri, files) }
                        Pick.NOTE -> VideoPrep.prepareNote(app, uri, files)
                    }
                    sendPrepared(peerUserId, prepared, caption, replyTo)
                }
            } catch (e: MediaTooLargeException) {
                notices.tryEmit(R.string.media_too_large)
            } catch (e: MediaUnreadableException) {
                notices.tryEmit(R.string.media_unreadable)
            } finally {
                scratch?.delete()
                preparing.update { m -> ((m[peerUserId] ?: 1) - 1).let { left -> if (left <= 0) m - peerUserId else m + (peerUserId to left) } }
            }
        }
    }

    suspend fun sendPrepared(peerUserId: String, prepared: Prepared, caption: String = "", replyTo: Quote? = null) {
        val engine = runtime?.engine
        if (engine == null) { prepared.file.delete(); return }
        // Converting a video takes a while: this person may have been removed from the group meanwhile.
        sendOrRefuse({ prepared.file.delete() }) { engine.sendAttachment(peerUserId, prepared.file, prepared.meta, caption, replyTo, mentions = mentionsIn(peerUserId, caption)) }
    }

    /** Fetches a received file. Runs in the app's scope so it finishes even if the chat is closed meanwhile. */
    fun download(peerUserId: String, messageId: String) {
        scope.launch { runtime?.engine?.download(peerUserId, messageId) }
    }

    /**
     * A picture of the file at [path] no larger than [maxPx] on its long side: the image itself, or a frame of a video.
     * Null if it cannot be shown. Small sizes are remembered.
     */
    suspend fun picture(path: String, video: Boolean, maxPx: Int): ImageBitmap? {
        val key = "$path@$maxPx"
        thumbs.get(key)?.let { return it.asImageBitmap() }
        return withContext(Dispatchers.IO) {
            try {
                val bmp = if (video) videoFrame(path, maxPx) else decodeFile(path, maxPx)
                if (bmp != null && maxPx <= 1024) thumbs.put(key, bmp)
                bmp?.asImageBitmap()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                null   // unreadable, or too large for memory: show the placeholder instead of crashing
            }
        }
    }

    // The wallpaper photo is too large for the cache of small pictures and is wanted in every chat: kept by itself.
    @Volatile private var wallpaperShown: Pair<String, ImageBitmap>? = null
    fun cachedWallpaper(path: String): ImageBitmap? = wallpaperShown?.takeIf { it.first == path }?.second
    suspend fun wallpaper(path: String): ImageBitmap? = cachedWallpaper(path) ?: picture(path, video = false, maxPx = 1600)?.also { wallpaperShown = path to it }

    /** [picture] if it is already in memory, without waiting: lets a list scroll back without a flicker. */
    fun cachedPicture(path: String, maxPx: Int): ImageBitmap? = thumbs.get("$path@$maxPx")?.asImageBitmap()

    /** The tiny preview that travels with a message, decoded. Null if it is not a small picture. */
    fun preview(base64: String): ImageBitmap? {
        val key = "p:$base64"   // the whole text (a few KB at most): a shortened key could be made to collide
        thumbs.get(key)?.let { return it.asImageBitmap() }
        return decodePreview(base64)?.also { thumbs.put(key, it) }?.asImageBitmap()
    }

    private fun decodeFile(path: String, maxPx: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxPx) sample *= 2
        return BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    private fun videoFrame(path: String, maxPx: Int): Bitmap? {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(path)
            val frame = (if (Build.VERSION.SDK_INT >= 27) r.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, maxPx, maxPx) else r.getFrameAtTime(0))
                ?: return null
            val scale = maxPx.toFloat() / maxOf(frame.width, frame.height)
            if (scale < 1f) Bitmap.createScaledBitmap(frame, (frame.width * scale).toInt().coerceAtLeast(1), (frame.height * scale).toInt().coerceAtLeast(1), true) else frame
        } finally {
            runCatching { r.release() }
        }
    }

    suspend fun updateProfile(displayName: String, about: String) {
        withContext(Dispatchers.IO) { api.updateProfile(ProfileUpdate(displayName, about)) }
        accounts.updateProfile(displayName, about)
        refreshMembers()
    }

    suspend fun setAvatar(jpeg: ByteArray) {
        withContext(Dispatchers.IO) { api.setAvatar(jpeg) }
        refreshMembers()
    }

    /** null until the two phones have exchanged a message (the peer's identity key is unknown before that). */
    suspend fun securityCode(peerUserId: String): SecurityCode? = withContext(Dispatchers.IO) {
        val r = runtime ?: return@withContext null
        val key = r.signal.getIdentity(SignalProtocolAddress(peerUserId, 1)) ?: return@withContext null
        r.crypto.securityCode(peerUserId, key.serialize().b64())
    }

    suspend fun avatar(userId: String, version: Int): ImageBitmap? {
        if (version <= 0) return null
        val key = "$userId:$version"
        avatarCache.get(key)?.let { return it }
        return withContext(Dispatchers.IO) {
            try {
                val bytes = api.avatar(userId) ?: return@withContext null
                decodeAvatar(bytes)?.asImageBitmap()?.also { avatarCache.put(key, it) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                null   // includes running out of memory on a hostile image: no photo is better than no app
            }
        }
    }
}

/**
 * Runs a send. One the engine refuses — the group is gone, or this person is no longer in it — is not a failure of
 * the app: [onRefused] cleans up and the answer is false.
 */
internal suspend fun sendOrRefuse(onRefused: () -> Unit = {}, send: suspend () -> Unit): Boolean =
    try {
        send(); true
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: IllegalStateException) {
        onRefused(); false
    }
