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
}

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

    @Serializable @SerialName("members_changed")
    data object MembersChanged : ServerFrame

    /** Sent once after the stored backlog has been flushed on connect. */
    @Serializable @SerialName("queue_empty")
    data object QueueEmpty : ServerFrame
}
