package app.familychat.protocol

import kotlinx.serialization.Serializable

/**
 * A link to a call anyone who has it can come into: no group, nobody rings. All it carries is a room — a number
 * nobody can guess — and whether the call is meant with picture. The link is the key: whoever names the room has it.
 *
 * The server is never told the room, only [key], which cannot be turned back into it. It keeps for a short while
 * who is in the room right now, so that phones find each other; everything else is between the phones. A phone
 * believes that someone is in the room only if they show that they have the link ([proof]): the server's list
 * alone moves no phone to go to anybody, so that the server cannot put someone into a call.
 */
data class CallLink(val roomId: String, val video: Boolean) {
    /** The part after "#": the room without its dashes, then "v" (video) or "a" (voice). */
    fun code(): String = roomId.replace("-", "").lowercase() + if (video) "v" else "a"

    /** The link to pass on, on the server at [serverUrl]. */
    fun link(serverUrl: String): String = serverUrl.trimEnd('/') + "/c/#" + code()

    /** What the server knows the room by. */
    fun key(): String = java.security.MessageDigest.getInstance("SHA-256").digest("familychat-call-room:${roomId.lowercase()}".toByteArray())
        .joinToString("") { "%02x".format(it) }

    /**
     * What [userId] shows to be believed that they have this link: only someone who knows the room can work it out,
     * and it fits nobody else. (The server passes these on; it cannot make one.)
     */
    fun proof(userId: String): String {
        val mac = javax.crypto.Mac.getInstance("HmacSHA256")
        mac.init(javax.crypto.spec.SecretKeySpec("familychat-call-proof:${roomId.lowercase()}".toByteArray(), "HmacSHA256"))
        return mac.doFinal(userId.lowercase().toByteArray()).joinToString("") { "%02x".format(it) }
    }

    companion object {
        /** A link to a room nobody has been in. */
        fun new(video: Boolean): CallLink = CallLink(java.util.UUID.randomUUID().toString(), video)

        /** Reads a link — the web address (".../c/#code"), the app's own ("familychat://call/code") — or the code alone. */
        fun decode(text: String): CallLink? {
            val code = text.trim().substringAfterLast('#').substringAfterLast('/').lowercase()
            if (!CODE.matches(code)) return null
            val h = code.dropLast(1)
            return CallLink("${h.substring(0, 8)}-${h.substring(8, 12)}-${h.substring(12, 16)}-${h.substring(16, 20)}-${h.substring(20)}", code.last() == 'v')
        }

        /** The call a link written in a chat stands for, if it is a call link of the server at [serverUrl] (or the app's own form). */
        fun own(link: String, serverUrl: String): CallLink? {
            val l = link.trim()
            return if (l.startsWith(serverUrl.trimEnd('/') + "/c/#") || l.startsWith("familychat://call/") || l.startsWith("familychat://call#")) decode(l) else null
        }

        private val CODE = Regex("[0-9a-f]{32}[va]")
    }
}

/** "I am in this room, in the call [callId]" — the call the room's first person named is the one that counts. */
@Serializable
data class RoomEnter(val callId: String, val proof: String = "")

/** Who is in a room right now, and in which call. [callId] is empty if nobody is. */
@Serializable
data class RoomPresence(val callId: String, val members: List<String>, /** [CallLink.proof] of each member, as their phone gave it. */ val proofs: Map<String, String> = emptyMap()) {
    /** Those of [members] who have shown that they have [link]. The server's word alone counts for nothing. */
    fun proven(link: CallLink): List<String> = members.filter { m ->
        val shown = proofs[m] ?: return@filter false
        java.security.MessageDigest.isEqual(shown.toByteArray(), link.proof(m).toByteArray())
    }
}

/** How long the server believes that someone is in a room without hearing from their phone again. */
const val ROOM_PRESENCE_MS = 75_000L
/** How often a phone in a room says so. */
const val ROOM_BEAT_MS = 30_000L
