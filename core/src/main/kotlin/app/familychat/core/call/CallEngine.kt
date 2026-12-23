package app.familychat.core.call

import kotlinx.coroutines.withContext
import kotlinx.coroutines.NonCancellable
import app.familychat.core.msg.ChatMessage
import app.familychat.core.msg.MsgKind
import app.familychat.core.msg.MsgStatus
import app.familychat.protocol.CallSignal
import app.familychat.protocol.Content
import app.familychat.protocol.HangupReason
import app.familychat.protocol.IceCandidateWire
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

/** An offer found waiting on the server only rings if it is at most this old: nobody rings longer than that. */
private const val WAITING_OFFER_MAX_AGE_MS = 60_000L
private const val MAX_EARLY_CANDIDATES = 200
private const val MAX_WAITING_OFFERS = 20
/** How many people a phone remembers as having the link of the room it is in. */
private const val MAX_ROOM_PEOPLE = 32
/** How many people can be in a group call: every two of them have a connection of their own. */
const val MAX_GROUP_CALL = 8

/**
 * Who calls whom: rings, answers, declines, gives up, and keeps a line of every call for the chat. One call at a time.
 * It arranges calls with [Content.Call] messages (sent end-to-end encrypted like any message, through [send]) and
 * leaves sound and picture to [media]. Nothing here trusts a signal that is not from the other person of the call
 * this phone is in.
 */
