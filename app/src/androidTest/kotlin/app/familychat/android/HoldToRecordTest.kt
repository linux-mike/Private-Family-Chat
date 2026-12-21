package app.familychat.android

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import app.familychat.android.ui.chat.holdToRecord
import org.junit.Rule
import org.junit.Test
import kotlin.test.assertEquals

/** The microphone button: when a held recording is sent, and when it is thrown away. */
class HoldToRecordTest {
    @get:Rule val compose = createComposeRule()

    private val presses = mutableListOf<Unit>()
    private val armed = mutableListOf<Boolean>()
    private val ends = mutableListOf<Boolean>()
    private var locks = 0

    private fun show(startsRecording: Boolean = true) {
        compose.setContent {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.CenterEnd) {
                Box(Modifier.size(64.dp).testTag("mic").holdToRecord(Unit, cancelDistance = 96.dp,
                    onPress = { presses += Unit; startsRecording }, onArmed = { armed += it }, onLock = { locks++ }, onEnd = { ends += it }))
            }
        }
    }

    @Test fun holdingAndLettingGoSends() {
        show()
        compose.onNodeWithTag("mic").performTouchInput { down(center); advanceEventTime(1500); up() }
        compose.waitForIdle()
        assertEquals(1, presses.size); assertEquals(listOf(true), ends)
    }

    @Test fun slidingLeftAndLettingGoThrowsItAway() {
        show()
        compose.onNodeWithTag("mic").performTouchInput {
            down(center); advanceEventTime(500)
            moveBy(Offset(-120.dp.toPx(), 0f)); advanceEventTime(200)
            up()
        }
        compose.waitForIdle()
        assertEquals(listOf(true), armed); assertEquals(listOf(false), ends)
    }

    @Test fun slidingBackBeforeLettingGoSendsAfterAll() {
        show()
        compose.onNodeWithTag("mic").performTouchInput {
            down(center); moveBy(Offset(-120.dp.toPx(), 0f)); moveBy(Offset(110.dp.toPx(), 0f)); up()
        }
        compose.waitForIdle()
        assertEquals(listOf(true, false), armed); assertEquals(listOf(true), ends)
    }

    @Test fun whenTheSystemTakesTheTouchAwayNothingIsSent() {
        // An incoming call, the power button, a system gesture: the finger never chose to send.
        show()
        compose.onNodeWithTag("mic").performTouchInput { down(center); advanceEventTime(3000); cancel() }
        compose.waitForIdle()
        assertEquals(listOf(false), ends)
    }

    @Test fun ifRecordingCouldNotStartNothingEnds() {
        show(startsRecording = false)
        compose.onNodeWithTag("mic").performTouchInput { down(center); advanceEventTime(800); up() }
        compose.waitForIdle()
        assertEquals(1, presses.size); assertEquals(emptyList(), ends)
    }

    @Test fun slidingUpLocksTheRecordingSoTheFingerCanLetGo() {
        show()
        compose.onNodeWithTag("mic").performTouchInput {
            down(center); advanceEventTime(400)
            moveBy(Offset(0f, -90.dp.toPx())); advanceEventTime(200)
            up()
        }
        compose.waitForIdle()
        assertEquals(1, locks)
        assertEquals(emptyList(), ends, "a locked recording goes on: letting go neither sends nor throws it away")
    }

    @Test fun aSmallMoveUpwardsIsStillAnOrdinaryHold() {
        show()
        compose.onNodeWithTag("mic").performTouchInput { down(center); advanceEventTime(400); moveBy(Offset(0f, -30.dp.toPx())); up() }
        compose.waitForIdle()
        assertEquals(0, locks); assertEquals(listOf(true), ends)
    }

    @Test fun onceSlidToCancelSlidingUpDoesNotLock() {
        show()
        compose.onNodeWithTag("mic").performTouchInput {
            down(center); moveBy(Offset(-120.dp.toPx(), 0f)); moveBy(Offset(0f, -90.dp.toPx())); up()
        }
        compose.waitForIdle()
        assertEquals(0, locks); assertEquals(listOf(false), ends)
    }
}
