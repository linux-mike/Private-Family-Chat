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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

/** An offer found waiting on the server only rings if it is at most this old: nobody rings longer than that. */
private const val WAITING_OFFER_MAX_AGE_MS = 60_000L
private const val MAX_EARLY_CANDIDATES = 200
private const val MAX_WAITING_OFFERS = 20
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

    internal val _state = MutableStateFlow<CallState?>(null)
    /** The call this phone is in; after it ends, the ended call until the next one begins or [clear]. */
    val state: StateFlow<CallState?> = _state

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
    suspend fun callGroup(groupId: String, video: Boolean): Boolean = whole { group.start(groupId, video) }

    /** Joins the call that is running in a group. False if there is none (any more), or this phone is in a call. */
    suspend fun joinGroup(groupId: String, video: Boolean? = null): Boolean = whole { group.joinRunning(groupId, video) }

    /** Answers the call that is ringing here. */
    suspend fun accept(): Unit = whole { if (current?.groupId != null) group.accept() else answer() }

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
        if (c?.groupId != null) group.decline()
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
            _state.value = c.copy(camera = on)
            if (mediaOpen) media.setCamera(c.callId, on)
            if (c.phase != CallPhase.RINGING_HERE) signal(c.peerUserId, CallSignal.MEDIA, c.callId, video = on)
        }
    }

    override suspend fun onSignal(fromUserId: String, signal: Content.Call, serverTimestamp: Long, backlog: Boolean) {
        val s = signal.sanitized() ?: return
        if (fromUserId == selfUserId) return
        if (s.groupId != null) { lock.withLock { group.onCall(fromUserId, s) }; return }
        lock.withLock {
            if (s.signal == CallSignal.OFFER) {
                // What waited on the server may be over long ago; the hang-up, if there is one, comes right behind it.
                if (backlog) { if (waiting.size < MAX_WAITING_OFFERS) waiting[s.callId] = Waiting(fromUserId, s, serverTimestamp) }
                else offered(fromUserId, s, emptyList(), clock())
                return
            }
            val c = current
            if (c == null || c.groupId != null || c.callId != s.callId || c.peerUserId != fromUserId) {
                // Not about the call this phone is in. The only thing it can still mean: a call that waited on the
                // server was given up by the one who made it.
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
                CallSignal.MEDIA -> _state.value = c.copy(peerCamera = s.video)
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
        lock.withLock { group.onNews(fromUserId, s, serverTimestamp, backlog) }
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
    }

    /** Someone calls this phone, now. */
    private suspend fun offered(fromUserId: String, s: Content.Call, early: List<IceCandidateWire>, at: Long) {
        val c = current
        if (c != null) {
            val mineUnanswered = c.groupId == null && c.outgoing && c.peerUserId == fromUserId && (c.phase == CallPhase.CALLING || c.phase == CallPhase.RINGING_THERE)
            if (!mineUnanswered) {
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
        if (c.groupId != null) { group.finished(c, end); return }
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
        candidates: List<IceCandidateWire> = emptyList(), reason: HangupReason? = null, groupId: String? = null,
    ): Boolean = try {
        send(toUserId, Content.Call(UUID.randomUUID().toString(), callId, kind, video, sdp, candidates, reason, clock(), groupId))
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
