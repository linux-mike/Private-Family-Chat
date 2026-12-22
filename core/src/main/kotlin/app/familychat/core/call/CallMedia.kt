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

enum class CallPhase { CALLING, RINGING_THERE, RINGING_HERE, CONNECTING, ACTIVE, ENDED }

/** Why a call is over, as this phone saw it. */
enum class CallEnd { HUNG_UP, DECLINED, BUSY, NO_ANSWER, MISSED, FAILED }

/** One of the other people in a group call: [connected] once this phone hears them, [camera] while theirs is on. */
data class CallMember(val userId: String, val connected: Boolean = false, val camera: Boolean = false,
                      /** They have raised their hand: they want to say something. */
                      val hand: Boolean = false)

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
) {
    val over get() = phase == CallPhase.ENDED
}

/** What is kept of a call in the chat: "Voice call · 2:31", "Missed video call". */
enum class CallOutcome { ANSWERED, MISSED, DECLINED, NO_ANSWER, BUSY, CANCELLED, FAILED }

data class CallRecord(val video: Boolean, val outcome: CallOutcome, val seconds: Int = 0) {
    fun encode(): String = "${if (video) "video" else "voice"}:${outcome.name}:$seconds"

    companion object {
        fun parse(body: String): CallRecord? {
            val p = body.split(':')
            if (p.size != 3 || (p[0] != "video" && p[0] != "voice")) return null
            val outcome = CallOutcome.entries.firstOrNull { it.name == p[1] } ?: return null
            return CallRecord(p[0] == "video", outcome, p[2].toIntOrNull()?.coerceAtLeast(0) ?: return null)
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
