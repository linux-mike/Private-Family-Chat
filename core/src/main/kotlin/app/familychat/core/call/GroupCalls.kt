package app.familychat.core.call

import app.familychat.core.msg.ChatMessage
import app.familychat.core.msg.MsgKind
import app.familychat.core.msg.MsgStatus
import app.familychat.protocol.CallLink
import app.familychat.protocol.CallSignal
import app.familychat.protocol.RoomPresence
import app.familychat.protocol.Content
import app.familychat.protocol.HangupReason
import app.familychat.protocol.groupChatId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.UUID

/** A call nobody has said anything about for this long is forgotten: its last phone may have died without a word. */
private const val ONGOING_MAX_AGE_MS = 12 * 3600_000L
private const val MAX_WAITING_RINGS = 20
private val ID = Regex("[0-9a-fA-F-]{36}")

/**
 * Calls of a whole group. Nobody is in charge of such a call: every phone that is in it says so to the whole group
 * ("ring", "join", "leave" — [Content.GroupCall]), and every two phones that are in it make one connection with each
 * other, offered by the one with the smaller member id ([Content.Call] signals that carry the group's id).
 *
 * Every function here runs under [CallEngine]'s lock. Nothing is believed that does not come from a member of the
 * group, and what a member says about others ("these are in the call") only decides whom this phone tries to reach:
 * who is really in the call is who answers.
 */
internal class GroupCalls(private val e: CallEngine) {
    private val _ongoing = MutableStateFlow<Map<String, GroupCallInfo>>(emptyMap())
    val ongoing: StateFlow<Map<String, GroupCallInfo>> = _ongoing

    /** The connection to one person in the call this phone is in. */
    private class Leg(val offering: Boolean) {
        /** Both descriptions are exchanged. */
        var described = false
        var connected = false
        /** What this person was last told about this phone's hand (it starts down). */
        var handTold = false
        var timer: Job? = null
    }
    private val legs = LinkedHashMap<String, Leg>()
    private class Rung(val from: String, val news: Content.GroupCall, val at: Long)
    /** Rings that had been waiting on the server: whether they still ring is decided once all of it is here. */
    private val waiting = LinkedHashMap<String, Rung>()
    /** About to tell the group that the call goes on (see [sayStillOn]). */
    private var stillOn: Job? = null
    private val self get() = e.selfUserId

    // ---- what is known about the calls running in this phone's groups

    private fun known(groupId: String): GroupCallInfo? {
        val now = e.clock()
        if (_ongoing.value.values.any { now - it.at > ONGOING_MAX_AGE_MS }) _ongoing.value = _ongoing.value.filterValues { now - it.at <= ONGOING_MAX_AGE_MS }
        return _ongoing.value[groupId]
    }
    private fun keep(info: GroupCallInfo) { _ongoing.value = _ongoing.value + (info.groupId to info) }
    private fun forget(groupId: String, callId: String) {
        if (_ongoing.value[groupId]?.callId == callId) _ongoing.value = _ongoing.value - groupId
        // A call that is over waits on no phone.
        if (e.knock?.state?.callId == callId) e.dropKnock()
    }

    /** The others in the call this phone is in, as far as there is a connection to them (standing or being made). */
    fun others(): List<String> = legs.keys.toList()
    /**
     * Whether that person is in the call with this phone: the connection stands or is at least agreed on. Someone who
     * only said "I am coming in" is not — their emoji and hand would be those of a person nobody hears.
     */
    fun connectedTo(userId: String): Boolean = legs[userId]?.let { it.described || it.connected } == true
    fun hand(userId: String, up: Boolean) { if (connectedTo(userId)) member(userId) { it.copy(hand = up) } }

    /** Tells everyone connected who does not know it yet whether this phone's hand is up. */
    suspend fun tellHand() {
        val c = e.current ?: return
        if (c.groupId == null || c.over) return
        for ((p, leg) in legs.toList()) {
            if (!leg.connected || leg.handTold == c.hand) continue
            if (e.extra(p, Content.Change.CALL_HAND, c, if (c.hand) "1" else "") && legs[p] === leg) leg.handTold = c.hand
        }
    }

