package app.familychat.android

import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import app.familychat.android.call.CallMore
import app.familychat.android.call.CallScreen
import app.familychat.android.call.Calls
import app.familychat.android.call.RtcMedia
import app.familychat.android.call.GroupCallLayout
import app.familychat.android.call.LocalScreenShare
import app.familychat.android.ui.theme.FamilyChatTheme
import app.familychat.core.call.CallMember
import app.familychat.core.call.CallPhase
import app.familychat.core.call.CallState
import org.junit.Rule
import org.junit.Test
import kotlinx.coroutines.flow.first
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Showing one's screen in a call, as the call screen has it: asking for it, seeing that it is on, stopping it, and seeing someone else's. */
class ScreenShareUiTest {
    @get:Rule val compose = createComposeRule()
    private val names = mapOf("anna" to "Anna", "ben" to "Ben", "cleo" to "Cleo")
    private fun call(members: List<CallMember> = emptyList(), screen: Boolean = false, group: Boolean = true, peerScreen: Boolean = false) =
        CallState("call-1", "anna", outgoing = false, video = false, phase = CallPhase.ACTIVE, camera = false, peerCamera = peerScreen, startedAt = 1000,
            connectedAt = 2000, groupId = if (group) "g1" else null, members = members, screen = screen, peerScreen = peerScreen)

    private fun ready() = ApplicationProvider.getApplicationContext<FamilyChatApp>().container.also { c -> kotlinx.coroutines.runBlocking { c.ready.await() } }

    @Test fun theMorePanelOffersToShowTheScreenAndToStop() {
        val asked = mutableListOf<Boolean>()
        val shown = mutableStateOf(false)
        compose.setContent { FamilyChatTheme { CallMore(group = false, hand = false, onReact = {}, onHand = {}, screen = shown.value, onScreen = { asked += it }) } }
        compose.onNodeWithText("Share screen").assertIsDisplayed()
        compose.onNodeWithTag("call-screen-share").performClick()
        compose.runOnIdle { assertEquals(listOf(true), asked); shown.value = true }
        compose.onNodeWithText("Stop sharing").assertIsDisplayed()
        compose.onNodeWithTag("call-screen-share").performClick()
        compose.runOnIdle { assertEquals(listOf(true, false), asked) }
    }

    @Test fun whereTheScreenCannotBeShownItIsNotOffered() {
        compose.setContent { FamilyChatTheme { CallMore(group = true, hand = false, onReact = {}, onHand = {}) } }
        compose.onNodeWithText("Raise hand").assertIsDisplayed()
        compose.onAllNodesWithTag("call-screen-share").fetchSemanticsNodes().let { assertTrue(it.isEmpty()) }
    }

    @Test fun whoShowsTheirScreenIsToldSoAndCanStopRightThere() {
        val asked = mutableListOf<Boolean>()
        compose.setContent {
            FamilyChatTheme { CompositionLocalProvider(LocalScreenShare provides { asked += it }) {
                GroupCallLayout(call(listOf(CallMember("ben", connected = true)), screen = true), "Family", names, pictures = emptyMap(), myPicture = null, egl = null,
                    front = true, reconnecting = false) { Text("the buttons") }
            } }
        }
        compose.onNodeWithText("You\u2019re sharing your screen").assertIsDisplayed()
        compose.onNodeWithTag("screen-stop").performClick()
        compose.runOnIdle { assertEquals(listOf(false), asked) }
    }

    @Test fun nothingIsSaidAboutAScreenWhileNoneIsShown() {
        compose.setContent {
            FamilyChatTheme { GroupCallLayout(call(listOf(CallMember("ben", connected = true))), "Family", names, pictures = emptyMap(), myPicture = null, egl = null,
                front = true, reconnecting = false) { Text("the buttons") } }
        }
        compose.onNodeWithText("Ben").assertIsDisplayed()
        assertTrue(compose.onAllNodesWithTag("screen-stop").fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodesWithText("sharing", substring = true).fetchSemanticsNodes().isEmpty())
    }

