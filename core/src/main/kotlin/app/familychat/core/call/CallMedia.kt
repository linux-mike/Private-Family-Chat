package app.familychat.core.call

import app.familychat.protocol.IceCandidateWire
import kotlinx.coroutines.flow.SharedFlow

/**
 * The sound-and-picture side of a call, one connection per call and person. The app implements it with WebRTC; the
 * call logic ([CallEngine]) only arranges who talks to whom.
 */
interface CallMedia {
    /** Opens this phone's side of a new call and describes it for the other phone. */
    suspend fun createOffer(callId: String, peerUserId: String, video: Boolean): String
    /** Opens this phone's side of a call the other phone described, and describes it in return. */
    suspend fun acceptOffer(callId: String, peerUserId: String, sdp: String, video: Boolean): String
    suspend fun acceptAnswer(callId: String, peerUserId: String, sdp: String)
    /** Ways to reach the other phone, as it reported them. */
    fun addCandidates(callId: String, peerUserId: String, candidates: List<IceCandidateWire>)
    fun setCamera(callId: String, on: Boolean)
    /**
     * Sends this phone's screen in place of its camera picture, or stops doing so. False if the screen cannot be
     * shown: the owner has not allowed it, or the phone refuses.
     */
    suspend fun setScreen(callId: String, on: Boolean): Boolean = false
    /**
     * Opens microphone (and camera) for a call before there is anyone to connect to: a group call starts that way.
     * The connections follow with [createOffer] / [acceptOffer], one per person.
     */
    suspend fun startLocal(callId: String, video: Boolean) {}
    /** Ends the connection to one person of a group call; the call itself goes on. */
    fun closePeer(callId: String, peerUserId: String) {}
    /** Ends everything of that call on this phone: connections, microphone, camera. Safe to call twice. */
    fun close(callId: String)
    val events: SharedFlow<MediaEvent>
}

sealed interface MediaEvent {
    val callId: String
    val peerUserId: String
    /** Ways to reach this phone, to pass on to the other one. */
    data class LocalCandidates(override val callId: String, override val peerUserId: String, val candidates: List<IceCandidateWire>) : MediaEvent
    data class Connected(override val callId: String, override val peerUserId: String) : MediaEvent
    /** The connection could not be made, or broke and did not come back. */
    data class Failed(override val callId: String, override val peerUserId: String) : MediaEvent
}

/** What came of going into a call link's room. */
enum class RoomEntry {
    /** This phone is in the room: in the call that runs there, or waiting for the others. */
    IN,
    /** This phone is in a call already. */
    IN_A_CALL,
    /** The server could not be asked who is there. */
    NO_SERVER,
    /** The call is full. */
    FULL,
    /** The link is none this phone can follow. */
    NOT_A_ROOM,
}

/** The server's answer to going into a room that is full. */
class RoomFull : Exception("the call is full")

enum class CallPhase { CALLING, RINGING_THERE, RINGING_HERE, CONNECTING, ACTIVE, ENDED }

/** Why a call is over, as this phone saw it. */
enum class CallEnd { HUNG_UP, DECLINED, BUSY, NO_ANSWER, MISSED, FAILED }

/** One of the other people in a group call: [connected] once this phone hears them, [camera] while theirs is on. */
data class CallMember(val userId: String, val connected: Boolean = false, val camera: Boolean = false,
                      /** They have raised their hand: they want to say something. */
                      val hand: Boolean = false,
                      /** The picture they send is their screen ([camera] is then true: there is a picture). */
                      val screen: Boolean = false)

/** Someone in the call sent an emoji, as one waves or claps: it shows for a moment and is not kept. */
data class CallReaction(val callId: String, val userId: String, val emoji: String, val at: Long)

/** A call that is running in a group, as far as this phone has heard: [members] are in it right now. */
data class GroupCallInfo(val callId: String, val groupId: String, val video: Boolean, val startedBy: String, val members: Set<String>, val at: Long)

/**
 * The call this phone is in, or the last one until the next begins. [video]: started as a video call.
 * [camera] / [peerCamera]: whose camera is on right now. [connectedAt]: when both could hear each other.
 * A call of a group has [groupId]; [peerUserId] is then who rang (this phone's own id if it started the call) and
 * [members] are the others in it.
 */
data class CallState(
    val callId: String,
    val peerUserId: String,
    val outgoing: Boolean,
    val video: Boolean,
    val phase: CallPhase,
    val camera: Boolean = video,
    val peerCamera: Boolean = video,
    val startedAt: Long,
    val connectedAt: Long? = null,
    val end: CallEnd? = null,
    val groupId: String? = null,
    val members: List<CallMember> = emptyList(),
    /** In a group's call: this phone's own hand is raised. */
    val hand: Boolean = false,
    /**
     * A call behind a call link: [groupId] is then the link's room and no group. Nobody is rung in it; in
     * [CallPhase.CALLING] this phone is in the room alone and waits for whoever comes with the link.
     */
    val room: Boolean = false,
    /** This phone shows its screen in the call, in place of its camera ([camera] is then off). */
    val screen: Boolean = false,
    /** In a call between two: the picture the other one sends is their screen ([peerCamera] is then true). */
    val peerScreen: Boolean = false,
) {
    val over get() = phase == CallPhase.ENDED
}

/** What is kept of a call in the chat: "Voice call · 2:31", "Missed video call". */
enum class CallOutcome { ANSWERED, MISSED, DECLINED, NO_ANSWER, BUSY, CANCELLED, FAILED }

data class CallRecord(val video: Boolean, val outcome: CallOutcome, val seconds: Int = 0,
                      /** A call behind a call link: its line names the link's room where a group's call names the group. */
                      val link: Boolean = false) {
    fun encode(): String = "${if (video) "video" else "voice"}:${outcome.name}:$seconds" + if (link) ":link" else ""

    companion object {
        fun parse(body: String): CallRecord? {
            val p = body.split(':')
            if (p.size !in 3..4 || (p[0] != "video" && p[0] != "voice") || (p.size == 4 && p[3] != "link")) return null
            val outcome = CallOutcome.entries.firstOrNull { it.name == p[1] } ?: return null
            return CallRecord(p[0] == "video", outcome, p[2].toIntOrNull()?.coerceAtLeast(0) ?: return null, link = p.size == 4)
        }
    }
}

/** What the message pipeline hands to the call logic. */
interface CallSignals {
    /** [backlog]: it had been waiting on the server — the phone was away when it was sent. */
    suspend fun onSignal(fromUserId: String, signal: app.familychat.protocol.Content.Call, serverTimestamp: Long, backlog: Boolean)
    /** News about a group's call: it rings, someone is in, someone left. */
    suspend fun onGroupSignal(fromUserId: String, signal: app.familychat.protocol.Content.GroupCall, serverTimestamp: Long, backlog: Boolean) {}
    /** A reaction or a raised hand in a call ([Content.Change.CALL_REACTION], [Content.Change.CALL_HAND]). */
    suspend fun onExtra(fromUserId: String, change: app.familychat.protocol.Content.Change) {}
    /** Who is in a group has changed (or this phone is no longer in it). */
    suspend fun onGroupChanged(groupId: String) {}
    /** Everything that had been waiting on the server has arrived. */
    suspend fun onBacklogDone()
}
