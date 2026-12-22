package app.familychat.android

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.swipeRight
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.combinedClickable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.familychat.android.ui.chat.FileState
import app.familychat.android.ui.chat.VoiceRow
import app.familychat.android.ui.common.NowPlayingRow
import app.familychat.android.ui.common.speedLabel
import app.familychat.android.ui.theme.FamilyChatTheme
import app.familychat.core.media.Waveform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** A voice message in the chat: the shape of its sound, where it is, whether it was listened to — and the bar that stays when the chat is left. */
@RunWith(AndroidJUnit4::class)
class VoiceUiTest {
    @get:Rule val compose = createComposeRule()
    private val wave = Waveform.fromPeaks(IntArray(300) { (it % 40) * 300 })

    private fun show(heard: Boolean, outgoing: Boolean = false, fraction: Float = 0f, speed: Float? = null, onSeek: (Float) -> Unit = {}, onSpeed: () -> Unit = {}) =
        compose.setContent {
            FamilyChatTheme {
                VoiceRow(FileState.READY, playing = speed != null, fraction = fraction, time = "0:07", wave = wave, heard = heard, outgoing = outgoing,
                    fg = Color.White, speed = speed, canSeek = true, onSeek = onSeek, onSpeed = onSpeed)
            }
        }

    @Test fun aVoiceMessageNotListenedToYetSaysSo() {
        show(heard = false)
        compose.onNodeWithContentDescription("Not listened to yet").assertIsDisplayed()
        compose.onNodeWithText("0:07").assertIsDisplayed()
        compose.onNodeWithContentDescription("Play").assertIsDisplayed()
    }

    @Test fun oneThatWasListenedToSaysSo() {
        show(heard = true, outgoing = true)
        compose.onNodeWithContentDescription("Listened to").assertIsDisplayed()
    }

    @Test fun theSoundIsShownWithHowFarItHasPlayedAndCanBeMovedToAnotherPlace() {
        var sought: Float? = null
        show(heard = true, fraction = 0.25f, speed = 1f, onSeek = { sought = it })
        val bars = compose.onNodeWithContentDescription("Position in the voice message")
        bars.assertIsDisplayed()
        bars.assert(SemanticsMatcher.expectValue(SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo(0.25f, 0f..1f)))
        // by a tap on the bars
        bars.performTouchInput { click(androidx.compose.ui.geometry.Offset(width * 0.75f, height / 2f)) }
        compose.runOnIdle { assertEquals(0.75f, sought!!, 0.05f) }
        // and by whatever reads the screen aloud
        bars.performSemanticsAction(SemanticsActions.SetProgress) { it(0.5f) }
        compose.runOnIdle { assertEquals(0.5f, sought!!, 0.001f) }
        compose.onNodeWithContentDescription("Pause").assertIsDisplayed()
    }

    @Test fun whilePlayingTheSpeedCanBeChanged() {
        var tapped = 0
        show(heard = true, speed = 1.5f, onSpeed = { tapped++ })
        compose.onNodeWithText("1.5×").performClick()
        compose.runOnIdle { assertEquals(1, tapped) }
    }

