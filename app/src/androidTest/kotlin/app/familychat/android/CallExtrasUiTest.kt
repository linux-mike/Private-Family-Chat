package app.familychat.android

import android.media.AudioDeviceInfo
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.familychat.android.call.AudioRoute
import app.familychat.android.call.AudioRouteDialog
import app.familychat.android.call.CallMore
import app.familychat.android.call.GroupCallLayout
import app.familychat.android.call.ReactionsOverlay
import app.familychat.android.call.RouteKind
import app.familychat.android.call.StartGroupCallDialog
import app.familychat.android.call.WaitingCallBanner
import app.familychat.android.call.audioRoutes
import app.familychat.android.call.defaultRoute
import app.familychat.android.call.pipEligible
import app.familychat.android.ui.theme.FamilyChatTheme
import app.familychat.core.call.CallMember
import app.familychat.core.call.CallPhase
import app.familychat.core.call.CallReaction
import app.familychat.core.call.CallState
import kotlinx.coroutines.flow.MutableSharedFlow
import org.junit.Rule
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Around a call: the caller who waits, emoji and hands, choosing who rings, the small window, and where the sound goes. */
class CallExtrasUiTest {
    @get:Rule val compose = createComposeRule()
    private val names = mapOf("anna" to "Anna", "ben" to "Ben")
    private fun call(phase: CallPhase = CallPhase.ACTIVE, members: List<CallMember> = emptyList(), group: Boolean = true, camera: Boolean = false,
                     peerCamera: Boolean = false, hand: Boolean = false) =
        CallState("call-1", "anna", outgoing = false, video = camera || peerCamera, phase = phase, camera = camera, peerCamera = peerCamera, startedAt = 1000,
            connectedAt = if (phase == CallPhase.ACTIVE) 2000 else null, groupId = if (group) "g1" else null, members = members, hand = hand)

    // ---- the caller who waits

    @Test fun aCallThatWaitsSaysWhoItIsAndCanBeTakenOrTurnedAway() {
        var taken = 0; var refused = 0
        compose.setContent { FamilyChatTheme { WaitingCallBanner("Cleo", "Incoming voice call", onDecline = { refused++ }, onAccept = { taken++ }) } }
        compose.onNodeWithText("Cleo").assertIsDisplayed()
        compose.onNodeWithText("Incoming voice call").assertIsDisplayed()
        compose.onNodeWithText("End & accept").assertIsDisplayed()
        compose.onNodeWithTag("waiting-accept").performClick()
        compose.onNodeWithTag("waiting-decline").performClick()
        compose.waitForIdle()
        assertEquals(1, taken); assertEquals(1, refused)
    }

    // ---- emoji and hands

    @Test fun theMorePanelSendsAnEmojiAndRaisesTheHand() {
        val sent = mutableListOf<String>(); var hand: Boolean? = null
        compose.setContent { FamilyChatTheme { CallMore(group = true, hand = false, onReact = { sent += it }, onHand = { hand = it }) } }
        compose.onNodeWithContentDescription("Send 👍").performClick()
        compose.onNodeWithText("Raise hand").performClick()
        compose.waitForIdle()
        assertEquals(listOf("👍"), sent)
        assertEquals(true, hand)
    }

    @Test fun aRaisedHandCanBeLoweredAndWithOnePersonThereIsNoneToRaise() {
        var hand: Boolean? = null
        val group = mutableStateOf(true)
        compose.setContent { FamilyChatTheme { CallMore(group = group.value, hand = true, onReact = {}, onHand = { hand = it }) } }
        compose.onNodeWithText("Lower hand").performClick()
        compose.waitForIdle()
        assertEquals(false, hand)
        group.value = false
        compose.waitForIdle()
        compose.onNodeWithText("Lower hand").assertDoesNotExist()
        compose.onNodeWithText("Raise hand").assertDoesNotExist()
        compose.onNodeWithContentDescription("Send ❤️").assertIsDisplayed()
    }

