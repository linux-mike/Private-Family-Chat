package app.familychat.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class LinkPreviewContentTest {
    private val picture = ByteArray(900) { it.toByte() }.b64()
    private val preview = LinkPreview("https://example.org/cake", "Plum cake", "Grandma's recipe, with photos.", "example.org", picture)

    @Test fun `a text can carry what its web address leads to`() {
        val t = Content.Text("m1", "Look: https://example.org/cake", 5, preview = preview)
        assertEquals(t, contentFromPaddedBytes(t.toPaddedBytes()))
    }

    @Test fun `a text as older versions send it still reads, without a preview`() {
        val old = contentFromJson("""{"t":"text","id":"m1","body":"https://example.org/cake","sentAt":5}""") as Content.Text
        assertNull(old.preview)
    }

    @Test fun `a preview is cut to size and keeps what fits`() {
        val long = LinkPreview("https://example.org/cake", "T".repeat(500), "D".repeat(900), "S".repeat(300), picture).sanitized()
        assertNotNull(long)
        assertEquals(listOf(MAX_PREVIEW_TITLE, MAX_PREVIEW_DESCRIPTION, MAX_PREVIEW_SITE), listOf(long.title.length, long.description.length, long.site.length))
        assertEquals(picture, long.image)
        assertEquals(preview, preview.sanitized())
    }

    @Test fun `a picture that is too large or not a picture's worth of data is left out, the rest stays`() {
        assertNull(preview.copy(image = ByteArray(MAX_PREVIEW_BYTES + 1).b64()).sanitized()?.image)
        assertNull(preview.copy(image = "").sanitized()?.image)
        assertNull(preview.copy(image = "not base64 !!").sanitized()?.image)
        assertEquals("Plum cake", preview.copy(image = "not base64 !!").sanitized()?.title)
    }

    @Test fun `a preview without a title or for something that is no web address is dropped`() {
        assertNull(preview.copy(title = "   ").sanitized())
        assertNull(preview.copy(url = "javascript:alert(1)").sanitized())
        assertNull(preview.copy(url = "intent://scan/#Intent;end").sanitized())
        assertNull(preview.copy(url = "https://example.org/" + "a".repeat(3000)).sanitized())
        assertNotNull(preview.copy(url = "http://example.org").sanitized())
    }
}
