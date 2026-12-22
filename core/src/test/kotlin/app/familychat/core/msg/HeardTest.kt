package app.familychat.core.msg

import app.familychat.protocol.AttachmentKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** When the microphone on a voice message turns to "listened to". */
class HeardTest {
    private val voice = MessageAttachment(AttachmentKind.VOICE, "audio/mp4", null, 9000)
    private fun m(outgoing: Boolean, peer: String = "bob", played: Set<String> = emptySet(), attachment: MessageAttachment? = voice) =
        ChatMessage("m1", peer, outgoing, "", 1, null, if (outgoing) MsgStatus.SENT else MsgStatus.RECEIVED, attachment = attachment,
            answers = played.associateWith { PLAYED_MARK })

    @Test fun `a received one counts once this phone has played it`() {
        assertFalse(m(false).heard("me", null))
        assertTrue(m(false, played = setOf("me")).heard("me", null))
        assertFalse(m(false, played = setOf("someone")).heard("me", null))
    }

    @Test fun `a sent one counts once the other person has played it`() {
        assertFalse(m(true).heard("me", null))
        assertTrue(m(true, played = setOf("bob")).heard("me", null))
    }

    @Test fun `in a group a sent one counts once everybody else has played it`() {
        val members = listOf("me", "bob", "eve")
        assertFalse(m(true, "g:1", setOf("bob")).heard("me", members))
        assertTrue(m(true, "g:1", setOf("bob", "eve")).heard("me", members))
        assertFalse(m(true, "g:1").heard("me", listOf("me")), "nobody there to listen")
        assertFalse(m(true, "g:1", setOf("bob")).heard("me", null), "who is in the group is not known")
    }

    @Test fun `when it was listened to is kept, where it is known`() {
        val m = m(true, "g:1").copy(answers = mapOf("bob" to playedMark(5000), "eve" to PLAYED_MARK, "dan" to playedMark(9000), "zoe" to "played@soon", "ann" to "yes"))
        assertTrue(m.played("bob")); assertEquals(5000, m.playedAt("bob"))
        assertTrue(m.played("eve")); assertNull(m.playedAt("eve"))
        assertFalse(m.played("zoe"), "not a time"); assertFalse(m.played("ann")); assertFalse(m.played("nobody"))
        // For "listened to by": the latest first, those without a time last, and only people who are in the group.
        assertEquals(listOf("dan" to 9000L, "bob" to 5000L, "eve" to null), m.listeners(listOf("me", "eve", "bob", "dan", "tom")))
        assertEquals(emptyList(), m(true, attachment = null).copy(answers = mapOf("bob" to playedMark(1))).listeners(listOf("bob")))
    }

    @Test fun `after a voice message the next one in the chat follows, if it comes directly after and is there to play`() {
        fun v(id: String, outgoing: Boolean = false, a: MessageAttachment? = voice.copy(localPath = "/f/$id", transfer = TransferState.DONE)) =
            ChatMessage(id, "bob", outgoing, "", 1, null, if (outgoing) MsgStatus.SENT else MsgStatus.RECEIVED, attachment = a)
        val chat = listOf(v("1"), v("2", outgoing = true), v("3", a = null), v("4"), v("5", a = voice.copy(localPath = null, transfer = TransferState.NONE)),
            v("6"), v("7", a = voice.copy(kind = AttachmentKind.IMAGE, localPath = "/f/7")), v("8"), v("9").copy(deleted = true), v("10"), v("11").copy(kind = MsgKind.SECURITY_CODE_CHANGED))
        assertEquals("2", followingVoice(chat, "1")?.id, "one's own counts too")
        assertNull(followingVoice(chat, "2"), "words in between end the row")
        assertNull(followingVoice(chat, "4"), "not fetched yet")
        assertNull(followingVoice(chat, "6"), "a photo")
        assertNull(followingVoice(chat, "8"), "deleted")
        assertNull(followingVoice(chat, "10"), "a notice")
        assertNull(followingVoice(chat, "11")); assertNull(followingVoice(chat, "nope")); assertNull(followingVoice(chat, "3"), "only after a voice message")
        assertNull(followingVoice(emptyList(), "1"))
    }

    @Test fun `a file that is sent on as a new upload keeps what describes it`() {
        val a = MessageAttachment(AttachmentKind.VOICE, "audio/mp4", "note.m4a", 9000, width = 1, height = 2, durationMs = 7000, preview = "cHJldmlldw==", localPath = "/x",
            round = true, waveform = "AAEC")
        assertEquals(OutgoingAttachment(AttachmentKind.VOICE, "audio/mp4", "note.m4a", 1, 2, 7000, "cHJldmlldw==", round = true, waveform = "AAEC"), a.again())
    }

    @Test fun `words and photos are never listened to`() {
        assertFalse(m(false, played = setOf("me"), attachment = null).heard("me", null))
        assertFalse(m(false, played = setOf("me"), attachment = voice.copy(kind = AttachmentKind.IMAGE)).heard("me", null))
    }
}