class CallEngine(
    internal val selfUserId: String,
    /** Sends one signal now; false if it could not be sent (no connection). */
    private val send: suspend (toUserId: String, signal: Content.Call) -> Boolean,
    internal val media: CallMedia,
    /** Keeps the line for the chat. */
    internal val record: suspend (ChatMessage) -> Unit,
    private val scope: CoroutineScope,
    internal val clock: () -> Long = System::currentTimeMillis,
    /** Sends news about a group's call to one member of the group. */
    internal val sendGroup: suspend (toUserId: String, signal: Content.GroupCall) -> Boolean = { _, _ -> false },
    /** The members of a group as this phone knows it (itself included), or null if it does not know the group. */
    internal val groupMembers: suspend (groupId: String) -> List<String>? = { null },
    /** Keeps the line for the chat in place of the one already kept for that call. */
    internal val replace: suspend (ChatMessage) -> Unit = record,
    /** Sends a reaction or a raised hand to one person in the call, now or not at all. */
    internal val sendExtra: suspend (toUserId: String, change: Content.Change) -> Boolean = { _, _ -> false },
    /**
     * Tells the server that this phone is in the room named [key] (see [app.familychat.protocol.CallLink.key]), in
     * the call [callId], and hears who is there and which call runs. Null if the server could not be asked; throws
     * [RoomFull] if it says that the room is full.
     */
    internal val enterRoom: suspend (key: String, callId: String, proof: String) -> app.familychat.protocol.RoomPresence? = { _, _, _ -> null },
    /** Whom this phone's owner has blocked: they are not met in a call link's room either. */
    internal val blocked: () -> Set<String> = { emptySet() },
    /** Tells the server that this phone has left the room. */
    internal val leaveRoom: suspend (key: String) -> Unit = { },
) : CallSignals {
    /** How long a call rings before the caller's phone gives up. */
    @Volatile var ringMs: Long = 45_000
    /** How long the phones may take to reach each other once the call is answered. */
    @Volatile var connectMs: Long = 30_000
    /** A phone still in a group's call that hears "the call is over" says after this long that it is not. */
    @Volatile var stillOnMs: Long = 1_500
    /** A ring found waiting on the server only rings if it is at most this old. */
    @Volatile var freshRingMs: Long = WAITING_OFFER_MAX_AGE_MS
    /** How many people can be in a group call. */
    @Volatile var groupCallMax: Int = MAX_GROUP_CALL
    /** How long this phone waits alone in a call link's room before it gives up. */
    @Volatile var roomWaitMs: Long = 15 * 60_000
    /** How often a phone in a room tells the server so. */
    @Volatile var roomBeatMs: Long = app.familychat.protocol.ROOM_BEAT_MS

    internal val _state = MutableStateFlow<CallState?>(null)
    /** The call this phone is in; after it ends, the ended call until the next one begins or [clear]. */
    val state: StateFlow<CallState?> = _state

    internal val _callWaiting = MutableStateFlow<CallState?>(null)
    /**
     * Someone calls while this phone is in a call: their call waits here ("call waiting"). It can be taken — the
     * running call then ends — or turned away; left alone it becomes a missed call.
     */
    val callWaiting: StateFlow<CallState?> = _callWaiting
    internal val _reactions = MutableSharedFlow<CallReaction>(extraBufferCapacity = 64)
    /** Emoji sent into the call this phone is in, this phone's own included. */
    val reactions: SharedFlow<CallReaction> = _reactions

    /** The call that waits: as it is shown, and — a person's call — what is needed to answer it. */
    internal class Knock(val state: CallState, val offer: String?, val at: Long) {
        val candidates = ArrayList<IceCandidateWire>()
        var timer: Job? = null
    }
    internal var knock: Knock? = null
    /** Emoji are not sent faster than this, and from one person not shown faster than a third of it: a flood is thinned out. */
    @Volatile var reactionGapMs: Long = 300
    private var reactedAt = 0L
    private val heardAt = HashMap<String, Long>()

    private val lock = Mutex()
    internal val current get() = _state.value?.takeUnless { it.over }
    internal var ringJob: Job? = null
    /** The calls of groups: who is in them, and this phone's part in one. */
    private val group = GroupCalls(this)
    /** The calls running in this phone's groups, by group id — to show "Join". */
    val ongoing: StateFlow<Map<String, GroupCallInfo>> get() = group.ongoing
    private var connectJob: Job? = null
    /** The caller's description of an incoming call, until it is answered. */
    private var remoteOffer: String? = null
    /** Whether this phone's side of the call is open in [media]. */
    internal var mediaOpen = false
    /** Ways to reach the caller that came before the call was answered. */
    private val earlyCandidates = ArrayList<IceCandidateWire>()
    private class Waiting(val fromUserId: String, val offer: Content.Call, val serverTimestamp: Long) {
        /** Ways to reach the caller that waited on the server along with the offer. */
        val candidates = ArrayList<IceCandidateWire>()
    }
    /** Offers that had been waiting on the server: whether they still ring is decided once all of it is here. */
    private val waiting = LinkedHashMap<String, Waiting>()
    private var mediaJob: Job? = null

    @Synchronized fun start() {
        if (mediaJob?.isActive == true) return
        mediaJob = scope.launch { media.events.collect { e -> lock.withLock { onMedia(e) } } }
    }

    /** Forgets the call that is over (the screen showing "call ended" was closed). */
    fun clear() { _state.value?.let { if (it.over) _state.compareAndSet(it, null) } }

    /**
     * Runs [block] under the lock, to its end. Whoever asked (a screen, a button) may be gone before it is done;
     * a call left half set up would have no timer to end it and would block every later call.
     */
    private suspend fun <T> whole(block: suspend () -> T): T = withContext(NonCancellable) { lock.withLock { block() } }

    /** Calls [peerUserId]. False if this phone is in a call already. */
    suspend fun call(peerUserId: String, video: Boolean): Boolean = whole { place(peerUserId, video) }

    private suspend fun place(peerUserId: String, video: Boolean): Boolean {
        if (current != null || peerUserId == selfUserId) return false
        val id = UUID.randomUUID().toString()
        _state.value = CallState(id, peerUserId, outgoing = true, video = video, phase = CallPhase.CALLING, startedAt = clock())
        earlyCandidates.clear(); remoteOffer = null
        mediaOpen = true
        val sdp = try { media.createOffer(id, peerUserId, video) } catch (e: CancellationException) { throw e } catch (e: Exception) { finish(CallEnd.FAILED); return true }
        if (!signal(peerUserId, CallSignal.OFFER, id, video = video, sdp = sdp)) { finish(CallEnd.FAILED); return true }
        ringJob = after(ringMs, { ringJob = null }) {
            val c = current
            if (c?.callId == id && (c.phase == CallPhase.CALLING || c.phase == CallPhase.RINGING_THERE)) {
                signal(peerUserId, CallSignal.HANGUP, id, reason = HangupReason.NO_ANSWER)
                finish(CallEnd.NO_ANSWER)
            }
        }
        return true
    }

    /**
     * Calls a whole group — or, if a call is running in that group, joins it. False if this phone is in a call
     * already, or is not in that group.
     */
    suspend fun callGroup(groupId: String, video: Boolean, ring: Set<String>? = null): Boolean = whole { group.start(groupId, video, ring) }

    /** Ends the call this phone is in and takes the one that waits. */
    suspend fun acceptWaiting(camera: Boolean = true): Unit = whole { takeKnock(camera) }
    /** Turns the waiting call away; the call this phone is in goes on. */
    suspend fun declineWaiting(): Unit = whole { refuseKnock() }

    /** A call waits on this phone from now on; left alone it stops by itself, as a ringing one does. */
    internal fun knocks(k: Knock) {
        knock = k
        _callWaiting.value = k.state
        k.timer = after(ringMs + ringMs / 3, { k.timer = null }) {
            if (knock === k) {
                dropKnock()
                if (k.state.groupId == null) keep(k.state.callId, k.state.peerUserId, false, CallRecord(k.state.video, CallOutcome.MISSED), k.at)
            }
        }
    }

    internal fun dropKnock() {
        knock?.timer?.cancel()
        knock = null
        _callWaiting.value = null
    }

    /** [camera] false: without this phone's camera, also if the call has pictures. */
    private suspend fun takeKnock(camera: Boolean = true) {
        val k = knock ?: return
        dropKnock()
        val c = current
        if (c != null) {
            if (c.groupId != null) group.leave()
            else {
                val ringing = c.phase == CallPhase.RINGING_HERE
                signal(c.peerUserId, CallSignal.HANGUP, c.callId, reason = if (ringing) HangupReason.DECLINED else HangupReason.ENDED)
                finish(if (ringing) CallEnd.DECLINED else CallEnd.HUNG_UP)
            }
        }
        val groupId = k.state.groupId
        if (groupId != null) { group.joinRunning(groupId, if (camera) null else false); return }
        _state.value = if (camera) k.state else k.state.copy(camera = false)
        remoteOffer = k.offer
        mediaOpen = false; earlyCandidates.clear(); earlyCandidates += k.candidates
        answer()
    }

    private suspend fun refuseKnock() {
        val k = knock ?: return
        dropKnock()
        // A group's call is not told (as when it rings and is declined): it goes on for the others and can still be joined.
        if (k.state.groupId != null) return
        signal(k.state.peerUserId, CallSignal.HANGUP, k.state.callId, reason = HangupReason.DECLINED)
        keep(k.state.callId, k.state.peerUserId, false, CallRecord(k.state.video, CallOutcome.DECLINED), k.at)
    }

    /** The call this phone was in is over, and another one waits: now it rings like any call. */
    private fun ringKnock() {
        val k = knock ?: return
        dropKnock()
        if (k.state.groupId != null) { group.ringWaiting(k.state); return }
        _state.value = k.state
        remoteOffer = k.offer
        mediaOpen = false; earlyCandidates.clear(); earlyCandidates += k.candidates
        ringJob = after(ringMs + ringMs / 3, { ringJob = null }) {
            val now = current
            if (now?.callId == k.state.callId && now.phase == CallPhase.RINGING_HERE) finish(CallEnd.MISSED)
        }
    }

    /**
     * Sends an emoji into the call. False if nobody got it: this phone is in no call where anyone would see it, it is
     * no emoji, the last one was a moment ago, or there is no connection to send it over.
     */
    suspend fun react(emoji: String): Boolean = whole {
        val c = current
        val e = emoji.trim()
        val now = clock()
        if (c == null || c.phase != CallPhase.ACTIVE || !app.familychat.protocol.isCallEmoji(e) || now - reactedAt in 0 until reactionGapMs) false
        else {
            var sent = false
            for (p in if (c.groupId != null) group.others() else listOf(c.peerUserId)) if (extra(p, Content.Change.CALL_REACTION, c, e)) sent = true
            if (sent) { reactedAt = now; _reactions.tryEmit(CallReaction(c.callId, selfUserId, e, now)) }
            sent
        }
    }

    /**
     * Raises or lowers this phone's hand in a group's call. Whoever cannot be told now (no connection to the server
     * for a moment) is told when it is back.
     */
    suspend fun setHand(up: Boolean): Unit = whole {
        val c = current
        if (c != null && c.groupId != null && c.hand != up && (c.phase == CallPhase.ACTIVE || c.phase == CallPhase.CONNECTING)) {
            _state.value = c.copy(hand = up)
            group.tellHand()
        }
    }

    internal suspend fun extra(toUserId: String, kind: String, c: CallState, value: String): Boolean = try {
        sendExtra(toUserId, Content.Change(UUID.randomUUID().toString(), c.callId, kind, value, clock(), c.groupId))
    } catch (e: CancellationException) { throw e } catch (e: Exception) { false }

    override suspend fun onExtra(fromUserId: String, change: Content.Change) {
        val x = change.sanitized() ?: return
        if (fromUserId == selfUserId) return
        lock.withLock {
            met(x.groupId, listOf(fromUserId))
            val c = current ?: return
            // Only someone who is in this very call with this phone is heard.
            if (c.callId != x.messageId || c.groupId != x.groupId) return
            val inIt = if (c.groupId != null) group.connectedTo(fromUserId) else c.peerUserId == fromUserId && c.phase == CallPhase.ACTIVE
            if (!inIt) return
            when (x.kind) {
                Content.Change.CALL_REACTION -> {
                    val now = clock()
                    val last = heardAt[fromUserId]
                    if (last != null && now - last in 0 until reactionGapMs / 3) return
                    if (heardAt.size > 64) heardAt.clear()
                    heardAt[fromUserId] = now
                    _reactions.tryEmit(CallReaction(c.callId, fromUserId, x.value, now))
                }
                Content.Change.CALL_HAND -> group.hand(fromUserId, x.value == "1")
            }
        }
    }

    /**
     * Comes into the room of a call link: into the call that runs there, or — nobody there yet — to wait for whoever
     * comes. Nobody's phone rings. [camera]: with this phone's camera on.
     */
    suspend fun joinRoom(link: app.familychat.protocol.CallLink, camera: Boolean = link.video): RoomEntry = whole {
        // The room is left on the server before it is entered again: the two must not overtake each other.
        leaving?.join()
        group.enterRoom(link, camera).also { if (it == RoomEntry.IN && room != null) startBeat() }
    }

    /**
     * The room of the call link this phone is in. [people]: everyone who has shown that they have the link — in what
     * the server passed on from them ([listed]), or by naming the room themselves, which nobody can without the link.
     */
    internal class Room(val link: app.familychat.protocol.CallLink) { val people = LinkedHashSet<String>() }
    internal var room: Room? = null
    private var beatJob: Job? = null
    private var leaving: Job? = null

    /** The members of a group (this phone included) — or, for the room this phone is in, everyone known to have its link. */
    internal suspend fun people(groupId: String): List<String>? {
        val r = room
        return if (r != null && r.link.roomId == groupId) r.people.toList() + selfUserId else groupMembers(groupId)
    }

    /** [who] have the link of the room this phone is in, if [groupId] is that room. */
    internal fun met(groupId: String?, who: Collection<String>) {
        val r = room ?: return
        if (groupId != r.link.roomId) return
        val shutOut = blocked()
        for (p in who) {
            if (p == selfUserId || p in shutOut || p in r.people) continue
            // The list has an end. Whoever is on it without a connection to this phone makes way: if they are still
            // there, they are met again with the server's next word or their own.
            if (r.people.size >= MAX_ROOM_PEOPLE) { val there = group.others().toSet(); r.people.firstOrNull { it !in there }?.let { r.people -= it } }
            if (r.people.size < MAX_ROOM_PEOPLE) r.people += p
        }
    }

    /**
     * Whom the server's word on a room is believed about: those who show that they have the link — the server
     * cannot put anyone into a call — without this phone itself and whomever its owner has blocked.
     */
    internal fun listed(link: app.familychat.protocol.CallLink, here: app.familychat.protocol.RoomPresence): List<String> {
        val shutOut = blocked()
        return here.proven(link).asSequence().filter { it != selfUserId && it !in shutOut }.distinct().toList()
    }

    /** Says to the server every [roomBeatMs] that this phone is still in the room, and sees to whoever it did not know of. */
    private fun startBeat() {
        beatJob?.cancel()
        beatJob = scope.launch { while (true) { delay(roomBeatMs); if (!stillInRoom()) break } }
    }

    /** False if this phone is in no room. The server is asked without holding up the call. */
    private suspend fun stillInRoom(): Boolean {
        val (r, callId) = lock.withLock {
            val r = room; val c = current
            if (r == null || c == null || !c.room || c.groupId != r.link.roomId) return false
            r to c.callId
        }
        val here = try { enterRoom(r.link.key(), callId, r.link.proof(selfUserId)) } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
        // Carried through whole: what follows may end the call, and with it this very job.
        if (here != null) withContext(NonCancellable) { lock.withLock { if (room === r && current?.callId == callId) group.roomSeen(here) } }
        return true
    }

    /** The call in a room is over for this phone: the server is told, and nothing of the room is kept. */
    private fun leftRoom(c: CallState) {
        val r = room ?: return
        if (r.link.roomId != c.groupId) return
        room = null
        beatJob?.cancel(); beatJob = null
        group.forgetRoom(r.link.roomId)
        leaving = scope.launch { try { leaveRoom(r.link.key()) } catch (e: CancellationException) { throw e } catch (e: Exception) { } }
    }

    /** Joins the call that is running in a group. False if there is none (any more), or this phone is in a call. */
    suspend fun joinGroup(groupId: String, video: Boolean? = null): Boolean = whole { group.joinRunning(groupId, video) }

    /** Answers the call that is ringing here. */
    suspend fun accept(): Unit = whole {
        val c = current
        // The same button, on the notification, takes a call that waits: nothing rings here that it could mean.
        if (c?.phase != CallPhase.RINGING_HERE && knock != null) takeKnock()
        else if (c?.groupId != null) group.accept() else answer()
    }

    private suspend fun answer() {
        val c = current ?: return
        val offer = remoteOffer
        if (c.phase != CallPhase.RINGING_HERE || offer == null) return
        ringJob?.cancel(); ringJob = null
        _state.value = c.copy(phase = CallPhase.CONNECTING)
        mediaOpen = true
        val sdp = try { media.acceptOffer(c.callId, c.peerUserId, offer, c.camera) } catch (e: CancellationException) { throw e } catch (e: Exception) {
            signal(c.peerUserId, CallSignal.HANGUP, c.callId, reason = HangupReason.FAILED); finish(CallEnd.FAILED); return
        }
        if (earlyCandidates.isNotEmpty()) { media.addCandidates(c.callId, c.peerUserId, earlyCandidates.toList()); earlyCandidates.clear() }
        if (!signal(c.peerUserId, CallSignal.ANSWER, c.callId, video = c.camera, sdp = sdp)) { finish(CallEnd.FAILED); return }
        watchConnecting(c.callId, c.peerUserId)
    }

    /** Turns down the call that is ringing here. */
    suspend fun decline(): Unit = whole {
        val c = current
        if (c?.phase != CallPhase.RINGING_HERE && knock != null) refuseKnock()
        else if (c?.groupId != null) group.decline()
        else if (c != null && c.phase == CallPhase.RINGING_HERE) {
            signal(c.peerUserId, CallSignal.HANGUP, c.callId, reason = HangupReason.DECLINED)
            finish(CallEnd.DECLINED)
        }
    }

    /** Ends the call this phone is in, whatever its state. */
    suspend fun hangUp(): Unit = whole {
        val c = current
        if (c == null) Unit
        else if (c.groupId != null) group.leave()
        else if (c.phase == CallPhase.RINGING_HERE) {
            signal(c.peerUserId, CallSignal.HANGUP, c.callId, reason = HangupReason.DECLINED); finish(CallEnd.DECLINED)
        } else {
            signal(c.peerUserId, CallSignal.HANGUP, c.callId, reason = HangupReason.ENDED); finish(CallEnd.HUNG_UP)
        }
    }

    /** Turns this phone's camera on or off for the call, and tells the other phone. */
    suspend fun setCamera(on: Boolean): Unit = whole {
        val c = current
        if (c?.groupId != null) group.setCamera(on)
        else if (c != null && c.camera != on) {
            _state.value = dropScreen(c).copy(camera = on)
            if (mediaOpen) media.setCamera(c.callId, on)
            if (c.phase != CallPhase.RINGING_HERE) signal(c.peerUserId, CallSignal.MEDIA, c.callId, video = on)
        }
    }

    /**
     * Shows this phone's screen to the others in the call, in place of its camera, or stops. Only in a call that
     * runs. False if the screen is not shown afterwards although it was asked for.
     */
    suspend fun setScreen(on: Boolean): Boolean = whole {
        val c = current
        when {
            c == null || c.over -> !on
            c.groupId != null -> group.setScreen(on)
            c.screen == on -> true
            on -> {
                if (c.phase != CallPhase.ACTIVE || !mediaOpen || !showScreen(c)) false
                else { signal(c.peerUserId, CallSignal.MEDIA, c.callId, video = true, screen = true); true }
            }
            else -> {
                val now = hideScreen(c)
                signal(c.peerUserId, CallSignal.MEDIA, c.callId, video = now.camera)
                true
            }
        }
    }

    /** Whether this phone's camera was on when it began to show its screen: it comes back when the showing stops. */
    private var cameraBeforeScreen = false

    /** Puts this phone's screen in the place of its camera picture. False, and nothing changed, if the phone refuses. */
    internal suspend fun showScreen(c: CallState): Boolean {
        val shown = try { media.setScreen(c.callId, true) } catch (e: CancellationException) { throw e } catch (e: Exception) { false }
        if (!shown) return false
        cameraBeforeScreen = c.camera
        if (c.camera) media.setCamera(c.callId, false)   // one picture at a time, and no camera running unseen
        _state.value = c.copy(screen = true, camera = false)
        return true
    }

    /** Stops showing this phone's screen; the camera comes back if it was on before. The state as it is afterwards. */
    internal suspend fun hideScreen(c: CallState): CallState {
        try { media.setScreen(c.callId, false) } catch (e: CancellationException) { throw e } catch (e: Exception) { }
        val back = cameraBeforeScreen
        cameraBeforeScreen = false
        if (back && mediaOpen) media.setCamera(c.callId, true)
        return c.copy(screen = false, camera = back).also { _state.value = it }
    }

    /** For turning the camera on while the screen is shown: the screen goes, and nothing of before comes back. */
    internal suspend fun dropScreen(c: CallState): CallState {
        if (!c.screen) return c
        try { media.setScreen(c.callId, false) } catch (e: CancellationException) { throw e } catch (e: Exception) { }
        cameraBeforeScreen = false
        return c.copy(screen = false).also { _state.value = it }
    }

    override suspend fun onSignal(fromUserId: String, signal: Content.Call, serverTimestamp: Long, backlog: Boolean) {
        val s = signal.sanitized() ?: return
        if (fromUserId == selfUserId) return
        if (s.groupId != null) { lock.withLock { met(s.groupId, listOf(fromUserId)); group.onCall(fromUserId, s) }; return }
        lock.withLock {
            if (s.signal == CallSignal.OFFER) {
                // What waited on the server may be over long ago; the hang-up, if there is one, comes right behind it.
                if (backlog) { if (waiting.size < MAX_WAITING_OFFERS) waiting[s.callId] = Waiting(fromUserId, s, serverTimestamp) }
                else offered(fromUserId, s, emptyList(), clock())
                return
            }
            val c = current
            if (c == null || c.groupId != null || c.callId != s.callId || c.peerUserId != fromUserId) {
                // Not about the call this phone is in. It may be about the one that waits here: its caller gives up,
                // or says more about how to be reached.
                val k = knock
                if (k != null && k.state.groupId == null && k.state.callId == s.callId && k.state.peerUserId == fromUserId) {
                    when (s.signal) {
                        CallSignal.HANGUP -> { dropKnock(); keep(s.callId, fromUserId, false, CallRecord(k.state.video, CallOutcome.MISSED), k.at) }
                        CallSignal.ICE -> if (k.candidates.size < MAX_EARLY_CANDIDATES) k.candidates += s.candidates
                        else -> Unit
                    }
                    return
                }
                // Or: a call that waited on the server was given up by the one who made it.
                val w = waiting[s.callId]
                if (w != null && w.fromUserId == fromUserId) when (s.signal) {
                    CallSignal.HANGUP -> { waiting.remove(s.callId); missed(fromUserId, w.offer, w.serverTimestamp) }
                    // The caller's ways to be reached wait on the server right behind the offer. Without them a call
                    // that still rings once the phone is back could not connect.
                    CallSignal.ICE -> if (w.candidates.size < MAX_EARLY_CANDIDATES) w.candidates += s.candidates
                    else -> Unit
                }
                return
            }
            when (s.signal) {
                CallSignal.OFFER -> Unit
                CallSignal.RINGING -> if (c.outgoing && c.phase == CallPhase.CALLING) _state.value = c.copy(phase = CallPhase.RINGING_THERE)
                CallSignal.ANSWER -> if (c.outgoing && (c.phase == CallPhase.CALLING || c.phase == CallPhase.RINGING_THERE)) {
                    ringJob?.cancel(); ringJob = null
                    _state.value = c.copy(phase = CallPhase.CONNECTING, peerCamera = s.video)
                    try { media.acceptAnswer(c.callId, fromUserId, s.sdp.orEmpty()) } catch (e: CancellationException) { throw e } catch (e: Exception) {
                        signal(fromUserId, CallSignal.HANGUP, c.callId, reason = HangupReason.FAILED); finish(CallEnd.FAILED); return
                    }
                    watchConnecting(c.callId, fromUserId)
                }
                CallSignal.ICE ->
                    if (mediaOpen) media.addCandidates(c.callId, fromUserId, s.candidates)
                    else if (earlyCandidates.size < MAX_EARLY_CANDIDATES) earlyCandidates += s.candidates
                CallSignal.MEDIA -> _state.value = c.copy(peerCamera = s.video, peerScreen = s.screen)
                CallSignal.HANGUP -> finish(when (s.reason) {
                    HangupReason.DECLINED -> CallEnd.DECLINED
                    HangupReason.BUSY -> CallEnd.BUSY
                    HangupReason.FAILED -> CallEnd.FAILED
                    else -> if (c.phase == CallPhase.RINGING_HERE) CallEnd.MISSED else CallEnd.HUNG_UP
                })
            }
        }
    }

    override suspend fun onGroupSignal(fromUserId: String, signal: Content.GroupCall, serverTimestamp: Long, backlog: Boolean) {
        val s = signal.sanitized() ?: return
        if (fromUserId == selfUserId) return
        lock.withLock {
            if (room?.link?.roomId == s.groupId) {
                // Nobody is rung in a room, and news that waited on the server are about a call this phone has long left.
                if (s.kind == Content.GroupCall.RING || backlog) return
                // Only who speaks has shown to have the link: the names they give are just names.
                met(s.groupId, listOf(fromUserId))
            }
            group.onNews(fromUserId, s, serverTimestamp, backlog)
        }
    }

    // Carried through whole: the screen that changed the group may close meanwhile, and a call half left keeps the microphone.
    override suspend fun onGroupChanged(groupId: String) { whole { group.groupChanged(groupId) } }

    override suspend fun onBacklogDone(): Unit = lock.withLock {
        val open = waiting.values.toList()
        waiting.clear()
        for (w in open) {
            if (clock() - w.serverTimestamp > freshRingMs) missed(w.fromUserId, w.offer, w.serverTimestamp)
            else offered(w.fromUserId, w.offer, w.candidates, w.serverTimestamp)
        }
        group.backlogDone()
        // The connection to the server is (back) there: a hand that could not be reported while it was away.
        group.tellHand()
        // In a room: the server may have lost sight of this phone meanwhile, and people came who were not told of it.
        if (room != null) scope.launch { stillInRoom() }
    }

    /** Someone calls this phone, now. */
    private suspend fun offered(fromUserId: String, s: Content.Call, early: List<IceCandidateWire>, at: Long) {
        val c = current
        if (c != null) {
            val mineUnanswered = c.groupId == null && c.outgoing && c.peerUserId == fromUserId && (c.phase == CallPhase.CALLING || c.phase == CallPhase.RINGING_THERE)
            if (!mineUnanswered) {
                // In a call: the new one waits, and its caller hears it ring. One at a time; and while a call still
                // rings here there is nothing to choose between yet.
                if (c.phase != CallPhase.RINGING_HERE && knock == null) {
                    val k = Knock(CallState(s.callId, fromUserId, outgoing = false, video = s.video, phase = CallPhase.RINGING_HERE, startedAt = at), s.sdp, at)
                    k.candidates += early
                    knocks(k)
                    signal(fromUserId, CallSignal.RINGING, s.callId)
                    return
                }
                signal(fromUserId, CallSignal.HANGUP, s.callId, reason = HangupReason.BUSY)
                missed(fromUserId, s, at)
                return
            }
            // Both called each other at the same moment. One call stands — that of the person with the smaller id;
            // the other phone drops its own call without a trace and answers.
            if (selfUserId < fromUserId) return
            ringJob?.cancel(); ringJob = null
            if (mediaOpen) media.close(c.callId)
            mediaOpen = false; earlyCandidates.clear(); earlyCandidates += early
            _state.value = CallState(s.callId, fromUserId, outgoing = false, video = s.video || c.video, phase = CallPhase.RINGING_HERE,
                camera = c.camera, peerCamera = s.video, startedAt = c.startedAt)
            remoteOffer = s.sdp
            answer()
            return
        }
        _state.value = CallState(s.callId, fromUserId, outgoing = false, video = s.video, phase = CallPhase.RINGING_HERE, startedAt = at)
        remoteOffer = s.sdp
        mediaOpen = false; earlyCandidates.clear(); earlyCandidates += early
        signal(fromUserId, CallSignal.RINGING, s.callId)
        // The caller's phone gives up after ringMs and says so. If that never arrives, this phone stops by itself.
        ringJob = after(ringMs + ringMs / 3, { ringJob = null }) {
            val now = current
            if (now?.callId == s.callId && now.phase == CallPhase.RINGING_HERE) finish(CallEnd.MISSED)
        }
    }

    private suspend fun watchConnecting(callId: String, peerUserId: String) {
        connectJob?.cancel()
        connectJob = after(connectMs, { connectJob = null }) {
            val c = current
            if (c?.callId == callId && c.phase == CallPhase.CONNECTING) {
                signal(peerUserId, CallSignal.HANGUP, callId, reason = HangupReason.FAILED)
                finish(CallEnd.FAILED)
            }
        }
    }

    private suspend fun onMedia(e: MediaEvent) {
        val c = current ?: return
        if (c.groupId != null) { group.onMedia(e); return }
        if (c.callId != e.callId || c.peerUserId != e.peerUserId) return
        when (e) {
            is MediaEvent.LocalCandidates -> if (e.candidates.isNotEmpty()) signal(c.peerUserId, CallSignal.ICE, c.callId, candidates = e.candidates)
            is MediaEvent.Connected -> if (c.phase == CallPhase.CONNECTING) {
                connectJob?.cancel(); connectJob = null
                _state.value = c.copy(phase = CallPhase.ACTIVE, connectedAt = clock())
            }
            is MediaEvent.Failed -> if (c.phase == CallPhase.CONNECTING || c.phase == CallPhase.ACTIVE) {
                signal(c.peerUserId, CallSignal.HANGUP, c.callId, reason = HangupReason.FAILED)
                finish(CallEnd.FAILED)
            }
        }
    }

    /** The call is over on this phone: everything is closed and a line is kept for the chat. */
    internal suspend fun finish(end: CallEnd) {
        val c = current ?: return
        ringJob?.cancel(); ringJob = null
        connectJob?.cancel(); connectJob = null
        if (mediaOpen) media.close(c.callId)
        mediaOpen = false; remoteOffer = null; earlyCandidates.clear()
        _state.value = c.copy(phase = CallPhase.ENDED, end = end)
        if (c.groupId != null) { group.finished(c, end); leftRoom(c); ringKnock(); return }
        val outcome = when {
            c.connectedAt != null -> CallOutcome.ANSWERED
            c.outgoing -> when (end) {
                CallEnd.DECLINED -> CallOutcome.DECLINED
                CallEnd.BUSY -> CallOutcome.BUSY
                CallEnd.NO_ANSWER -> CallOutcome.NO_ANSWER
                CallEnd.HUNG_UP -> CallOutcome.CANCELLED
                else -> CallOutcome.FAILED
            }
            else -> when {
                end == CallEnd.DECLINED -> CallOutcome.DECLINED
                end == CallEnd.FAILED -> CallOutcome.FAILED
                // Accepted, and ended before the connection stood: taken, not missed.
                end == CallEnd.HUNG_UP && c.phase == CallPhase.CONNECTING -> CallOutcome.ANSWERED
                else -> CallOutcome.MISSED
            }
        }
        val seconds = c.connectedAt?.let { ((clock() - it) / 1000).coerceIn(0, Int.MAX_VALUE.toLong()).toInt() } ?: 0
        keep(c.callId, c.peerUserId, c.outgoing, CallRecord(c.video, outcome, seconds), c.startedAt)
        ringKnock()
    }

    /** A call that never rang here; [at] is when it was made (it may have waited on the server for hours). */
    private suspend fun missed(fromUserId: String, offer: Content.Call, at: Long) =
        keep(offer.callId, fromUserId, false, CallRecord(offer.video, CallOutcome.MISSED), at)

    private suspend fun keep(callId: String, peerUserId: String, outgoing: Boolean, r: CallRecord, at: Long) {
        try {
            record(ChatMessage(callId, peerUserId, outgoing, r.encode(), at, null, if (outgoing) MsgStatus.SENT else MsgStatus.RECEIVED_READ, MsgKind.CALL))
        } catch (e: CancellationException) { throw e } catch (e: Exception) { }
    }

    internal suspend fun signal(
        toUserId: String, kind: CallSignal, callId: String, video: Boolean = false, sdp: String? = null,
        candidates: List<IceCandidateWire> = emptyList(), reason: HangupReason? = null, groupId: String? = null, screen: Boolean = false,
    ): Boolean = try {
        send(toUserId, Content.Call(UUID.randomUUID().toString(), callId, kind, video, sdp, candidates, reason, clock(), groupId, screen = screen))
    } catch (e: CancellationException) { throw e } catch (e: Exception) { false }

    /**
     * Runs [block] under the lock after [ms]. [forget] clears the variable holding this timer first, so that
     * [finish] — which cancels the timers — does not cancel the very coroutine it runs in.
     */
    internal fun after(ms: Long, forget: () -> Unit, block: suspend () -> Unit): Job = scope.launch {
        delay(ms)
        lock.withLock { forget(); block() }
    }
}
