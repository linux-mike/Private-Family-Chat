package app.familychat.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CallContentTest {
    private val call = "33333333-3333-3333-3333-333333333333"
    private fun signal(signal: CallSignal, sdp: String? = null, reason: HangupReason? = null, candidates: List<IceCandidateWire> = emptyList(), callId: String = call) =
        Content.Call("m1", callId, signal, video = true, sdp = sdp, candidates = candidates, reason = reason, sentAt = 1000)

    @Test fun `a signal can say that the picture is the sender's screen, and only where there is a picture`() {
        val call = "3f2a9c1e-5b7d-4e8a-9f01-23456789abcd"
        val shown = Content.Call("m1", call, CallSignal.MEDIA, video = true, sentAt = 1, screen = true)
        assertEquals(true, (WireJson.decodeFromString(Content.serializer(), WireJson.encodeToString(Content.serializer(), shown)) as Content.Call).sanitized()?.screen)
        assertEquals(false, Content.Call("m1", call, CallSignal.MEDIA, video = false, sentAt = 1, screen = true).sanitized()?.screen, "no picture, no screen")
        assertEquals(false, Content.Call("m1", call, CallSignal.RINGING, video = true, sentAt = 1, screen = true).sanitized()?.screen, "ringing shows nothing")
        assertEquals(true, Content.Call("m1", call, CallSignal.OFFER, video = true, sdp = "v=0", sentAt = 1, screen = true).sanitized()?.screen)
        // a phone that does not know of it yet says nothing about it, and is read as before
        val old = """{"t":"call","id":"m1","callId":"$call","signal":"MEDIA","video":true,"sentAt":1}"""
        assertEquals(false, (WireJson.decodeFromString(Content.serializer(), old) as Content.Call).screen)
    }

    @Test fun `a call signal survives the trip through padding`() {
        val offer = signal(CallSignal.OFFER, sdp = "v=0\r\n")
        assertEquals(offer, contentFromPaddedBytes(offer.toPaddedBytes()))
        val ice = signal(CallSignal.ICE, candidates = listOf(IceCandidateWire("0", 0, "candidate:1 1 udp 1 10.0.0.1 9 typ host")))
        assertEquals(ice, contentFromPaddedBytes(ice.toPaddedBytes()))
    }

    @Test fun `an offer or an answer needs a session description and a hang-up a reason`() {
        assertNull(signal(CallSignal.OFFER).sanitized())
        assertNull(signal(CallSignal.ANSWER, sdp = "").sanitized())
        assertNull(signal(CallSignal.HANGUP).sanitized())
        assertNotNull(signal(CallSignal.HANGUP, reason = HangupReason.BUSY).sanitized())
        assertNotNull(signal(CallSignal.RINGING).sanitized())
        assertNotNull(signal(CallSignal.MEDIA).sanitized())
    }

    @Test fun `oversized or misnamed signals are refused`() {
        assertNull(signal(CallSignal.RINGING, callId = "not-a-call-id").sanitized())
        assertNull(signal(CallSignal.OFFER, sdp = "x".repeat(MAX_CALL_SDP + 1)).sanitized())
        assertNull(signal(CallSignal.ICE).sanitized(), "an ICE signal without candidates says nothing")
        val many = List(MAX_CALL_CANDIDATES + 5) { IceCandidateWire("0", 0, "candidate:$it") }
        assertEquals(MAX_CALL_CANDIDATES, assertNotNull(signal(CallSignal.ICE, candidates = many).sanitized()).candidates.size)
        val huge = listOf(IceCandidateWire("0", 0, "c".repeat(MAX_CALL_CANDIDATE + 1)), IceCandidateWire("0", 0, "candidate:ok"))
        assertEquals(listOf("candidate:ok"), assertNotNull(signal(CallSignal.ICE, candidates = huge).sanitized()).candidates.map { it.sdp })
        assertNull(Content.Call("x".repeat(65), call, CallSignal.RINGING, sentAt = 1).sanitized())
    }

    @Test fun `a group call names its group and at most the allowed number of people`() {
        val gid = "99999999-9999-9999-9999-999999999999"
        val people = List(MAX_CALL_PEOPLE + 3) { "%08d-0000-0000-0000-000000000000".format(it) }
        val s = assertNotNull(signal(CallSignal.RINGING).copy(groupId = gid, members = people + "junk").sanitized())
        assertEquals(MAX_CALL_PEOPLE, s.members.size)
        assertNull(signal(CallSignal.RINGING).copy(groupId = "nope").sanitized())
    }

    // ---- who is in a group's call

    private val group = "99999999-9999-9999-9999-999999999999"
    private fun presence(kind: String, members: List<String> = emptyList()) =
        Content.GroupCall("77777777-7777-7777-7777-777777777777", "11111111-1111-1111-1111-111111111111", group, kind, video = true, members = members, sentAt = 5)

    @Test fun `ringing, joining and leaving a group call survive the trip`() {
        for (kind in listOf("ring", "join", "leave")) {
            val sent = presence(kind, listOf("22222222-2222-2222-2222-222222222222"))
            assertEquals(sent, contentFromPaddedBytes(sent.toPaddedBytes()))
            assertEquals(sent, sent.sanitized())
        }
    }

    @Test fun `group call news names a real group and call, and at most the allowed number of people`() {
        val people = List(MAX_CALL_PEOPLE + 3) { "%08d-0000-0000-0000-000000000000".format(it) }
        val s = assertNotNull(presence("join", people + people.first() + "junk").sanitized())
        assertEquals(people.take(MAX_CALL_PEOPLE), s.members)
        assertNull(presence("join").copy(groupId = "nope").sanitized())
        assertNull(presence("join").copy(callId = "nope").sanitized())
        assertNull(presence("join").copy(id = "").sanitized())
    }

    @Test fun `group call news of a kind a later version adds is dropped, not an error`() {
        // Kinds are words, not a fixed list: an app that learns a new one must not break the phones that have not.
        val later = presence("raise-hand")
        assertEquals(later, contentFromPaddedBytes(later.toPaddedBytes()))
        assertNull(later.sanitized())
    }

    @Test fun `a kind this version does not know is told apart from a broken one`() {
        fun padded(json: String) = json.toByteArray() + byteArrayOf(0x80.toByte()) + ByteArray(160 - json.length - 1)
        assertEquals("poll", assertFailsWith<UnsupportedContentException> { contentFromPaddedBytes(padded("""{"t":"poll","id":"1"}""")) }.type)
        val broken = assertFailsWith<IllegalArgumentException> { contentFromPaddedBytes(padded("""{"t":"call","id":1""")) }
        assert(broken !is UnsupportedContentException)
        val known = assertFailsWith<IllegalArgumentException> { contentFromPaddedBytes(padded("""{"t":"call","id":"1"}""")) }
        assert(known !is UnsupportedContentException) { "a call signal with fields missing is broken, not unknown" }
    }

    @Test fun `a join can say that the sender is coming in anew, and news without that word still reads`() {
        val join = presence("join").copy(entering = true)
        assertEquals(true, (contentFromPaddedBytes(join.toPaddedBytes()) as Content.GroupCall).sanitized()?.entering)
        assertTrue("\"entering\":true" in join.toJson())
        // As 0.6.0 sent it: without the word.
        assertEquals(false, (contentFromJson(join.toJson().replace(",\"entering\":true", "")) as Content.GroupCall).entering)
    }
}
