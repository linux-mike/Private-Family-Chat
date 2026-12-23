package app.familychat.protocol

import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class StoryContentTest {
    private val id = "5d0c1c0e-6f0a-4c59-8f55-0d9f3f1d2a10"
    private fun b64(n: Int) = Base64.getEncoder().encodeToString(ByteArray(n) { 7 })
    private fun file(kind: AttachmentKind = AttachmentKind.IMAGE, durationMs: Long? = null, round: Boolean = false) =
        Attachment("media-1", b64(64), b64(32), 1234, kind, if (kind == AttachmentKind.VIDEO) "video/mp4" else "image/jpeg", width = 720, height = 1280, durationMs = durationMs, round = round)
    private fun change(kind: String, value: String = "", groupId: String? = null) = Content.Change("c1", id, kind, value, 1000, groupId)

    @Test fun `a status of words travels as a change and comes out as it went in`() {
        val post = StoryPost("On our way!", background = 3)
        val sent = change(Content.Change.STORY, post.toJson())
        val got = (contentFromPaddedBytes(sent.toPaddedBytes()) as Content.Change).sanitized()
        assertNotNull(got)
        assertEquals(post, got.story())
        assertEquals(id, got.messageId)
    }

    @Test fun `a status with a photo or a video keeps its file and the words beneath it`() {
        val photo = StoryPost("the lake", attachment = file())
        assertEquals(photo, change(Content.Change.STORY, photo.toJson()).sanitized()?.story())
        val video = StoryPost(attachment = file(AttachmentKind.VIDEO, durationMs = 59_000))
        assertEquals(video, change(Content.Change.STORY, video.toJson()).sanitized()?.story())
    }

    @Test fun `a status goes by a plain name - nothing that could be a path`() {
        val post = StoryPost("hello").toJson()
        for (bad in listOf("../x", "a/b", "a\\b", "a.b", "a b", "ä", "a\u0000b")) {
            for (kind in listOf(Content.Change.STORY, Content.Change.STORY_GONE, Content.Change.STORY_SEEN, Content.Change.STORY_LIKE))
                assertNull(Content.Change("c1", bad, kind, if (kind == Content.Change.STORY) post else "", 1000).sanitized(), "$kind for '$bad'")
        }
        for (good in listOf(id, "abc_DEF-123", "x"))
            assertNotNull(Content.Change("c1", good, Content.Change.STORY, post, 1000).sanitized(), good)
    }

    @Test fun `what cannot be shown is not a status`() {
        assertNull(StoryPost().sanitized(), "nothing in it")
        assertNull(StoryPost("   ").sanitized(), "nothing but blanks")
        assertNull(StoryPost(attachment = file(AttachmentKind.FILE)).sanitized(), "a document")
        assertNull(StoryPost(attachment = file(AttachmentKind.VOICE, durationMs = 2000)).sanitized(), "a voice message (not yet)")
        assertNull(StoryPost(attachment = file(AttachmentKind.VIDEO, durationMs = 5 * 60_000)).sanitized(), "a film")
        assertNull(StoryPost(attachment = file(AttachmentKind.VIDEO)).sanitized(), "a video that does not say how long it is")
        assertNull(StoryPost(attachment = file(AttachmentKind.VIDEO, durationMs = 5000, round = true)).sanitized(), "a video note")
        assertNull(StoryPost("x", attachment = file().copy(key = "short")).sanitized(), "a file that cannot be opened")
        assertNull(StoryPost(attachment = file(AttachmentKind.VIDEO, durationMs = 5000).copy(size = MAX_STORY_BYTES + 1)).sanitized(), "a file larger than a status takes")
        assertNotNull(StoryPost(attachment = file(AttachmentKind.VIDEO, durationMs = 5000).copy(size = MAX_STORY_BYTES - 4096)).sanitized())
        assertNull(change(Content.Change.STORY, "{not json").sanitized())
        assertNull(change(Content.Change.STORY, "x".repeat(StoryPost.MAX_JSON_CHARS + 1)).sanitized())
        assertNull(change(Content.Change.STORY, StoryPost("hello").toJson(), groupId = "7f000001-0000-4000-8000-000000000001").sanitized(), "a status belongs to no group")
    }

    @Test fun `too many words are cut and an unknown colour becomes the first`() {
        val long = StoryPost("a".repeat(MAX_STORY_TEXT + 50), background = 99).sanitized()
        assertEquals(MAX_STORY_TEXT, long?.text?.length)
        assertEquals(0, long?.background)
        assertEquals(0, StoryPost("x", background = -1).sanitized()?.background)
        assertEquals(STORY_BACKGROUNDS - 1, StoryPost("x", background = STORY_BACKGROUNDS - 1).sanitized()?.background)
        assertEquals("the words", StoryPost("  the words \n", attachment = file()).sanitized()?.text)
    }

    @Test fun `an answer to a status says that it is one`() {
        val answer = Content.Text("m1", "lovely!", 1000, replyTo = Quote(id, "author-1", "the lake", media = "IMAGE", story = true))
        val got = contentFromPaddedBytes(answer.toPaddedBytes()) as Content.Text
        assertEquals(true, got.replyTo?.sanitized()?.story)
        // an answer to a message says nothing of it, and one from a phone that does not know of statuses is read as before
        val plain = """{"t":"text","id":"m1","body":"hi","sentAt":1,"replyTo":{"id":"x","sender":"y","text":"z"}}"""
        assertEquals(false, (WireJson.decodeFromString(Content.serializer(), plain) as Content.Text).replyTo?.story)
    }

    @Test fun `seen, liked and taken back say which status and nothing else`() {
        assertEquals("", change(Content.Change.STORY_SEEN, "whatever").sanitized()?.value)
        assertEquals("", change(Content.Change.STORY_GONE, "whatever").sanitized()?.value)
        assertEquals("1", change(Content.Change.STORY_LIKE, "1").sanitized()?.value)
        assertEquals("", change(Content.Change.STORY_LIKE, "").sanitized()?.value)
        assertEquals("", change(Content.Change.STORY_LIKE, "yes!").sanitized()?.value, "anything but the one word takes it back")
        for (kind in listOf(Content.Change.STORY_SEEN, Content.Change.STORY_GONE, Content.Change.STORY_LIKE))
            assertNull(change(kind, groupId = "7f000001-0000-4000-8000-000000000001").sanitized(), kind)
        assertNull(change(Content.Change.STORY_SEEN).story())
    }
}