    /** The group's call [c] waited while this phone was in another call, which is over: it rings now, if it still runs. */
    fun ringWaiting(c: CallState) {
        val info = known(c.groupId ?: return)
        if (info?.callId == c.callId && (info.members - self).isNotEmpty()) ringHere(c)
    }
    /** Changes who is in the call [callId] of a group; a call nobody is in is over. */
    private fun people(groupId: String, callId: String, change: (Set<String>) -> Set<String>) {
        val info = _ongoing.value[groupId]?.takeIf { it.callId == callId } ?: return
        val now = change(info.members)
        if (now.isEmpty()) forget(groupId, callId) else keep(info.copy(members = now))
    }

    // ---- the others, as the call screen shows them

    private fun member(userId: String, change: (CallMember) -> CallMember) {
        val c = e.current ?: return
        val had = c.members.any { it.userId == userId }
        e._state.value = c.copy(members = if (had) c.members.map { if (it.userId == userId) change(it) else it } else c.members + change(CallMember(userId)))
    }
    private fun noMember(userId: String) { val c = e.current ?: return; e._state.value = c.copy(members = c.members.filterNot { it.userId == userId }) }

    // ---- telling the group

    private suspend fun news(to: String, kind: String, callId: String, groupId: String, video: Boolean, members: Collection<String>, entering: Boolean = false): Boolean = try {
        e.sendGroup(to, Content.GroupCall(UUID.randomUUID().toString(), callId, groupId, kind, video, members.toList(), e.clock(), entering))
    } catch (x: CancellationException) { throw x } catch (x: Exception) { false }

    /** Tells every other member of the call's group. True if at least one could be told. */
    private suspend fun tellGroup(kind: String, c: CallState, video: Boolean, members: Collection<String>, entering: Boolean = false): Boolean {
        val groupId = c.groupId ?: return false
        var any = false
        for (p in e.people(groupId).orEmpty()) if (p != self) any = news(p, kind, c.callId, groupId, video, members, entering) || any
        return any
    }

    private suspend fun open(c: CallState): Boolean {
        e.mediaOpen = true
        return try { e.media.startLocal(c.callId, c.camera); true } catch (x: CancellationException) { throw x } catch (x: Exception) { false }
    }

    // ---- what the person does

    /** Calls the group, or joins the call that is running in it. */
    /**
     * Calls the group, or joins the call that is running in it. [ring]: whose phones ring (null: everyone's). The
     * others are only told that the call is running: they can join it, and it is no missed call for them.
     */
    suspend fun start(groupId: String, video: Boolean, ring: Set<String>? = null): Boolean {
        if (e.current != null) return false
        val people = e.people(groupId) ?: return false
        if (self !in people || people.size < 2) return false
        if (joinRunning(groupId, video)) return true
        val others = people.filter { it != self }
        val rung = if (ring == null) others.toSet() else others.filter { it in ring }.toSet()
        if (rung.isEmpty()) return false
        val c = CallState(UUID.randomUUID().toString(), self, outgoing = true, video = video, phase = CallPhase.CALLING, startedAt = e.clock(), groupId = groupId)
        e._state.value = c
        if (!open(c)) { e.finish(CallEnd.FAILED); return true }
        keep(GroupCallInfo(c.callId, groupId, video, self, setOf(self), c.startedAt))
        var told = false
        for (p in others) told = news(p, if (p in rung) Content.GroupCall.RING else Content.GroupCall.JOIN, c.callId, groupId, video, listOf(self)) || told
        if (!told) { e.finish(CallEnd.FAILED); return true }
        e.ringJob = e.after(e.ringMs, { e.ringJob = null }) {
            val now = e.current
            if (now?.callId == c.callId && now.phase == CallPhase.CALLING) {
                tellGroup(Content.GroupCall.LEAVE, now, false, emptyList())
                e.finish(CallEnd.NO_ANSWER)
            }
        }
        return true
    }

    // ---- a call link's room

