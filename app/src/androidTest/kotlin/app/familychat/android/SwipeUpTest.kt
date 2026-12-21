package app.familychat.android

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import app.familychat.android.call.SwipeUpButton
import org.junit.Rule
import org.junit.Test
import kotlin.test.assertEquals

/**
 * The buttons of a ringing call are swiped upwards, as on WhatsApp: a phone ringing in a pocket or being picked up
 * must not answer or decline by a touch.
 */
class SwipeUpTest {
    @get:Rule val compose = createComposeRule()
    private var fired = 0
    private var tapped = 0

    private fun show() = compose.setContent {
        Box(Modifier.fillMaxSize().padding(bottom = 48.dp), contentAlignment = Alignment.BottomCenter) {
            SwipeUpButton(Icons.Filled.Call, "Accept", Color(0xFF1E8E3E), onTap = { tapped++ }, onFire = { fired++ })
        }
    }

    private fun swipeUp(dp: Int) = compose.onNodeWithContentDescription("Accept").performTouchInput {
        swipe(center, Offset(center.x, center.y - dp.dp.toPx()), durationMillis = 300)
    }

    @Test fun aTapDoesNotAnswer() {
        show()
        compose.onNodeWithContentDescription("Accept").performClick()
        compose.waitForIdle()
        assertEquals(0, fired)
        assertEquals(1, tapped)   // the screen uses this to say "swipe up"
    }

    @Test fun aSwipeUpAnswersOnce() {
        show()
        swipeUp(160)
        compose.waitForIdle()
        assertEquals(1, fired)
        assertEquals(0, tapped)
    }

    @Test fun aQuickFlickUpAnswers() {
        // How a call is answered in a hurry: a short, fast stroke.
        show()
        compose.onNodeWithContentDescription("Accept").performTouchInput {
            swipe(center, Offset(center.x, center.y - 56.dp.toPx()), durationMillis = 50)
        }
        compose.waitForIdle()
        assertEquals(1, fired)
    }

    @Test fun aSwipeUpAndBackDownDoesNotAnswer() {
        show()
        compose.onNodeWithContentDescription("Accept").performTouchInput {
            down(center); moveBy(Offset(0f, -120.dp.toPx()), 150); moveBy(Offset(0f, 110.dp.toPx()), 600); up()
        }
        compose.waitForIdle()
        assertEquals(0, fired)
    }

    @Test fun aShortSwipeDoesNotAnswer() {
        show()
        swipeUp(30)
        compose.waitForIdle()
        assertEquals(0, fired)
    }

    @Test fun aSwipeDownDoesNotAnswer() {
        show()
        swipeUp(-40)
        compose.waitForIdle()
        assertEquals(0, fired)
    }

    @Test fun aScreenReaderCanAnswerWithItsOwnGesture() {
        show()
        compose.onNodeWithContentDescription("Accept").performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
        assertEquals(1, fired)
    }
}
