package app.familychat.android

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.geometry.Offset
import app.familychat.android.ui.media.MediaReview
import app.familychat.android.ui.media.ReviewItem
import app.familychat.android.ui.media.Reviewed
import app.familychat.android.ui.media.Shown
import app.familychat.android.ui.theme.FamilyChatTheme
import app.familychat.core.media.Crop
import app.familychat.core.media.Label
import app.familychat.core.media.SendQuality
import app.familychat.core.media.Stroke
import org.junit.Rule
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** What is shown before a photo or video is sent: the picture, tools to change it, its words, and how good it is sent. */
class ReviewUiTest {
    @get:Rule val compose = createComposeRule()

    private val photo = ReviewItem(Uri.parse("content://test/1"), video = false)
    private val second = ReviewItem(Uri.parse("content://test/2"), video = false)
    private val video = ReviewItem(Uri.parse("content://test/3"), video = true)
    private var sent: Pair<List<Reviewed>, SendQuality>? = null
    private var closed = 0

    /** [sizes]: how large each original is; the picture shown for it is a small one of the same shape. */
    private fun show(items: List<ReviewItem>, caption: String = "", sizes: Map<ReviewItem, Pair<Int, Int>> = emptyMap()) {
        compose.setContent {
            FamilyChatTheme {
                MediaReview(items, caption, load = { item, _ ->
                    val (w, h) = sizes[item] ?: (800 to 600)
                    Shown(Bitmap.createBitmap(200, 200 * h / w, Bitmap.Config.ARGB_8888), w, h, if (item.video) 12_000 else null)
                }, onDismiss = { closed++ }, onSend = { list, quality -> sent = list to quality })
            }
        }
        compose.waitUntil(5_000) { compose.onAllNodes(androidx.compose.ui.test.hasTestTag("review_picture")).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun whatWasWrittenGoesWithThePictureAndNothingIsChangedByItself() {
        show(listOf(photo), caption = "at the beach")
        compose.onNodeWithText("at the beach").assertIsDisplayed()
        compose.onNodeWithContentDescription("Send").performClick()
        val (list, quality) = sent!!
        assertEquals(listOf(Reviewed(photo, "at the beach", app.familychat.core.media.PhotoEdit())), list)
        assertEquals(SendQuality.STANDARD, quality)
    }

    @Test fun hdIsOfferedOnlyForWhatIsLargeEnoughAndIsOffUntilChosen() {
        show(listOf(photo), sizes = mapOf(photo to (4000 to 3000)))
        compose.onNodeWithTag("review_hd").assertIsDisplayed().performClick()
        compose.onNodeWithContentDescription("Send").performClick()
        assertEquals(SendQuality.HD, sent!!.second)
    }

    @Test fun aSmallPictureHasNoHdSwitch() {
        show(listOf(photo), sizes = mapOf(photo to (1200 to 900)))
        compose.onNodeWithTag("review_hd").assertDoesNotExist()
    }

    @Test fun aPictureCanBeTurned() {
        show(listOf(photo))
        compose.onNodeWithContentDescription("Rotate").performClick()
        compose.onNodeWithContentDescription("Send").performClick()
        assertEquals(1, sent!!.first.single().edit.turns)
    }

    @Test fun wordsCanBeWrittenOnThePictureAndTakenBack() {
        show(listOf(photo))
        compose.onNodeWithContentDescription("Undo").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Add text").performClick()
        compose.onNodeWithTag("review_text").performTextInput("Hello")
        compose.onNodeWithText("Done").performClick()
        compose.onNodeWithContentDescription("Undo").assertIsEnabled()
        compose.onNodeWithContentDescription("Send").performClick()
        val label = sent!!.first.single().edit.marks.single() as Label
        assertEquals("Hello", label.text); assertEquals(0.5f, label.at.x, 0.01f); assertEquals(0.5f, label.at.y, 0.01f)
        compose.onNodeWithContentDescription("Undo").performClick()
        compose.onNodeWithContentDescription("Send").performClick()
        assertTrue(sent!!.first.single().edit.marks.isEmpty())
    }

    @Test fun wordsOnThePictureCanBePushedToAnotherPlace() {
        show(listOf(photo))
        compose.onNodeWithContentDescription("Add text").performClick()
        compose.onNodeWithTag("review_text").performTextInput("Hello")
        compose.onNodeWithText("Done").performClick()
        var frame: app.familychat.core.media.Frame? = null
        compose.onNodeWithTag("review_picture").performTouchInput {
            val f = app.familychat.core.media.frameFor(width.toFloat(), height.toFloat(), 800, 600, Crop.FULL); frame = f
            swipe(center, center + Offset(f.width / 4, -f.height / 4), durationMillis = 300)
        }
        compose.onNodeWithContentDescription("Send").performClick()
        val label = sent!!.first.single().edit.marks.single() as Label
        assertEquals(0.75f, label.at.x, 0.02f); assertEquals(0.25f, label.at.y, 0.02f)
    }

    @Test fun emptyWordsAreNotPutOnThePicture() {
        show(listOf(photo))
        compose.onNodeWithContentDescription("Add text").performClick()
        compose.onNodeWithText("Done").performClick()
        compose.onNodeWithContentDescription("Undo").assertIsNotEnabled()
    }

    @Test fun aFingerDrawsOnThePictureOnlyWhileThePenIsChosen() {
        show(listOf(photo))
        // without the pen a finger on the picture does nothing
        compose.onNodeWithTag("review_picture").performTouchInput { swipe(center, center + Offset(60f, 0f)) }
        compose.onNodeWithContentDescription("Undo").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Draw").performClick()
        compose.onNodeWithTag("review_picture").performTouchInput { swipe(center, center + Offset(80f, 40f), durationMillis = 300) }
        compose.onNodeWithContentDescription("Send").performClick()
        val stroke = sent!!.first.single().edit.marks.single() as Stroke
        assertTrue(stroke.points.size >= 2, "${stroke.points.size} points")
        assertEquals(0.5f, stroke.points.first().x, 0.03f); assertEquals(0.5f, stroke.points.first().y, 0.03f)
        assertTrue(stroke.points.last().x > 0.52f && stroke.points.last().y > 0.52f)
        assertTrue(stroke.points.all { it.x in 0f..1f && it.y in 0f..1f })
    }

    @Test fun aPictureCanBeCutAndTheCutCanBeGivenUp() {
        show(listOf(photo))
        compose.onNodeWithContentDescription("Crop").performClick()
        // drag the top left corner towards the middle
        compose.onNodeWithTag("review_picture").performTouchInput {
            val frame = app.familychat.core.media.frameFor(width.toFloat(), height.toFloat(), 800, 600, Crop.FULL)
            swipe(Offset(frame.left + 2f, frame.top + 2f), Offset(frame.left + frame.width / 4, frame.top + frame.height / 4), durationMillis = 300)
        }
        compose.onNodeWithText("Done").performClick()
        compose.onNodeWithContentDescription("Send").performClick()
        val crop = sent!!.first.single().edit.crop
        assertEquals(0.25f, crop.left, 0.04f); assertEquals(0.25f, crop.top, 0.04f); assertEquals(1f, crop.right); assertEquals(1f, crop.bottom)
        // cutting again and leaving with "Cancel" keeps the cut as it was
        compose.onNodeWithContentDescription("Crop").performClick()
        compose.onNodeWithTag("review_picture").performTouchInput { swipe(center, center + Offset(30f, 30f), durationMillis = 200) }
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithContentDescription("Send").performClick()
        assertEquals(crop, sent!!.first.single().edit.crop)
    }

    @Test fun everyPictureHasItsOwnWordsAndChanges() {
        show(listOf(photo, second), caption = "first")
        compose.onNodeWithContentDescription("Rotate").performClick()
        compose.onNodeWithTag("review_thumb_1").performClick()
        compose.onNodeWithTag("review_caption").performTextReplacement("second")
        compose.onNodeWithContentDescription("Send").performClick()
        val list = sent!!.first
        assertEquals(listOf("first", "second"), list.map { it.caption })
        assertEquals(listOf(1, 0), list.map { it.edit.turns })
        assertEquals(listOf(photo, second), list.map { it.item })
    }

    @Test fun onePictureOfSeveralCanBeTakenOut() {
        show(listOf(photo, second))
        compose.onNodeWithTag("review_thumb_1").performClick()
        compose.onNodeWithContentDescription("Remove").performClick()
        compose.onNodeWithTag("review_thumb_1").assertDoesNotExist()
        compose.onNodeWithContentDescription("Send").performClick()
        assertEquals(listOf(photo), sent!!.first.map { it.item })
    }

    @Test fun aVideoHasWordsButNoPenAndHdOnlyIfItIsLarge() {
        show(listOf(video), sizes = mapOf(video to (1920 to 1080)))
        compose.onNodeWithContentDescription("Rotate").assertDoesNotExist()
        compose.onNodeWithContentDescription("Draw").assertDoesNotExist()
        compose.onNodeWithText("0:12").assertIsDisplayed()
        compose.onNodeWithTag("review_hd").assertIsDisplayed()
        compose.onNodeWithTag("review_caption").performTextInput("look")
        compose.onNodeWithContentDescription("Send").performClick()
        assertEquals(listOf(Reviewed(video, "look", app.familychat.core.media.PhotoEdit())), sent!!.first)
    }

    @Test fun closingSendsNothing() {
        show(listOf(photo))
        compose.onNodeWithContentDescription("Close").performClick()
        assertEquals(1, closed); assertEquals(null, sent)
    }
}