    /**
     * Goes into the room of a call link. The server says which call runs there and who is in it; this phone tells
     * those people that it comes in, and they connect as in a group's call. If nobody is there it waits.
     */
    suspend fun enterRoom(link: CallLink, camera: Boolean): RoomEntry {
        if (e.current != null) return RoomEntry.IN_A_CALL
        // A link that names one of this phone's groups as its room is no call link: its call would pass for the group's.
        if (!ID.matches(link.roomId) || e.groupMembers(link.roomId) != null) return RoomEntry.NOT_A_ROOM
        val here = try { e.enterRoom(link.key(), UUID.randomUUID().toString(), link.proof(self)) }
            catch (x: CancellationException) { throw x } catch (x: RoomFull) { return RoomEntry.FULL } catch (x: Exception) { null }
        if (here == null || !ID.matches(here.callId)) return RoomEntry.NO_SERVER
        val others = e.listed(link, here).filter { ID.matches(it) }
        if (others.size >= e.groupCallMax) {
            try { e.leaveRoom(link.key()) } catch (x: CancellationException) { throw x } catch (x: Exception) { }
            return RoomEntry.FULL
        }
        val room = CallEngine.Room(link)
        e.room = room
        e.met(link.roomId, others)
        val now = e.clock()
        if (others.isEmpty()) {
            val c = CallState(here.callId, self, outgoing = true, video = link.video, phase = CallPhase.CALLING, camera = camera, startedAt = now, groupId = link.roomId, room = true)
            e._state.value = c
            if (!open(c)) { e.finish(CallEnd.FAILED); return RoomEntry.IN }
            waitAlone(c)
        } else {
            keep(GroupCallInfo(here.callId, link.roomId, link.video, others.first(), others.toSet(), now))
            e._state.value = CallState(here.callId, others.first(), outgoing = false, video = link.video, phase = CallPhase.CONNECTING, camera = camera,
                startedAt = now, groupId = link.roomId, room = true)
            join()
        }
        return RoomEntry.IN
    }

    /** Alone in the room: this phone waits for whoever comes with the link, for a while. */
    private fun waitAlone(c: CallState) {
        val groupId = c.groupId ?: return
        e.ringJob?.cancel()
        e._state.value = c.copy(peerUserId = self, outgoing = true, phase = CallPhase.CALLING, members = emptyList())
        keep(GroupCallInfo(c.callId, groupId, c.video, self, setOf(self), e.clock()))
        e.ringJob = e.after(e.roomWaitMs, { e.ringJob = null }) {
            val now = e.current
            if (now?.callId == c.callId && now.phase == CallPhase.CALLING) e.finish(CallEnd.NO_ANSWER)
        }
    }

    /**
     * The server's word on the room this phone is in. Whoever is listed and not connected to this phone was not told
     * of it (or it of them): they are told now, and connect as if they had just heard that this phone came in.
     */
    suspend fun roomSeen(here: RoomPresence) {
        val c = e.current ?: return
        val groupId = c.groupId ?: return
        if (!c.room || c.phase == CallPhase.RINGING_HERE) return
        val link = e.room?.link ?: return
        val others = e.listed(link, here).filter { ID.matches(it) }
        e.met(groupId, others)
        if (here.callId != c.callId && legs.isEmpty()) {
            // The room's call is another one than the call this phone waits in alone: it goes into that one.
            if (c.phase == CallPhase.CALLING && others.isNotEmpty() && ID.matches(here.callId)) {
                e.ringJob?.cancel(); e.ringJob = null
                if (e.mediaOpen) e.media.close(c.callId)
                e.mediaOpen = false
                forget(groupId, c.callId)
                keep(GroupCallInfo(here.callId, groupId, c.video, others.first(), others.toSet(), e.clock()))
                e._state.value = c.copy(callId = here.callId, peerUserId = others.first(), outgoing = false, phase = CallPhase.CONNECTING, members = emptyList())
                join()
            }
            return
        }
        for (p in others) if (!legs.containsKey(p)) news(p, Content.GroupCall.JOIN, c.callId, groupId, c.camera || c.screen, legs.keys + self)
    }

    /** This phone has left the room: what it knew of the room's call is forgotten with it. */
    fun forgetRoom(roomId: String) { _ongoing.value = _ongoing.value - roomId }

    /** Joins the call that is running in the group; [video]: with the camera on (null: as the call was started). */
    suspend fun joinRunning(groupId: String, video: Boolean?): Boolean {
        if (e.current != null) return false
        val people = e.people(groupId) ?: return false
        if (self !in people) return false
        val info = known(groupId) ?: return false
        if ((info.members - self).none { it in people }) return false
        // Straight to "connecting": a phone that joins by itself does not ring, not for an instant.
        e._state.value = CallState(info.callId, info.startedBy, outgoing = info.startedBy == self, video = info.video, phase = CallPhase.CONNECTING,
            camera = video ?: info.video, startedAt = e.clock(), groupId = groupId)
        join()
        return true
    }

