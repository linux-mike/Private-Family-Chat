package app.familychat.protocol

import kotlinx.serialization.encodeToString
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class WireTest {
    private inline fun <reified T> roundTrip(v: T): T = WireJson.decodeFromString<T>(WireJson.encodeToString(v))

    @Test fun `client frames round trip`() {
        val frames: List<ClientFrame> = listOf(
            ClientFrame.Send("m1", "u2", 1, EnvelopeType.PREKEY, "AAEC"),
            ClientFrame.Ack(42),
            ClientFrame.Typing("u2", true),
        )
        frames.forEach { assertEquals(it, roundTrip(it)) }
    }

    @Test fun `server frames round trip`() {
        val frames: List<ServerFrame> = listOf(
            ServerFrame.Deliver(7, "u1", 1, EnvelopeType.WHISPER, "AAEC", 1234L),
            ServerFrame.SendAck("m1", 7, 1234L),
            ServerFrame.SendFailed("m1", "recipient_gone"),
            ServerFrame.Typing("u1", false),
            ServerFrame.MembersChanged,
            ServerFrame.QueueEmpty,
        )
        frames.forEach { assertEquals(it, roundTrip(it)) }
    }

    @Test fun `unknown json fields are ignored`() {
        val f = WireJson.decodeFromString<ClientFrame>("""{"t":"ack","serverMsgId":5,"futureField":"x"}""")
        assertEquals(ClientFrame.Ack(5), f)
    }

    @Test fun `content pads to a multiple of 160 bytes and strips back exactly`() {
        for (len in listOf(0, 1, 50, 159, 160, 161, 1000)) {
            val c = Content.Text("id-$len", "x".repeat(len), 99L)
            val padded = c.toPaddedBytes()
            assertEquals(0, padded.size % 160, "length for body $len")
            assertEquals(c, contentFromPaddedBytes(padded))
        }
    }

    @Test fun `emoji and newlines survive`() {
        val c = Content.Text("a", "Olá 👨‍👩‍👧‍👦\nzweite Zeile ✓", 1L)
        assertEquals(c, contentFromPaddedBytes(c.toPaddedBytes()))
    }

    @Test fun `receipt round trips`() {
        val c = Content.Receipt(ReceiptKind.READ, listOf("a", "b"), 5L)
        assertEquals(c, contentFromPaddedBytes(c.toPaddedBytes()))
    }

    @Test fun `resync round trips`() {
        val c = Content.Resync(5L)
        assertEquals(c, contentFromPaddedBytes(c.toPaddedBytes()))
    }

    @Test fun `bytes without padding marker are rejected`() {
        assertFailsWith<IllegalArgumentException> { contentFromPaddedBytes(ByteArray(160)) }
    }

    @Test fun `api types round trip`() {
        val keys = DeviceKeys(5, "aWQ=", SignedPublicPreKey(1, "cGs=", "c2ln"), SignedPublicPreKey(2, "a3k=", "c2ln"),
            listOf(PublicPreKey(1, "b3Q=")), listOf(SignedPublicPreKey(3, "a28=", "c2ln")))
        val r = RegisterRequest("ABCD-EFGH-JKLM", "Mike", keys)
        assertEquals(r, roundTrip(r))
        assertTrue(MAX_CIPHERTEXT_BYTES == 256 * 1024)
    }
}
