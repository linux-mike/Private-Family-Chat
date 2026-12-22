package app.familychat.protocol

import kotlinx.serialization.encodeToString
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class AttachmentTest {
    private val key = ByteArray(64) { it.toByte() }.b64()
    private val digest = ByteArray(32) { 7 }.b64()
    private fun att(
        mediaId: String = "0b0e8c0e-3a55-4c3e-9d9e-0c1d2e3f4a5b", key: String = this.key, digest: String = this.digest, size: Long = 1234,
        kind: AttachmentKind = AttachmentKind.IMAGE, mime: String = "image/jpeg", fileName: String? = "holiday.jpg",
        width: Int? = 800, height: Int? = 600, durationMs: Long? = null, preview: String? = ByteArray(100).b64(),
    ) = Attachment(mediaId, key, digest, size, kind, mime, fileName, width, height, durationMs, preview)

    @Test fun `a message with an attachment round trips through the padded encoding`() {
        val m: Content = Content.Text("m1", "look!", 5, att())
        assertEquals(m, contentFromPaddedBytes(m.toPaddedBytes()))
    }

    @Test fun `a message written before attachments existed still reads`() {
        val old = """{"t":"text","id":"m1","body":"hi","sentAt":5}"""
        assertEquals(Content.Text("m1", "hi", 5, null), WireJson.decodeFromString<Content>(old))
    }

    @Test fun `a voice message carries the shape of its sound, and other files are written as before`() {
        val wave = ByteArray(64) { (it * 4).toByte() }.b64()
        val voice = att(kind = AttachmentKind.VOICE, mime = "audio/mp4", fileName = null, width = null, height = null, durationMs = 7000, preview = null).copy(waveform = wave)
        val m = Content.Text("m1", "", 5, voice)
        val back = contentFromPaddedBytes((m as Content).toPaddedBytes()) as Content.Text
        assertEquals(wave, back.attachment!!.sanitized()!!.waveform)
        assertEquals(false, WireJson.encodeToString<Content>(Content.Text("m1", "", 5, att())).contains("waveform"))
        // Written by the sender: what is not a short row of bars is left out, and the message stays usable.
        assertEquals(null, voice.copy(waveform = ByteArray(5000).b64()).sanitized()!!.waveform)
        assertEquals(null, voice.copy(waveform = "not base64 !!").sanitized()!!.waveform)
        assertEquals(null, voice.copy(waveform = "").sanitized()!!.waveform)
        assertEquals(null, att().copy(waveform = wave).sanitized()!!.waveform, "a picture has no sound")
    }

    @Test fun `having played a voice message is a change like the others`() {
        val played = Content.Change("c1", "m1", Content.Change.PLAYED, "anything", 5)
        assertEquals("", played.sanitized()!!.value)
        assertEquals(Content.Change.PLAYED, (contentFromPaddedBytes((played as Content).toPaddedBytes()) as Content.Change).kind)
    }

    @Test fun `a round video note says so, and only a video can be one`() {
        val note = att(kind = AttachmentKind.VIDEO, mime = "video/mp4", fileName = null, width = 480, height = 480, durationMs = 9000).copy(round = true)
        val m: Content = Content.Text("m1", "", 5, note)
        assertEquals(m, contentFromPaddedBytes(m.toPaddedBytes()))
        assertEquals(note, note.sanitized())
        assertEquals(false, att().copy(round = true).sanitized()!!.round, "a picture is not a video note")
        // anything else is written exactly as before: older apps and plain files see no new word
        assertEquals(false, WireJson.encodeToString<Content>(Content.Text("m1", "", 5, att())).contains("round"))
        assertEquals(true, WireJson.encodeToString<Content>(m).contains("\"round\":true"))
    }

    @Test fun `a sound attachment passes unchanged`() {
        assertEquals(att(), att().sanitized())
    }

    @Test fun `unusable attachments are rejected`() {
        assertNull(att(mediaId = "").sanitized())
        assertNull(att(mediaId = "x".repeat(65)).sanitized())
        assertNull(att(mediaId = "../../etc/passwd").sanitized())
        assertNull(att(key = ByteArray(32).b64()).sanitized(), "key must be 64 bytes")
        assertNull(att(key = "not base64 !!").sanitized())
        assertNull(att(digest = ByteArray(31).b64()).sanitized(), "digest must be 32 bytes")
        assertNull(att(size = -1).sanitized())
        assertNull(att(size = MAX_ATTACHMENT_BYTES + 1).sanitized())
    }

    @Test fun `hostile details are cleaned instead of trusted`() {
        val a = assertNotNull(att(
            mime = " image/jpeg\n" + "x".repeat(300), fileName = "../../data/\u0000evil\r\n.jpg", width = 2_000_000, height = -4,
            durationMs = -9, preview = ByteArray(MAX_PREVIEW_BYTES + 1).b64(),
        ).sanitized())
        assertEquals("application/octet-stream", a.mime, "a MIME type that is not a plain type/subtype is replaced")
        assertEquals("....dataevil.jpg", a.fileName)
        assertNull(a.width); assertNull(a.height); assertNull(a.durationMs); assertNull(a.preview)
    }

    @Test fun `a file name that is nothing but separators disappears, and long names are cut`() {
        assertNull(assertNotNull(att(fileName = "///\\\\").sanitized()).fileName)
        assertEquals(MAX_FILE_NAME, assertNotNull(att(fileName = "a".repeat(400)).sanitized()).fileName!!.length)
        assertNull(assertNotNull(att(preview = "not base64 !!").sanitized()).preview)
    }
}