    suspend fun accept() { if (e.current?.phase == CallPhase.RINGING_HERE) join() }

    /** Nobody is told: the call goes on for the others, and this phone can still join it. */
    suspend fun decline() { if (e.current?.phase == CallPhase.RINGING_HERE) e.finish(CallEnd.DECLINED) }

    suspend fun leave() {
        val c = e.current ?: return
        if (c.phase == CallPhase.RINGING_HERE) { e.finish(CallEnd.DECLINED); return }
        tellGroup(Content.GroupCall.LEAVE, c, false, legs.keys.toList())   // nobody left: the call is over, and ringing phones stop
        e.finish(CallEnd.HUNG_UP)
    }

    suspend fun setCamera(on: Boolean) {
        val c = e.current ?: return
        if (c.camera == on) return
        e._state.value = e.dropScreen(c).copy(camera = on)
        if (e.mediaOpen) e.media.setCamera(c.callId, on)
        for (p in legs.keys.toList()) e.signal(p, CallSignal.MEDIA, c.callId, video = on, groupId = c.groupId)
    }

    /** Shows this phone's screen to everyone in the call, or stops; see [CallEngine.setScreen]. */
    suspend fun setScreen(on: Boolean): Boolean {
        val c = e.current ?: return !on
        if (c.screen == on) return true
        // Only with someone there to see it: who comes in later is told with the connection.
        if (on && (c.phase != CallPhase.ACTIVE || !e.mediaOpen || !e.showScreen(c))) return false
        val now = if (on) e.current ?: return false else e.hideScreen(c)
        for (p in legs.keys.toList()) e.signal(p, CallSignal.MEDIA, c.callId, video = now.camera || now.screen, groupId = c.groupId, screen = now.screen)
        return true
    }

    /** Goes into the call the state names (it rang here and was accepted, or was just chosen to be joined). */
    private suspend fun join() {
        val c = e.current ?: return
        val groupId = c.groupId ?: return
        e.ringJob?.cancel(); e.ringJob = null
        val people = e.people(groupId).orEmpty()
        val info = known(groupId)?.takeIf { it.callId == c.callId }
        val others = info?.members.orEmpty().filter { it != self && it in people }.toSet()
        if (info == null || others.isEmpty()) { e.finish(CallEnd.HUNG_UP); return }   // it ended a moment ago
        if (others.size >= e.groupCallMax) { e.finish(CallEnd.BUSY); return }         // full
        if (c.phase != CallPhase.CONNECTING) e._state.value = c.copy(phase = CallPhase.CONNECTING)
        if (!open(c)) { e.finish(CallEnd.FAILED); return }
        keep(info.copy(members = info.members + self))
        tellGroup(Content.GroupCall.JOIN, c, c.camera || c.screen, others + self, entering = true)
        for (p in others) connect(p, knowsMe = true)
    }

    // ---- connections

    private fun newLeg(p: String, offering: Boolean): Leg {
        val leg = Leg(offering)
        legs[p] = leg
        member(p) { it }
        // Someone said to be in the call who cannot be reached is not in it for this phone.
        leg.timer = e.after(e.connectMs, { leg.timer = null }) { if (legs[p] === leg && !leg.connected) drop(p, tell = true) }
        return leg
    }

    /**
     * Sees to it that there is a connection to [p], who is in the call: the one with the smaller id offers it.
     * [knowsMe]: whether [p] knows that this phone is in the call — if not, and [p] is the one to offer, it is told.
     */
    private suspend fun connect(p: String, knowsMe: Boolean) {
        val c = e.current ?: return
        val groupId = c.groupId ?: return
        if (p == self || legs.containsKey(p)) return
        if (legs.size >= e.groupCallMax - 1) { e.signal(p, CallSignal.HANGUP, c.callId, reason = HangupReason.BUSY, groupId = groupId); return }
        val leg = newLeg(p, offering = self < p)
        if (leg.offering) {
            val sdp = try { e.media.createOffer(c.callId, p, c.camera) } catch (x: CancellationException) { throw x } catch (x: Exception) { drop(p, tell = false); return }
            val now = e.current ?: c
            if (!e.signal(p, CallSignal.OFFER, c.callId, video = now.camera || now.screen, sdp = sdp, groupId = groupId, screen = now.screen)) drop(p, tell = false)
        } else if (!knowsMe) news(p, Content.GroupCall.JOIN, c.callId, groupId, c.camera || c.screen, legs.keys + self)
    }

