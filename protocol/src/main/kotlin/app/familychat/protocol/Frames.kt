package app.familychat.protocol

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable enum class EnvelopeType { PREKEY, WHISPER }

/** Frames the phone sends over the WebSocket. */
@Serializable
sealed interface ClientFrame {
    @Serializable @SerialName("send")
    data class Send(
        val clientMsgId: String,
        val toUserId: String,
        val toDeviceId: Int,
        val type: EnvelopeType,
        val ciphertext: B64,
    ) : ClientFrame

    @Serializable @SerialName("ack")
    data class Ack(val serverMsgId: Long) : ClientFrame

    @Serializable @SerialName("typing")
    data class Typing(val toUserId: String, val typing: Boolean) : ClientFrame

    /**
     * Whether this phone's owner has the app open right now ([online]). With [share] false the owner keeps that to
     * themselves: the server forgets when it last saw them, and tells them nothing about others either.
     * Since 0.7.2; sent after every connect.
     */
    @Serializable @SerialName("presence")
    data class Presence(val online: Boolean, val share: Boolean = true) : ClientFrame

    /**
     * Asks to be told about these people ([ServerFrame.Presence]): now, and whenever it changes, until the next
     * Watch on this connection. An empty list ends it. At most [MAX_WATCHED] people.
     */
    @Serializable @SerialName("watch")
    data class Watch(val userIds: List<String>) : ClientFrame

    /**
     * The people this phone's owner has blocked: the whole list, in place of what the server knew. Between the owner
     * and each of them, neither is shown whether the other is online or when they were last seen. (That their
     * messages and calls are not let in is the phone's own doing; the server cannot read what a message is.)
     * Since 0.8.0; sent after every connect and whenever the list changes. At most [MAX_BLOCKED] people.
     */
    @Serializable @SerialName("blocked")
    data class Blocked(val userIds: List<String>) : ClientFrame
}

/** How many people one connection can ask about at a time ([ClientFrame.Watch]). */
const val MAX_WATCHED = 50

/** How many people one person can have blocked ([ClientFrame.Blocked]). */
const val MAX_BLOCKED = 1000

/** Frames the server sends over the WebSocket. */
@Serializable
sealed interface ServerFrame {
    @Serializable @SerialName("deliver")
    data class Deliver(
        val serverMsgId: Long,
        val fromUserId: String,
        val fromDeviceId: Int,
        val type: EnvelopeType,
        val ciphertext: B64,
        val serverTimestamp: Long,
    ) : ServerFrame

    @Serializable @SerialName("send_ack")
    data class SendAck(val clientMsgId: String, val serverMsgId: Long, val serverTimestamp: Long) : ServerFrame

    /** reason: recipient_gone, too_large */
    @Serializable @SerialName("send_failed")
    data class SendFailed(val clientMsgId: String, val reason: String) : ServerFrame

    @Serializable @SerialName("typing")
    data class Typing(val fromUserId: String, val typing: Boolean) : ServerFrame

    /**
     * Only to a connection that asked ([ClientFrame.Watch]): the person has the app open ([online]), or was last
     * seen with it at [lastSeen] — null if that is not known or not shared.
     */
    @Serializable @SerialName("presence")
    data class Presence(val userId: String, val online: Boolean, val lastSeen: Long? = null) : ServerFrame

    @Serializable @SerialName("members_changed")
    data object MembersChanged : ServerFrame

    /** Sent once after the stored backlog has been flushed on connect. */
    @Serializable @SerialName("queue_empty")
    data object QueueEmpty : ServerFrame
}
