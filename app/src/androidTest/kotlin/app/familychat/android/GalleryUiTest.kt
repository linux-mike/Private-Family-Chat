package app.familychat.android

import android.graphics.Bitmap
import android.graphics.Color
import android.provider.MediaStore
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.test.platform.app.InstrumentationRegistry
import app.familychat.android.media.MediaFiles
import app.familychat.android.ui.chat.pickKey
import app.familychat.android.ui.chat.selectionActions
import app.familychat.android.ui.common.saveAllToGallery
import app.familychat.android.ui.media.MediaViewer
import app.familychat.android.ui.theme.FamilyChatTheme
import app.familychat.core.media.SaveCount
import app.familychat.core.msg.ChatMessage
import app.familychat.core.msg.MessageAttachment
import app.familychat.protocol.AttachmentKind
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

/** Leafing through a chat's photos and videos, and saving several of them in one go. */
class GalleryUiTest {
    @get:Rule val compose = createComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val files = MediaFiles(context)
    private val made = mutableListOf<File>()
    private val stamp = 1_600_000_000_000
    private val began = System.currentTimeMillis() / 1000 - 1
    // what this test put into the gallery
    private val mine = "${MediaStore.MediaColumns.DATE_ADDED} >= ? AND ${MediaStore.MediaColumns.DISPLAY_NAME} LIKE 'FamilyChat%'"

    @After fun tidy() {
        made.forEach { it.delete() }
        for (c in listOf(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, MediaStore.Video.Media.EXTERNAL_CONTENT_URI))
            context.contentResolver.delete(c, mine, arrayOf(began.toString()))
    }

    private fun photoFile(color: Int): File = files.newOutgoing(".jpg").also { f ->
        val b = Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
        f.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        made += f
    }

    private fun photo(id: String, at: Long, here: Boolean = true) = msg(id, outgoing = true, body = "", sentAt = at).copy(
        attachment = MessageAttachment(AttachmentKind.IMAGE, "image/jpeg", size = 100, width = 64, height = 48, mediaId = "m$id",
            localPath = if (here) photoFile(Color.RED).path else null))

    private fun video(id: String, at: Long) = msg(id, outgoing = true, body = "", sentAt = at).copy(
        attachment = MessageAttachment(AttachmentKind.VIDEO, "video/mp4", size = 100, width = 64, height = 48, durationMs = 4000, mediaId = "m$id",
            localPath = files.newOutgoing(".mp4").also { it.writeText("not really a video"); made += it }.path))

    private fun show(items: List<ChatMessage>, start: ChatMessage, onLoad: (ChatMessage) -> Unit = {}) = compose.setContent {
        FamilyChatTheme { MediaViewer(items, startKey = start.pickKey(), playFirst = false, who = { "Anna" }, onBack = {}, onLoad = onLoad) }
    }

    @Test fun theViewerLeafsThroughTheChatsPicturesBySwiping() {
        val items = listOf(photo("a", 1000), photo("b", 2000), photo("c", 3000))
        show(items, items[1])
        compose.onNodeWithText("2 of 3").assertIsDisplayed()
        compose.onNodeWithTag("viewer_pages").performTouchInput { swipeLeft() }
        compose.onNodeWithText("3 of 3").assertIsDisplayed()
        compose.onNodeWithTag("viewer_pages").performTouchInput { swipeRight() }
        compose.onNodeWithTag("viewer_pages").performTouchInput { swipeRight() }
        compose.onNodeWithText("1 of 3").assertIsDisplayed()
        // there is nothing before the first one
        compose.onNodeWithTag("viewer_pages").performTouchInput { swipeRight() }
        compose.onNodeWithText("1 of 3").assertIsDisplayed()
    }

    @Test fun aZoomedPictureIsMovedAroundBySwipingAndNotLeafedAwayFrom() {
        val items = listOf(photo("a", 1000), photo("b", 2000), photo("c", 3000))
        show(items, items[1])
        compose.onNodeWithText("2 of 3").assertIsDisplayed()
        compose.onNodeWithTag("viewer_pages").performTouchInput { doubleClick() }
        compose.waitForIdle()
        compose.onNodeWithTag("viewer_pages").performTouchInput { swipeLeft() }
        compose.onNodeWithText("2 of 3").assertIsDisplayed()
        // back to its normal size: swiping leafs on again
        compose.onNodeWithTag("viewer_pages").performTouchInput { doubleClick() }
        compose.waitForIdle()
        compose.onNodeWithTag("viewer_pages").performTouchInput { swipeLeft() }
        compose.onNodeWithText("3 of 3").assertIsDisplayed()
    }

    @Test fun onePictureAloneShowsNoCount() {
        val only = photo("a", 1000)
        show(listOf(only), only)
        compose.onNodeWithText("1 of 1").assertDoesNotExist()
        compose.onNodeWithText("Anna", substring = true).assertIsDisplayed()
    }

    @Test fun aPictureThatIsNotOnThePhoneYetCanBeLoadedFromTheViewer() {
        val items = listOf(photo("a", 1000), photo("b", 2000, here = false).copy(outgoing = false))
        var asked: ChatMessage? = null
        show(items, items[0]) { asked = it }
        compose.onNodeWithTag("viewer_pages").performTouchInput { swipeLeft() }
        compose.onNodeWithText("2 of 2").assertIsDisplayed()
        compose.onNodeWithText("Load").performClick()
        assertEquals("b", asked?.id)
    }

    @Test fun aVideoReachedByLeafingWaitsUntilPlayIsTapped() {
        val items = listOf(photo("a", 1000), video("v", 2000))
        show(items, items[0])
        compose.onNodeWithTag("viewer_pages").performTouchInput { swipeLeft() }
        compose.onNodeWithText("2 of 2").assertIsDisplayed()
        compose.onNodeWithContentDescription("Play").assertIsDisplayed()
    }

    @Test fun severalPicturesCanBeSavedTogetherOnceAtLeastOneIsOnThePhone() {
        val now = 10_000L
        fun actions(vararg m: ChatMessage) = selectionActions(m.toList(), now, editWindowMs = 1, deleteWindowMs = 1, canSend = true)
        val here = photo("a", 1000); val alsoHere = photo("b", 2000); val notHere = photo("c", 3000, here = false).copy(outgoing = false)
        assertTrue(actions(here, alsoHere).saveAll)
        assertTrue(actions(here, notHere).saveAll)
        assertFalse(actions(notHere, msg("t", sentAt = 1)).saveAll)
        assertFalse("one alone is saved from its menu", actions(here).saveAll)
        assertFalse(actions(here, alsoHere.copy(deleted = true)).saveAll)
    }

    @Test fun severalFilesAreSavedToTheGalleryInOneGo() {
        val a = photo("a", stamp); val b = photo("b", stamp + 1); val missing = photo("c", stamp + 2, here = false).copy(outgoing = false)
        assertEquals(SaveCount(saved = 2, failed = 0, notHere = 1), saveAllToGallery(context, listOf(a, b, missing)))
        val names = mutableListOf<String>()
        context.contentResolver.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.RELATIVE_PATH),
            mine, arrayOf(began.toString()), null)!!.use {
            while (it.moveToNext()) { names += it.getString(0); assertTrue(it.getString(1).contains("Family Chat")) }
        }
        assertEquals("two pictures, each under a name of its own: $names", 2, names.toSet().size)
    }
}