    /** The connection to [p] is given up; [tell]: say so to [p], who may be waiting for it. */
    private suspend fun drop(p: String, tell: Boolean) {
        val c = e.current ?: return
        val groupId = c.groupId ?: return
        people(groupId, c.callId) { it - p }
        val leg = legs.remove(p) ?: return
        leg.timer?.cancel(); leg.timer = null
        e.media.closePeer(c.callId, p)
        if (tell) e.signal(p, CallSignal.HANGUP, c.callId, reason = HangupReason.FAILED, groupId = groupId)
        noMember(p)
        // The last other person is gone: the call is over for this phone too.
        val now = e.current ?: return
        if (legs.isEmpty() && now.phase != CallPhase.CALLING && now.phase != CallPhase.RINGING_HERE) {
            // In a room, nobody was reached yet: whoever the server listed is gone (a phone that died without a
            // word is listed for a moment longer). This phone waits, like the first one in a room.
            if (now.room && now.connectedAt == null) { waitAlone(now); return }
            tellGroup(Content.GroupCall.LEAVE, now, false, emptyList())
            e.finish(if (now.connectedAt != null) CallEnd.HUNG_UP else CallEnd.FAILED)
        }
    }

    // ---- what arrives

    /** A member says: a call rings / I am in / I left. */
    suspend fun onNews(from: String, s: Content.GroupCall, serverTimestamp: Long, backlog: Boolean) {
        val people = e.people(s.groupId) ?: return
        if (self !in people || from !in people) return
        val c = e.current
        val sameGroup = c != null && c.groupId == s.groupId
        val mine = sameGroup && c?.callId == s.callId
        val known = known(s.groupId)
        when (s.kind) {
            Content.GroupCall.RING -> {
                if (mine) return
                if (sameGroup && c != null) {
                    // This phone is in another call of the same group. One that is under way stands. Two that were
                    // started at the same moment: the call with the smaller id stands (see ring()).
                    val unanswered = c.phase == CallPhase.CALLING || c.phase == CallPhase.RINGING_HERE
                    if (!unanswered) {
                        // Whoever rings the group does not know that a call is running in it (its phone was restarted,
                        // or it has just come into the group): it is told, and goes into this one instead.
                        if (!c.over && legs.isNotEmpty()) news(from, Content.GroupCall.JOIN, c.callId, s.groupId, c.camera || c.screen, legs.keys + self)
                        return
                    }
                    if (s.callId > c.callId) return
                } else if (known != null && known.callId != s.callId && known.members.size <= 1 && known.callId < s.callId && e.clock() - known.at < e.ringMs) return
                keep(GroupCallInfo(s.callId, s.groupId, s.video, from, s.members.filter { it in people && it != self }.toSet() + from, if (backlog) serverTimestamp else e.clock()))
                if (backlog) { if (waiting.size < MAX_WAITING_RINGS) waiting[s.callId] = Rung(from, s, serverTimestamp) }
                else ring(from, s, e.clock())
            }
            Content.GroupCall.JOIN -> {
                if (sameGroup && !mine) {
                    // This phone is in another call of the group. If that is its own call and nobody has answered it,
                    // while people are talking in this one: its own is given up, and it goes into theirs.
                    // News that had waited on the server is only believed while fresh: that call may be long over.
                    if (c != null && c.outgoing && c.phase == CallPhase.CALLING && (!backlog || e.clock() - serverTimestamp <= e.freshRingMs)) {
                        keep(GroupCallInfo(s.callId, s.groupId, s.video, from, s.members.filter { it in people && it != self }.toSet() + from, e.clock()))
                        giveUpFor(c, s.callId, from, s.video)
                    }
                    return
                }
                if (known?.callId == s.callId) keep(known.copy(members = known.members + from))
                else keep(GroupCallInfo(s.callId, s.groupId, s.video, from, s.members.filter { it in people && it != self }.toSet() + from, if (backlog) serverTimestamp else e.clock()))
                if (mine && c != null && c.phase != CallPhase.RINGING_HERE) {
                    if (c.phase == CallPhase.CALLING) { e.ringJob?.cancel(); e.ringJob = null; e._state.value = c.copy(phase = CallPhase.CONNECTING) }
                    // Coming in anew: a connection this phone still holds to that person is from before, and dead.
                    if (s.entering) legs[from]?.let { old -> if (old.described || old.connected) renew(from) }
                    connect(from, knowsMe = self in s.members)
                    member(from) { it.copy(camera = s.video, screen = it.screen && s.video) }
                }
            }
            Content.GroupCall.LEAVE -> {
                if (mine && c != null && c.phase != CallPhase.RINGING_HERE) {
                    drop(from, tell = false)
                    // "The call is over", says someone who lost every connection (or who was never in it) — while this
                    // phone is still talking. The group is told that the call goes on.
                    if (s.members.isEmpty()) sayStillOn(s.callId)
                    return
                }
                if (known?.callId != s.callId) return
                if (s.members.isEmpty()) forget(s.groupId, s.callId) else people(s.groupId, s.callId) { it - from }
                // Nobody is left in the call that rings here.
                if (mine && _ongoing.value[s.groupId]?.callId != s.callId) e.finish(CallEnd.MISSED)
            }
        }
    }

