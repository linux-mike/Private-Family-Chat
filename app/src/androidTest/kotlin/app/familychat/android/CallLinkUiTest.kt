package app.familychat.android

import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import app.familychat.android.call.GroupCallLayout
import app.familychat.android.ui.calls.CallLinkContent
import app.familychat.android.ui.calls.JoinCallLinkDialog
import app.familychat.android.ui.calls.callTitle
import app.familychat.android.ui.theme.FamilyChatTheme
import app.familychat.core.call.CallOutcome
import app.familychat.core.call.CallPhase
import app.familychat.core.call.CallRecord
import app.familychat.core.call.CallState
import app.familychat.protocol.CallLink
import org.junit.Rule
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Call links on screen: making one to pass on, being asked before going into one, and waiting in one. */
class CallLinkUiTest {
    @get:Rule val compose = createComposeRule()
    private val app get() = ApplicationProvider.getApplicationContext<FamilyChatApp>()
    private val link = CallLink("3f2a9c1e-5b7d-4e8a-9f01-23456789abcd", video = true)

    @Test fun whoeverFollowsALinkIsAskedFirstAndToldWhoIsThere() {
        var joined = 0; var dismissed = 0
        compose.setContent { FamilyChatTheme { JoinCallLinkDialog(link, listOf("Anna", "Ben"), onJoin = { joined++ }, onDismiss = { dismissed++ }) } }
        compose.onNodeWithText("Join video call?").assertIsDisplayed()
        compose.onNodeWithText("In the call now: Anna, Ben", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Nobody is rung", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Join").performClick()
        assertEquals(1, joined); assertEquals(0, dismissed)
        compose.onNodeWithText("Cancel").performClick()
        assertEquals(1, dismissed)
    }

    @Test fun anEmptyCallSaysThatOneWaitsThereForTheOthers() {
        compose.setContent { FamilyChatTheme { JoinCallLinkDialog(link.copy(video = false), emptyList(), onJoin = { }, onDismiss = { }) } }
        compose.onNodeWithText("Join voice call?").assertIsDisplayed()
        compose.onNodeWithText("Nobody is in the call yet", substring = true).assertIsDisplayed()
    }

    @Test fun whileItIsNotKnownWhoIsThereNothingIsClaimed() {
        compose.setContent { FamilyChatTheme { JoinCallLinkDialog(link, null, onJoin = { }, onDismiss = { }) } }
        compose.onNodeWithText("Join video call?").assertIsDisplayed()
        assertTrue(compose.onAllNodes(androidx.compose.ui.test.hasText("In the call now", substring = true)).fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodes(androidx.compose.ui.test.hasText("Nobody is in the call yet", substring = true)).fetchSemanticsNodes().isEmpty())
    }

    @Test fun aNewLinkIsShownWithItsKindAndCanBeCopiedSharedAndEntered() {
        var video by mutableStateOf(true)
        var copied = 0; var shared = 0; var joined = 0
        compose.setContent {
            FamilyChatTheme {
                CallLinkContent(video, link.copy(video = video).link("https://chat.example.org"), onVideo = { video = it },
                    onCopy = { copied++ }, onShare = { shared++ }, onJoin = { joined++ })
            }
        }
        compose.onNodeWithTag("call-link-text").assertIsDisplayed()
        compose.onNodeWithText("https://chat.example.org/c/#3f2a9c1e5b7d4e8a9f0123456789abcdv").assertIsDisplayed()
        compose.onNodeWithTag("call-link-video").assertIsSelected()
        compose.onNodeWithTag("call-link-voice").assertIsNotSelected()
        compose.onNodeWithTag("call-link-voice").performClick()
        compose.onNodeWithText("https://chat.example.org/c/#3f2a9c1e5b7d4e8a9f0123456789abcda").assertIsDisplayed()
        compose.onNodeWithTag("call-link-voice").assertIsSelected()
        compose.onNodeWithText("Copy link").performClick()
        compose.onNodeWithText("Share link").performClick()
        compose.onNodeWithText("Join call").performClick()
        assertEquals(listOf(1, 1, 1), listOf(copied, shared, joined))
        compose.onNodeWithText("Anyone on this server who has the link", substring = true).assertIsDisplayed()
    }

    @Test fun aloneInTheCallOfALinkOneWaitsForTheOthers() {
        val s = CallState("call-1", "me", outgoing = true, video = false, phase = CallPhase.CALLING, camera = false, startedAt = 1000,
            groupId = link.roomId, room = true)
        compose.setContent {
            FamilyChatTheme { GroupCallLayout(s, "Call link", emptyMap(), pictures = emptyMap(), myPicture = null, egl = null, front = true, reconnecting = false) { Text("the buttons") } }
        }
        compose.onNodeWithText("Call link").assertIsDisplayed()
        compose.onNodeWithText("Waiting for the others…").assertIsDisplayed()
        assertTrue(compose.onAllNodes(androidx.compose.ui.test.hasText("Calling…")).fetchSemanticsNodes().isEmpty(), "nobody is being called")
    }

    @Test fun theLineOfACallByLinkSaysSo() {
        assertEquals("Voice call by link", callTitle(app, CallRecord(false, CallOutcome.ANSWERED, 65, link = true), outgoing = true, group = true))
        assertEquals("Video call by link", callTitle(app, CallRecord(true, CallOutcome.CANCELLED, link = true), outgoing = true, group = true))
    }

    @Test fun onlyACallLinkOfThisServerIsTakenAsOne() {
        val c = app.container
        c.dropCallLink()
        assertFalse(c.offerCallLink("https://elsewhere.example.org/c/#${link.code()}"))
        assertFalse(c.offerCallLink("hello"))
        assertNull(c.callLink.value)
        assertTrue(c.offerCallLink("familychat://call/${link.code()}"))
        assertEquals(link, c.callLink.value)
        assertTrue(c.offerCallLink(link.copy(video = false).link(BuildConfig.SERVER_URL)))
        assertEquals(link.copy(video = false), c.callLink.value)
        c.dropCallLink()
        assertNull(c.callLink.value)
    }
}