    @Test fun aRaisedHandShowsOnThatPersonsTileAndOnesOwnIsSaid() {
        val s = call(members = listOf(CallMember("anna", connected = true, hand = true), CallMember("ben", connected = true)), hand = true)
        compose.setContent {
            FamilyChatTheme { GroupCallLayout(s, "Family", names, pictures = emptyMap(), myPicture = null, egl = null, front = true, reconnecting = false) { Text("the buttons") } }
        }
        compose.onNodeWithContentDescription("Anna raised a hand").assertIsDisplayed()
        compose.onNodeWithContentDescription("Ben raised a hand").assertDoesNotExist()
        compose.onNodeWithText("Your hand is raised").assertIsDisplayed()
    }

    @Test fun anEmojiSentIntoTheCallShowsWithWhoSentItAndGoesAway() {
        val flow = MutableSharedFlow<CallReaction>(extraBufferCapacity = 8)
        compose.mainClock.autoAdvance = false
        compose.setContent { FamilyChatTheme { ReactionsOverlay(flow, "call-1", nameOf = { names[it] ?: "You" }) } }
        compose.mainClock.advanceTimeBy(100)
        flow.tryEmit(CallReaction("another-call", "ben", "💩", 1))
        flow.tryEmit(CallReaction("call-1", "anna", "🎉", 1))
        compose.mainClock.advanceTimeBy(300)
        compose.onNodeWithText("🎉").assertExists()
        compose.onNodeWithText("Anna").assertExists()
        compose.onNodeWithText("💩").assertDoesNotExist()
        compose.mainClock.advanceTimeBy(5000)
        compose.onNodeWithText("🎉").assertDoesNotExist()
    }

    // ---- who rings

    @Test fun callingAGroupLetsOneChooseWhoRings() {
        var ring: Set<String>? = setOf("not asked")
        compose.setContent {
            FamilyChatTheme { StartGroupCallDialog("Family", video = false, members = listOf("anna" to "Anna", "ben" to "Ben"), onDismiss = {}, onStart = { ring = it }) }
        }
        compose.onNodeWithText("Anna").assertIsDisplayed()
        compose.onNodeWithTag("ring-ben").performClick()
        compose.onNodeWithText("Call").performClick()
        compose.waitForIdle()
        assertEquals(setOf("anna"), ring)
    }

    @Test fun withEveryoneTickedEveryoneRingsAndWithNobodyTickedThereIsNoCall() {
        var ring: Set<String>? = setOf("not asked")
        compose.setContent {
            FamilyChatTheme { StartGroupCallDialog("Family", video = true, members = listOf("anna" to "Anna", "ben" to "Ben"), onDismiss = {}, onStart = { ring = it }) }
        }
        compose.onNodeWithTag("ring-anna").performClick()
        compose.onNodeWithTag("ring-ben").performClick()
        compose.onNodeWithText("Call").assertIsNotEnabled()
        compose.onNodeWithTag("ring-anna").performClick()
        compose.onNodeWithTag("ring-ben").performClick()
        compose.onNodeWithText("Call").assertIsEnabled().performClick()
        compose.waitForIdle()
        assertNull(ring, "everyone: nobody is singled out")
    }

    @Test fun whoWasUntickedStaysUntickedWhenTheListChangesUnderTheDialog() {
        var ring: Set<String>? = setOf("not asked")
        val members = mutableStateOf(listOf("anna" to "Anna", "ben" to "Someone"))
        compose.setContent {
            FamilyChatTheme { StartGroupCallDialog("Family", video = false, members = members.value, onDismiss = {}, onStart = { ring = it }) }
        }
        compose.onNodeWithTag("ring-ben").performClick()
        // Ben's name arrives, and Cleo joins the group, while the dialog is open.
        members.value = listOf("anna" to "Anna", "ben" to "Ben", "cleo" to "Cleo")
        compose.waitForIdle()
        compose.onNodeWithText("Call").performClick()
        compose.waitForIdle()
        assertEquals(setOf("anna", "cleo"), ring)
    }