    /**
     * Tells the group that the call [callId] goes on, if this phone is still in it with someone. A moment later, so
     * that it is heard after the "it is over" it answers, by everyone.
     */
    private fun sayStillOn(callId: String) {
        if (stillOn != null) return
        stillOn = e.after(e.stillOnMs, { stillOn = null }) {
            val now = e.current
            if (now != null && now.callId == callId && !now.over && legs.isNotEmpty()) tellGroup(Content.GroupCall.JOIN, now, now.camera || now.screen, legs.keys + self)
        }
    }

    /** A group's call rings on this phone, now. */
    private suspend fun ring(from: String, s: Content.GroupCall, at: Long) {
        val c = e.current
        if (c != null && c.groupId == s.groupId && c.callId != s.callId && (c.phase == CallPhase.CALLING || c.phase == CallPhase.RINGING_HERE)) {
            // Two calls in one group at the same moment, and this one stands (onNews compared them).
            if (c.phase == CallPhase.RINGING_HERE) {
                ringHere(c.copy(callId = s.callId, peerUserId = from, video = s.video, camera = s.video))
                return
            }
            // This phone started the other one and nobody has joined it: it is given up without a trace, and this
            // phone goes into the one that stands.
            giveUpFor(c, s.callId, from, s.video)
            return
        }
        if (c != null) {
            // In a call: it does not ring. It is listed as missed (taking it later puts that right), and waits
            // here if nothing else does.
            missed(from, s, at)
            if (c.phase != CallPhase.RINGING_HERE && e.knock == null)
                e.knocks(CallEngine.Knock(CallState(s.callId, from, outgoing = false, video = s.video, phase = CallPhase.RINGING_HERE, startedAt = at, groupId = s.groupId), null, at))
            return
        }
        ringHere(CallState(s.callId, from, outgoing = false, video = s.video, phase = CallPhase.RINGING_HERE, startedAt = at, groupId = s.groupId))
    }

    /** This phone's own call [c], which nobody has answered, is dropped without a trace for the call [callId] of the same group. */
    private suspend fun giveUpFor(c: CallState, callId: String, starter: String, video: Boolean) {
        tellGroup(Content.GroupCall.LEAVE, c, false, emptyList())
        e.ringJob?.cancel(); e.ringJob = null
        if (e.mediaOpen) e.media.close(c.callId)
        e.mediaOpen = false
        for (l in legs.values) l.timer?.cancel()
        legs.clear()
        e._state.value = CallState(callId, starter, outgoing = false, video = video || c.video, phase = CallPhase.CONNECTING,
            camera = c.camera, startedAt = c.startedAt, groupId = c.groupId, room = c.room)
        join()
    }

    /** The connection to [p] is closed to be made anew; the call goes on meanwhile, also if it was the only one. */
    private fun renew(p: String) {
        val c = e.current ?: return
        val leg = legs.remove(p) ?: return
        leg.timer?.cancel(); leg.timer = null
        e.media.closePeer(c.callId, p)
        // Whoever comes in anew comes with the hand down.
        member(p) { it.copy(connected = false, hand = false) }
    }