    /** The bubble around a voice message opens the message menu on a long press, wherever on it the finger is. */
    @OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
    @Test fun aLongPressOnTheBarsIsLeftToTheBubbleAndATapOnThemIsNotATapOnTheBubble() {
        var sought: Float? = null; var taps = 0; var longPresses = 0
        compose.setContent {
            FamilyChatTheme {
                androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.combinedClickable(onClick = { taps++ }, onLongClick = { longPresses++ })) {
                    VoiceRow(FileState.READY, playing = false, fraction = 0f, time = "0:07", wave = wave, heard = false, outgoing = false,
                        fg = Color.White, speed = null, canSeek = true, onSeek = { sought = it }, onSpeed = {})
                }
            }
        }
        // the bars themselves, not the bubble that speaks for all its parts
        val bars = compose.onNodeWithContentDescription("Position in the voice message", useUnmergedTree = true)
        bars.performTouchInput { longClick(center) }
        compose.runOnIdle { assertEquals(1, longPresses); assertEquals(null, sought); assertEquals(0, taps) }
        bars.performTouchInput { click(androidx.compose.ui.geometry.Offset(width * 0.25f, height / 2f)) }
        compose.runOnIdle { assertEquals(0.25f, sought!!, 0.05f); assertEquals(0, taps); assertEquals(1, longPresses) }
        // beside the bars the bubble is tapped as before
        compose.onNodeWithContentDescription("Play", useUnmergedTree = true).performClick()
        compose.runOnIdle { assertEquals(1, taps) }
    }

    /** While messages are being picked, a tap anywhere on a voice message picks it: the bars take nothing. */
    @OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
    @Test fun whereTheBarsMayNotBeUsedATapOnThemIsATapOnTheBubble() {
        var sought: Float? = null; var taps = 0
        compose.setContent {
            FamilyChatTheme {
                androidx.compose.runtime.CompositionLocalProvider(app.familychat.android.ui.chat.LocalPicking provides true) {
                    androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.combinedClickable(onClick = { taps++ }, onLongClick = {})) {
                        VoiceRow(FileState.READY, playing = true, fraction = 0.2f, time = "0:01 / 0:07", wave = wave, heard = false, outgoing = false,
                            fg = Color.White, speed = 1f, canSeek = true, onSeek = { sought = it }, onSpeed = {})
                    }
                }
            }
        }
        val bars = compose.onNodeWithContentDescription("Position in the voice message", useUnmergedTree = true)
        bars.performTouchInput { click(center) }
        compose.runOnIdle { assertEquals(1, taps); assertEquals(null, sought) }
    }

    /**
     * A message that is not loaded is swiped to answer it, also when the finger starts on its bars; nothing starts to
     * play. On the one that is loaded, the same movement goes to another place in it.
     */
    @Test fun aSwipeOverTheBarsOfAMessageThatIsNotLoadedIsLeftToTheBubble() {
        var sought: Float? = null; var swipes = 0
        var speed by androidx.compose.runtime.mutableStateOf<Float?>(null)
        compose.setContent {
            FamilyChatTheme {
                androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.pointerInput(Unit) {
                    detectHorizontalDragGestures(onDragEnd = { swipes++ }) { _, _ -> }
                }) {
                    VoiceRow(FileState.READY, playing = speed != null, fraction = 0f, time = "0:07", wave = wave, heard = false, outgoing = false,
                        fg = Color.White, speed = speed, canSeek = true, onSeek = { sought = it }, onSpeed = {})
                }
            }
        }
        val bars = compose.onNodeWithContentDescription("Position in the voice message", useUnmergedTree = true)
        bars.performTouchInput { swipeRight(startX = width * 0.1f, endX = width * 0.6f) }
        compose.runOnIdle { assertEquals(1, swipes); assertEquals(null, sought) }
        speed = 1f
        compose.waitForIdle()
        bars.performTouchInput { swipeRight(startX = width * 0.1f, endX = width * 0.6f) }
        compose.runOnIdle { assertEquals(0.6f, sought!!, 0.06f); assertEquals(1, swipes) }
    }

    /** Otherwise the place under the finger would mean something else the moment the message starts to play. */
    @Test fun theBarsStayWhereTheyAreAndAsWideWhenTheMessageStartsToPlay() {
        var speed by androidx.compose.runtime.mutableStateOf<Float?>(null)
        compose.setContent {
            FamilyChatTheme {
                androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.testTag("row")) {
                    VoiceRow(FileState.READY, playing = speed != null, fraction = 0f, time = if (speed != null) "0:00 / 0:07" else "0:07", wave = wave, heard = false, outgoing = false,
                        fg = Color.White, speed = speed, canSeek = true, onSeek = {}, onSpeed = {}, modifier = androidx.compose.ui.Modifier.width(232.dp))
                }
            }
        }
        val bars = compose.onNodeWithContentDescription("Position in the voice message")
        val row = compose.onNodeWithTag("row")
        val before = bars.fetchSemanticsNode().boundsInRoot
        val heightBefore = row.fetchSemanticsNode().boundsInRoot.height
        speed = 2f
        compose.onNodeWithText("2×").assertIsDisplayed()
        assertEquals(before, bars.fetchSemanticsNode().boundsInRoot)
        assertEquals("the bubble does not grow either", heightBefore, row.fetchSemanticsNode().boundsInRoot.height, 0.5f)
        compose.onNodeWithContentDescription("Not listened to yet").assertIsDisplayed()
    }

    @Test fun aMessageThatIsNotPlayingShowsNoSpeed() {
        show(heard = false)
        assertTrue(compose.onAllNodes(androidx.compose.ui.test.hasText("1×")).fetchSemanticsNodes().isEmpty())
    }

    @Test fun speedsAreWrittenShort() {
        assertEquals("1×", speedLabel(1f)); assertEquals("1.5×", speedLabel(1.5f)); assertEquals("2×", speedLabel(2f))
    }

    @Test fun theBarThatStaysWhenTheChatIsLeftShowsWhoIsSpeakingAndItsButtonsWork() {
        val done = mutableListOf<String>()
        compose.setContent {
            FamilyChatTheme {
                NowPlayingRow("Gisele", playing = true, positionMs = 5_000, durationMs = 40_000, speed = 2f,
                    onToggle = { done += "toggle" }, onSpeed = { done += "speed" }, onClose = { done += "close" }, onOpen = { done += "open" })
            }
        }
        compose.onNodeWithText("Gisele").assertIsDisplayed()
        compose.onNodeWithText("0:05 / 0:40").assertIsDisplayed()
        compose.onNodeWithText("2×").performClick()
        compose.onNodeWithContentDescription("Pause").performClick()
        compose.onNodeWithContentDescription("Stop playing").performClick()
        compose.onNodeWithText("Gisele").performClick()
        compose.runOnIdle { assertEquals(listOf("speed", "toggle", "close", "open"), done) }
    }
}