    // ---- the small window

    @Test fun aCallWithAPictureCanShrinkToAWindowAndOthersCannot() {
        assertTrue(pipEligible(call(group = false, camera = true)))
        assertTrue(pipEligible(call(group = false, peerCamera = true)))
        assertTrue(pipEligible(call(CallPhase.CALLING, group = false, camera = true)), "one's own picture, while it rings there")
        assertTrue(pipEligible(call(members = listOf(CallMember("anna", connected = true, camera = true)))))
        assertFalse(pipEligible(call(group = false)), "nothing to see in a voice call")
        assertFalse(pipEligible(call(members = listOf(CallMember("anna", connected = true)))))
        assertFalse(pipEligible(call(CallPhase.RINGING_HERE, group = false, camera = true, peerCamera = true)), "a ringing call needs its buttons")
        assertFalse(pipEligible(call(CallPhase.ENDED, group = false, camera = true)))
        assertFalse(pipEligible(null))
    }

    // ---- where the sound goes

    @Test fun theSoundGoesToAHeadsetWhenThereIsOneAndToTheSpeakerForAVideoCall() {
        val plain = audioRoutes(listOf(Triple(1, AudioDeviceInfo.TYPE_BUILTIN_EARPIECE, ""), Triple(2, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, "")))
        assertEquals(listOf(RouteKind.EARPIECE, RouteKind.SPEAKER), plain.map { it.kind })
        assertEquals(RouteKind.EARPIECE, defaultRoute(plain, loud = false)?.kind)
        assertEquals(RouteKind.SPEAKER, defaultRoute(plain, loud = true)?.kind, "nobody holds a video call to the ear")

        val all = audioRoutes(listOf(Triple(1, AudioDeviceInfo.TYPE_BUILTIN_EARPIECE, ""), Triple(2, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, ""),
            Triple(3, AudioDeviceInfo.TYPE_WIRED_HEADSET, "h"), Triple(4, AudioDeviceInfo.TYPE_BLUETOOTH_SCO, "Car"), Triple(5, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, "Car"),
            Triple(6, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, "h")))
        assertEquals(listOf(RouteKind.EARPIECE, RouteKind.SPEAKER, RouteKind.WIRED, RouteKind.BLUETOOTH), all.map { it.kind }, "each way once; music-only Bluetooth is no way to talk")
        assertEquals("Car", all.last().name)
        assertEquals(RouteKind.BLUETOOTH, defaultRoute(all, loud = false)?.kind)
        assertEquals(RouteKind.WIRED, defaultRoute(all.dropLast(1), loud = false)?.kind)
        assertEquals(RouteKind.BLUETOOTH, defaultRoute(all, loud = true)?.kind, "… but a headset keeps the sound")
        assertEquals(RouteKind.SPEAKER, defaultRoute(all.filter { it.kind == RouteKind.SPEAKER }, loud = false)?.kind, "a tablet has no earpiece")
        assertNull(defaultRoute(emptyList(), loud = true))
    }

    @Test fun withAHeadsetTheSoundButtonOffersTheChoice() {
        val routes = listOf(AudioRoute(RouteKind.EARPIECE, 1), AudioRoute(RouteKind.SPEAKER, 2), AudioRoute(RouteKind.BLUETOOTH, 4, "Car"))
        var picked: AudioRoute? = null
        compose.setContent { FamilyChatTheme { AudioRouteDialog(routes, current = routes[2], onPick = { picked = it }, onDismiss = {}) } }
        compose.onNodeWithText("Phone").assertIsDisplayed()
        compose.onNodeWithText("Car").assertIsDisplayed()
        compose.onNodeWithText("Speaker").performClick()
        compose.waitForIdle()
        assertEquals(routes[1], picked)
    }
}
