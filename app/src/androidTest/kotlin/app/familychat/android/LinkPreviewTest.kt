package app.familychat.android

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import app.familychat.android.data.LinkPreviewSetting
import app.familychat.android.data.RoomMessageStore
import app.familychat.android.media.decodePreview
import app.familychat.android.media.linkThumbnail
import app.familychat.android.ui.chat.Bubble
import app.familychat.android.ui.chat.LinkCard
import app.familychat.android.ui.theme.FamilyChatTheme
import app.familychat.protocol.LinkPreview
import app.familychat.protocol.MAX_PREVIEW_BYTES
import app.familychat.protocol.unb64
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Rule
import org.junit.Test
import java.io.ByteArrayOutputStream
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The small preview of a web address in a message: kept with the message, drawn in the bubble, made small. */
class LinkPreviewTest {
    @get:Rule val compose = createComposeRule()
    private val t = TestDb()
    @After fun tearDown() { t.delete() }

    private fun photo(w: Int, h: Int): ByteArray {
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        for (x in 0 until w step 7) for (y in 0 until h step 5) b.setPixel(x, y, Color.rgb(x % 256, y % 256, (x + y) % 256))
        return ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
    }
    private val preview = LinkPreview("https://example.org/cake", "Plum cake", "Grandma's recipe, with photos.", "Recipes")

    @Test fun aPictureFromAPageBecomesASmallSquareThatFitsInAMessage() {
        val small = assertNotNull(linkThumbnail(photo(1600, 900)))
        assertTrue(small.unb64().size <= MAX_PREVIEW_BYTES, "${small.unb64().size} bytes")
        val shown = assertNotNull(decodePreview(small))
        assertEquals(96 to 96, shown.width to shown.height)
        val tiny = assertNotNull(decodePreview(assertNotNull(linkThumbnail(photo(40, 30)))))
        assertEquals(30 to 30, tiny.width to tiny.height)   // never made larger
    }

    @Test fun whatIsNoPictureGivesNone() {
        assertNull(linkThumbnail("<html>not a picture</html>".toByteArray()))
        assertNull(linkThumbnail(ByteArray(0)))
    }

    @Test fun aMessageKeepsItsPreviewAndOneWithoutHasNone() = runBlocking {
        val db = t.open()
        val store = RoomMessageStore(db)
        store.insert(msg("m1", body = "Look: https://example.org/cake").copy(preview = preview.copy(image = linkThumbnail(photo(300, 300)))))
        store.insert(msg("m2", body = "no address here"))
        val (first, second) = store.messages("bob-id").first()
        assertEquals(preview.title to preview.site, first.preview!!.title to first.preview!!.site)
        assertNotNull(first.preview!!.image)
        assertNull(second.preview)
        // and it stays when something else about the message changes
        assertTrue(store.update("bob-id", false, "m1") { it.copy(starred = true) })
        assertEquals("Plum cake", store.message("bob-id", false, "m1")!!.preview!!.title)
        db.close()
    }

    private class Opened : UriHandler {
        val urls = ArrayList<String>()
        override fun openUri(uri: String) { urls += uri }
    }

    private fun show(body: String, opened: Opened, linksOpen: Boolean = true, onTap: () -> Unit = {}, onLongPress: () -> Unit = {}) = compose.setContent {
        FamilyChatTheme {
            CompositionLocalProvider(LocalUriHandler provides opened) {
                Bubble(msg("m1", body = body).copy(preview = preview), selfId = "me", nameOf = { it }, onTap = onTap, onLongPress = onLongPress, onQuote = {}, onReactions = {}, linksOpen = linksOpen)
            }
        }
    }

    @Test fun theBubbleShowsWhatTheAddressLeadsToAndATapOpensIt() {
        val opened = Opened()
        show("Look: https://example.org/cake", opened)
        compose.onNodeWithText("Plum cake").assertIsDisplayed()
        compose.onNodeWithText("Grandma's recipe, with photos.").assertIsDisplayed()
        // where it leads is said by the address itself, not by what the page calls itself
        compose.onNodeWithText("example.org").assertIsDisplayed().performClick()
        compose.onNodeWithText("Recipes").assertDoesNotExist()
        assertEquals(listOf("https://example.org/cake"), opened.urls)
    }

    @Test fun aPictureThatIsOnlyAThinStripeIsLeftOutInsteadOfOpenedWhole() {
        // 120 x 60 000: a few kilobytes as a file, far too much to open for a picture the size of a stamp
        val stripe = Bitmap.createBitmap(120, 60_000, Bitmap.Config.RGB_565)
        val file = ByteArrayOutputStream().also { stripe.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        stripe.recycle()
        assertNull(linkThumbnail(file))
        assertNotNull(linkThumbnail(photo(3000, 600)))   // an ordinary wide picture still gets one
    }

    @Test fun aPreviewForAnAddressThatIsNotInTheWordsIsNotShown() {
        show("Look, I took the address out", Opened())
        compose.onNodeWithText("Look, I took the address out").assertIsDisplayed()
        assertEquals(0, compose.onAllNodes(androidx.compose.ui.test.hasText("Plum cake")).fetchSemanticsNodes().size)
    }

    @Test fun whileMessagesArePickedATapOnThePreviewPicksAndHoldingItPicksToo() {
        val opened = Opened(); var taps = 0; var holds = 0
        show("https://example.org/cake", opened, linksOpen = false, onTap = { taps++ }, onLongPress = { holds++ })
        compose.onNodeWithText("Plum cake").performClick()
        compose.onNodeWithText("Plum cake").performTouchInput { longClick() }
        compose.waitForIdle()
        assertEquals(1 to 1, taps to holds)
        assertTrue(opened.urls.isEmpty())
    }

    @Test fun aboveTheInputThePreviewCanBeTakenOff() {
        var off = 0
        compose.setContent { FamilyChatTheme { LinkCard(preview, onOutgoing = false, onClick = {}, trailing = {
            androidx.compose.material3.IconButton({ off++ }) { androidx.compose.material3.Text("x", modifier = androidx.compose.ui.Modifier) }
        }) } }
        compose.onNodeWithText("Plum cake").assertIsDisplayed()
        compose.onNodeWithText("x").performClick()
        assertEquals(1, off)
    }

    @Test fun previewsAreMadeUnlessSwitchedOffAndTheChoiceIsKept() {
        val prefs = ctx().getSharedPreferences("link-preview-test-${System.nanoTime()}", android.content.Context.MODE_PRIVATE)
        assertTrue(LinkPreviewSetting(prefs).on.value)
        LinkPreviewSetting(prefs).set(false)
        assertFalse(LinkPreviewSetting(prefs).on.value)
        prefs.edit().clear().commit()
    }
}
