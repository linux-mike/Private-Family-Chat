package app.familychat.android

import androidx.compose.material3.Text
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.familychat.android.call.GroupCallBanner
import app.familychat.android.call.GroupCallBar
import app.familychat.android.call.GroupCallLayout
import app.familychat.android.call.StartGroupCallDialog
import app.familychat.android.call.groupCallBar
import app.familychat.android.call.inCallNames
import app.familychat.android.ui.calls.callTitle
import app.familychat.core.call.CallOutcome
import app.familychat.core.call.CallRecord
import app.familychat.android.call.tileColumns
import app.familychat.android.ui.theme.FamilyChatTheme
import app.familychat.core.call.CallEnd
import app.familychat.core.call.CallMember
import app.familychat.core.call.CallPhase
import app.familychat.core.call.CallState
import app.familychat.core.call.GroupCallInfo
import org.junit.Rule
import org.junit.Test
import kotlin.test.assertEquals

/** A group's call on screen: who is in it, what the group's chat offers while it runs, and asking before everyone rings. */
class GroupCallScreenTest {
    @get:Rule val compose = createComposeRule()
    private val names = mapOf("anna" to "Anna", "ben" to "Ben", "cleo" to "Cleo")
    private fun call(phase: CallPhase, members: List<CallMember> = emptyList(), outgoing: Boolean = false, end: CallEnd? = null, video: Boolean = false) =
        CallState("call-1", "anna", outgoing, video, phase, camera = false, startedAt = 1000, connectedAt = if (phase == CallPhase.ACTIVE) 2000 else null,
            end = end, groupId = "g1", members = members)

    private fun show(s: CallState) = compose.setContent {
        FamilyChatTheme { GroupCallLayout(s, "Family", names, pictures = emptyMap(), myPicture = null, egl = null, front = true, reconnecting = false) { Text("the buttons") } }
    }

    @Test fun everyoneInTheCallIsShownByNameAndWhoIsStillConnectingSaysSo() {
        show(call(CallPhase.ACTIVE, listOf(CallMember("anna", connected = true), CallMember("ben", connected = false))))
        compose.onNodeWithText("Family").assertIsDisplayed()
        compose.onNodeWithText("Anna").assertIsDisplayed()
        compose.onNodeWithText("Ben").assertIsDisplayed()
        compose.onAllNodesWithText("Connecting…").assertCountEquals(1)   // Ben's tile, not the whole call
        compose.onNodeWithText("the buttons").assertIsDisplayed()
    }

    @Test fun theOneWhoStartedItSeesThatTheGroupIsRinging() {
        show(call(CallPhase.CALLING, outgoing = true))
        compose.onNodeWithText("Family").assertIsDisplayed()
        compose.onNodeWithText("Calling…").assertIsDisplayed()
    }

    @Test fun aRingingGroupCallSaysWhoIsCallingWhichGroup() {
        show(call(CallPhase.RINGING_HERE))
        compose.onNodeWithText("Family").assertIsDisplayed()
        compose.onNodeWithText("Anna · Group voice call").assertIsDisplayed()
    }

    @Test fun aCallThatIsFullSaysSo() {
        show(call(CallPhase.ENDED, end = CallEnd.BUSY))
        compose.onNodeWithText("This call is full").assertIsDisplayed()
    }

    @Test fun theGridHasOneColumnForTwoAndTwoColumnsForMore() {
        assertEquals(listOf(1, 1, 2, 2, 2, 2, 2), (1..7).map { tileColumns(it) })
    }

    @Test fun theChatOffersToJoinARunningCallAndTheWayBackToOnesOwn() {
        val running = GroupCallInfo("call-1", "g1", video = false, startedBy = "anna", members = setOf("anna", "ben"), at = 1000)
        assertEquals(GroupCallBar.NONE, groupCallBar(null, "me", null))
        assertEquals(GroupCallBar.JOIN, groupCallBar(running, "me", null))
        assertEquals(GroupCallBar.JOIN, groupCallBar(running, "me", call(CallPhase.ENDED, end = CallEnd.DECLINED)), "declined: it can still be joined")
        assertEquals(GroupCallBar.RETURN, groupCallBar(running.copy(members = running.members + "me"), "me", call(CallPhase.ACTIVE)))
        assertEquals(GroupCallBar.RETURN, groupCallBar(running.copy(members = setOf("me")), "me", call(CallPhase.CALLING, outgoing = true)), "one's own call that still rings")
        assertEquals(GroupCallBar.NONE, groupCallBar(running.copy(members = setOf("me")), "me", null), "nobody else is in it")
        assertEquals(GroupCallBar.NONE, groupCallBar(running, "me", call(CallPhase.RINGING_HERE)), "it rings: the call screen is up")
    }

    @Test fun theJoinBarJoins() {
        var joined = 0
        compose.setContent { FamilyChatTheme { GroupCallBanner(GroupCallBar.JOIN, video = true, people = listOf("Anna", "Ben"), onJoin = { joined++ }, onOpen = {}) } }
        compose.onNodeWithText("Video call · Anna, Ben").assertIsDisplayed()
        compose.onNodeWithText("Join").performClick()
        compose.waitForIdle()
        assertEquals(1, joined)
    }

    @Test fun theJoinBarNamesWhoIsInTheCallAndCountsTheRest() {
        assertEquals("Anna", inCallNames(listOf("Anna")))
        assertEquals("Anna, Ben, Cleo", inCallNames(listOf("Anna", "Ben", "Cleo")))
        assertEquals("Anna, Ben, Cleo +2", inCallNames(listOf("Anna", "Ben", "Cleo", "Dora", "Emil")))
        assertEquals("", inCallNames(emptyList()))
    }

    @Test fun aCallInAGroupIsCalledAGroupCallInItsChat() {
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        fun title(video: Boolean, outcome: CallOutcome, outgoing: Boolean, group: Boolean) = callTitle(context, CallRecord(video, outcome), outgoing, group)
        assertEquals("Group voice call", title(false, CallOutcome.ANSWERED, outgoing = true, group = true))
        assertEquals("Group video call", title(true, CallOutcome.NO_ANSWER, outgoing = true, group = true))
        assertEquals("Missed group voice call", title(false, CallOutcome.MISSED, outgoing = false, group = true))
        assertEquals("Missed group video call", title(true, CallOutcome.MISSED, outgoing = false, group = true))
        assertEquals("Voice call", title(false, CallOutcome.ANSWERED, outgoing = true, group = false))
    }

    @Test fun callingAGroupAsksFirstBecauseEveryoneRings() {
        var started = 0; var dismissed = 0
        compose.setContent { FamilyChatTheme { StartGroupCallDialog("Family", video = false, onDismiss = { dismissed++ }, onStart = { started++ }) } }
        compose.onNodeWithText("Start a voice call with “Family”? Everyone in the group will ring.").assertIsDisplayed()
        compose.onNodeWithText("Call").performClick()
        compose.waitForIdle()
        assertEquals(1, started)
        assertEquals(0, dismissed)
    }
}