    /** Who is in the group has changed: nobody who is not in it stays in its call, this phone included. */
    suspend fun groupChanged(groupId: String) {
        val people = e.people(groupId)
        val c = e.current?.takeIf { it.groupId == groupId && !it.over }
        if (people == null || self !in people) {
            if (c != null) {
                if (c.phase != CallPhase.RINGING_HERE) for (p in legs.keys.toList()) e.signal(p, CallSignal.HANGUP, c.callId, reason = HangupReason.ENDED, groupId = groupId)
                e.finish(if (c.phase == CallPhase.RINGING_HERE) CallEnd.MISSED else CallEnd.HUNG_UP)
            }
            _ongoing.value[groupId]?.let { forget(groupId, it.callId) }
            return
        }
        if (c != null) for (p in legs.keys.toList()) if (p !in people) drop(p, tell = true)
        _ongoing.value[groupId]?.let { info -> people(groupId, info.callId) { it.filter { m -> m in people }.toSet() } }
        // It rings here, and whoever rang (nobody else is in it yet) is out of the group: there is no call to answer.
        if (c != null && c.phase == CallPhase.RINGING_HERE && _ongoing.value[groupId]?.callId != c.callId) e.finish(CallEnd.MISSED)
    }

    private fun ringHere(c: CallState) {
        e.ringJob?.cancel()
        e._state.value = c
        // Whoever started it gives up after ringMs and says so. If that never arrives, this phone stops by itself.
        e.ringJob = e.after(e.ringMs + e.ringMs / 3, { e.ringJob = null }) {
            val now = e.current
            if (now?.callId == c.callId && now.phase == CallPhase.RINGING_HERE) e.finish(CallEnd.MISSED)
        }
    }

    suspend fun backlogDone() {
        val open = waiting.values.toList()
        waiting.clear()
        for (w in open) {
            val running = known(w.news.groupId)?.callId == w.news.callId
            if (!running || e.clock() - w.at > e.freshRingMs) missed(w.from, w.news, w.at) else ring(w.from, w.news, w.at)
        }
    }

    /** A signal about one connection of a group's call. */
    suspend fun onCall(from: String, s: Content.Call) {
        val groupId = s.groupId ?: return
        val people = e.people(groupId) ?: return
        if (self !in people || from !in people) return
        val c = e.current
        if (c == null || c.groupId != groupId || c.callId != s.callId || c.phase == CallPhase.RINGING_HERE) {
            // This phone is not in that call (any more): whoever tries to connect is told, so that they do not wait.
            if (s.signal == CallSignal.OFFER) e.signal(from, CallSignal.HANGUP, s.callId, reason = HangupReason.ENDED, groupId = groupId)
            return
        }
        when (s.signal) {
            CallSignal.OFFER -> {
                var leg = legs[from]
                if (leg != null && (leg.described || leg.connected)) return
                if (leg != null && leg.offering) {
                    if (self < from) return   // both offered: this phone's offer stands
                    leg.timer?.cancel(); legs.remove(from); e.media.closePeer(c.callId, from); leg = null
                }
                if (leg == null) {
                    if (legs.size >= e.groupCallMax - 1) { e.signal(from, CallSignal.HANGUP, c.callId, reason = HangupReason.BUSY, groupId = groupId); return }
                    leg = newLeg(from, offering = false)
                }
                if (c.phase == CallPhase.CALLING) { e.ringJob?.cancel(); e.ringJob = null; e.current?.let { e._state.value = it.copy(phase = CallPhase.CONNECTING) } }
                leg.described = true
                member(from) { it.copy(camera = s.video, screen = s.screen) }
                people(groupId, c.callId) { it + from }
                val sdp = try { e.media.acceptOffer(c.callId, from, s.sdp.orEmpty(), c.camera) } catch (x: CancellationException) { throw x } catch (x: Exception) { drop(from, tell = true); return }
                val now = e.current ?: c
                if (!e.signal(from, CallSignal.ANSWER, c.callId, video = now.camera || now.screen, sdp = sdp, groupId = groupId, screen = now.screen)) drop(from, tell = false)
            }
            CallSignal.ANSWER -> {
                val leg = legs[from] ?: return
                if (!leg.offering || leg.described) return
                leg.described = true
                member(from) { it.copy(camera = s.video, screen = s.screen) }
                try { e.media.acceptAnswer(c.callId, from, s.sdp.orEmpty()) } catch (x: CancellationException) { throw x } catch (x: Exception) { drop(from, tell = true) }
            }
            CallSignal.ICE -> { val leg = legs[from] ?: return; if (leg.offering || leg.described) e.media.addCandidates(c.callId, from, s.candidates) }
            CallSignal.MEDIA -> if (legs.containsKey(from)) member(from) { it.copy(camera = s.video, screen = s.screen) }
            CallSignal.HANGUP -> drop(from, tell = false)   // not in the call, full, or the connection failed on their side
            CallSignal.RINGING -> Unit
        }
    }

