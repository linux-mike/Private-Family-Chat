package app.familychat.android

import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import app.familychat.android.call.CallActivity
import app.familychat.core.call.CallPhase
import app.familychat.core.call.CallState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/**
 * From the button on the call screen to the call: "Share screen" brings Android's own question, and its yes reaches
 * the call with the pass. Needs a device that answers the question for a test (it is skipped otherwise), and this
 * device to be a member.
 */
class ScreenShareAskTest {
    @get:Rule val compose = createEmptyComposeRule()
    private fun shell(command: String) { InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command).use { it.close() } }

    @Test fun shareScreenAsksAndroidAndItsYesReachesTheCallWithoutTheCallScreenShrinkingAway() {
        val app = ApplicationProvider.getApplicationContext<FamilyChatApp>()
        runBlocking { app.container.ready.await() }
        val member = runBlocking { withTimeoutOrNull(5_000) { app.container.session.first { it is Session.Active } } }
        assumeTrue("this device is not a member of a Family Chat server", member != null)
        val calls = app.container.calls
        assumeTrue("a call is going on", calls.state.value == null)
        shell("appops set ${app.packageName} PROJECT_MEDIA allow")
        Thread.sleep(500)
        val real = calls.screenService
        val reached = CompletableDeferred<Unit>()
        calls.screenService = { reached.complete(Unit); false }   // as far as the call service; the capturing itself is ScreenCaptureTest's
        val now = System.currentTimeMillis()
        // A call that runs, with its camera on: the kind that shrinks into a small window when one leaves its screen.
        calls.state.value = CallState("call-screen-ask", "anna", outgoing = true, video = true, phase = CallPhase.ACTIVE, camera = true, startedAt = now, connectedAt = now)
        val scenario = ActivityScenario.launch<CallActivity>(CallActivity.intent(app))
        try {
            compose.onNodeWithTag("call-more").performClick()
            compose.onNodeWithText("Share screen").assertExists()
            compose.onNodeWithTag("call-screen-share").performClick()
            assertNotNull("Android's yes reached the call", runBlocking { withTimeoutOrNull(10_000) { reached.await() } })
            scenario.onActivity { assertFalse("being asked is not leaving the call", it.isInPictureInPictureMode) }
        } finally {
            calls.state.value = null
            calls.screenService = real
            runCatching { scenario.close() }
            shell("appops set ${app.packageName} PROJECT_MEDIA default")
        }
    }
}