    @Test fun aScreenSomeoneShowsInAGroupGetsTheRoomAndSaysWhoseItIs() {
        compose.setContent {
            FamilyChatTheme { GroupCallLayout(call(listOf(CallMember("anna", connected = true), CallMember("ben", connected = true, camera = true, screen = true), CallMember("cleo", connected = true))),
                "Family", names, pictures = emptyMap(), myPicture = null, egl = null, front = true, reconnecting = false) { Text("the buttons") } }
        }
        compose.onNodeWithText("Ben is sharing their screen").assertIsDisplayed()
        val big = compose.onNodeWithTag("tile-ben").getUnclippedBoundsInRoot()
        val small = compose.onNodeWithTag("tile-cleo").getUnclippedBoundsInRoot()
        val other = compose.onNodeWithTag("tile-anna").getUnclippedBoundsInRoot()
        assertTrue((big.bottom - big.top) > (small.bottom - small.top) * 2, "the screen is the big thing: $big against $small")
        assertTrue(big.right - big.left > (small.right - small.left) * 2)
        assertEquals(small.top, other.top, "the others stand in a row beneath it")
        assertTrue(small.top >= big.bottom)
        compose.onNodeWithText("the buttons").assertIsDisplayed()
    }

    @Test fun inACallBetweenTwoTheOtherOnesScreenIsNamed() {
        val calls = ready().calls
        compose.setContent { FamilyChatTheme { CallScreen(call(group = false, peerScreen = true), calls, starting = false, onAccept = {}, onCamera = {}, onGone = {}) } }
        compose.onNodeWithText("is sharing their screen", substring = true).assertIsDisplayed()
    }

    @Test fun inACallBetweenTwoTheOtherOnesScreenStandsBetweenTheNameAndTheButtonsNotBeneathThem() {
        val app = ApplicationProvider.getApplicationContext<FamilyChatApp>()
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(app.packageName, android.Manifest.permission.RECORD_AUDIO)
        val calls = Calls(app, ready())
        val other = RtcMedia(app, { null }, { false })
        val id = java.util.UUID.randomUUID().toString()
        try {
            // A real picture from the other end, so that there is something to lay out.
            kotlinx.coroutines.runBlocking {
                val offer = other.createOffer(id, "me", video = false)
                other.acceptAnswer(id, "me", calls.media.acceptOffer(id, "anna", offer, video = false))
                kotlin.test.assertNotNull(kotlinx.coroutines.withTimeoutOrNull(8_000) { calls.media.remoteVideo.first { it != null } }, "the other end's picture")
            }
            compose.setContent { FamilyChatTheme { CallScreen(call(group = false, peerScreen = true), calls, starting = false, onAccept = {}, onCamera = {}, onGone = {}) } }
            val words = compose.onNodeWithText("is sharing their screen", substring = true).getUnclippedBoundsInRoot()
            val screen = compose.onNodeWithTag("their-screen").getUnclippedBoundsInRoot()
            val buttons = compose.onNodeWithTag("call-more").getUnclippedBoundsInRoot()
            assertTrue(screen.top >= words.bottom, "the screen begins beneath the words above it: $screen against $words")
            assertTrue(screen.bottom <= buttons.top, "and ends above the buttons: $screen against $buttons")
            assertTrue(screen.bottom - screen.top > (buttons.top - words.bottom) * 0.8f, "it has the room between them")
        } finally { calls.media.close(id); other.close(id) }
    }

    @Test fun inACallBetweenTwoOnesOwnShowingCanBeStopped() {
        val calls = ready().calls
        val asked = mutableListOf<Boolean>()
        compose.setContent { FamilyChatTheme { CompositionLocalProvider(LocalScreenShare provides { asked += it }) {
            CallScreen(call(group = false, screen = true), calls, starting = false, onAccept = {}, onCamera = {}, onGone = {})
        } } }
        compose.onNodeWithText("You\u2019re sharing your screen").assertIsDisplayed()
        compose.onNodeWithTag("screen-stop").performClick()
        compose.runOnIdle { assertEquals(listOf(false), asked) }
    }
}