    suspend fun onMedia(ev: MediaEvent) {
        val c = e.current ?: return
        if (ev.callId != c.callId) return
        val leg = legs[ev.peerUserId] ?: return
        when (ev) {
            is MediaEvent.LocalCandidates -> if (ev.candidates.isNotEmpty()) e.signal(ev.peerUserId, CallSignal.ICE, c.callId, candidates = ev.candidates, groupId = c.groupId)
            // Only a connection whose descriptions are exchanged can stand or fail: anything earlier is left over
            // from a connection to the same person that was closed to be made anew.
            is MediaEvent.Connected -> if (leg.described && !leg.connected) {
                leg.connected = true
                leg.timer?.cancel(); leg.timer = null
                member(ev.peerUserId) { it.copy(connected = true) }
                val now = e.current ?: return
                if (now.connectedAt == null) e._state.value = now.copy(phase = CallPhase.ACTIVE, connectedAt = e.clock())
                // Whoever comes later (or comes back) sees a hand that is up.
                tellHand()
            }
            is MediaEvent.Failed -> if (leg.described) drop(ev.peerUserId, tell = true)
        }
    }

    // ---- afterwards

    /** The call is over on this phone (the engine has closed sound and picture): the rest is put away and a line is kept. */
    suspend fun finished(c: CallState, end: CallEnd) {
        for (l in legs.values) l.timer?.cancel()
        legs.clear()
        stillOn?.cancel(); stillOn = null
        val groupId = c.groupId ?: return
        people(groupId, c.callId) { it - self }
        val wasIn = c.connectedAt != null
        val outcome = when {
            wasIn -> CallOutcome.ANSWERED
            c.outgoing -> when (end) {
                CallEnd.NO_ANSWER -> CallOutcome.NO_ANSWER
                CallEnd.HUNG_UP -> CallOutcome.CANCELLED
                else -> CallOutcome.FAILED
            }
            else -> when {
                end == CallEnd.DECLINED -> CallOutcome.DECLINED
                // Could not get in — no connection, or the call was full: tried, not missed.
                end == CallEnd.FAILED || end == CallEnd.BUSY -> CallOutcome.FAILED
                // Accepted, and ended before anyone was heard: taken, not missed.
                end == CallEnd.HUNG_UP && c.phase == CallPhase.CONNECTING -> CallOutcome.ANSWERED
                else -> CallOutcome.MISSED
            }
        }
        val seconds = c.connectedAt?.let { ((e.clock() - it) / 1000).coerceIn(0, Int.MAX_VALUE.toLong()).toInt() } ?: 0
        val line = ChatMessage(c.callId, groupChatId(groupId), c.outgoing, CallRecord(c.video, outcome, seconds, link = c.room).encode(), c.startedAt, null,
            if (c.outgoing) MsgStatus.SENT else MsgStatus.RECEIVED_READ, MsgKind.CALL, senderUserId = if (c.outgoing) null else c.peerUserId)
        // A call first missed or declined and then joined after all keeps one line, and it says that it was taken.
        try { if (outcome == CallOutcome.ANSWERED) e.replace(line) else e.record(line) } catch (x: CancellationException) { throw x } catch (x: Exception) { }
    }

    /** A group's call that did not ring here; [at] is when it was made. */
    private suspend fun missed(from: String, s: Content.GroupCall, at: Long) {
        try {
            e.record(ChatMessage(s.callId, groupChatId(s.groupId), false, CallRecord(s.video, CallOutcome.MISSED).encode(), at, null,
                MsgStatus.RECEIVED_READ, MsgKind.CALL, senderUserId = from))
        } catch (x: CancellationException) { throw x } catch (x: Exception) { }
    }
}
