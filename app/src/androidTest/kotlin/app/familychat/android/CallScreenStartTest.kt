package app.familychat.android

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import app.familychat.android.call.CallScreen
import org.junit.Rule
import org.junit.Test
import kotlin.test.assertEquals

/**
 * The call screen opens before the call exists: Android may first have to ask for the microphone or camera, and the
 * person may take their time answering. The screen must wait for that, and close by itself only when nothing came of it.
 */
class CallScreenStartTest {
    @get:Rule val compose = createComposeRule()
    private val calls get() = ApplicationProvider.getApplicationContext<FamilyChatApp>().container.calls

    @Test fun staysOpenWhileTheCallIsBeingStarted() {
        var gone = 0
        compose.mainClock.autoAdvance = false
        compose.setContent { CallScreen(null, calls, starting = true, onAccept = {}, onCamera = {}, onGone = { gone++ }) }
        compose.mainClock.advanceTimeBy(30_000)
        assertEquals(0, gone)
    }

    @Test fun closesWhenNoCallCameOfIt() {
        var gone = 0
        compose.mainClock.autoAdvance = false
        compose.setContent { CallScreen(null, calls, starting = false, onAccept = {}, onCamera = {}, onGone = { gone++ }) }
        compose.mainClock.advanceTimeBy(5_000)
        assertEquals(1, gone)
    }
}
