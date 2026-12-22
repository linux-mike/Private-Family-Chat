package app.familychat.android

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import app.familychat.android.data.ScheduledMessage
import app.familychat.android.ui.chat.ScheduleDialog
import app.familychat.android.ui.chat.ScheduledBar
import app.familychat.android.ui.chat.ScheduledListDialog
import app.familychat.android.ui.chat.SendButton
import app.familychat.android.ui.chat.scheduleText
import app.familychat.android.ui.theme.FamilyChatTheme
import org.junit.Rule
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Setting a message for later: the held send button, the question "when", and the list of what waits. */
class ScheduleUiTest {
    @get:Rule val compose = createComposeRule()
    private val morning = ZonedDateTime.of(2026, 12, 22, 10, 15, 0, 0, ZoneId.systemDefault())
    private fun ms(t: ZonedDateTime) = t.toInstant().toEpochMilli()

    @Test fun aTapOnSendSendsAndHoldingItOffersToSendLater() {
        var sent = 0; var later = 0
        compose.setContent { FamilyChatTheme { SendButton(onSend = { sent++ }, onLater = { later++ }) } }
        compose.onNodeWithContentDescription("Send").performClick()
        compose.waitForIdle()
        assertEquals(1 to 0, sent to later)
        compose.onNodeWithContentDescription("Send").performTouchInput { longClick() }
        compose.waitForIdle()
        assertEquals(1 to 1, sent to later)   // the lift after holding is not a tap on "send"
        compose.onNodeWithContentDescription("Send").performClick()
        compose.waitForIdle()
        assertEquals(2 to 1, sent to later)
    }

    @Test fun whereSendingLaterMakesNoSenseHoldingSendsLikeATap() {
        var sent = 0
        compose.setContent { FamilyChatTheme { SendButton(onSend = { sent++ }, onLater = null) } }
        compose.onNodeWithContentDescription("Send").performTouchInput { longClick() }
        compose.waitForIdle()
        assertEquals(1, sent)
    }

    @Test fun theQuickTimesAreOfferedAndATapPicksOne() {
        val picked = ArrayList<Long>()
        compose.setContent { FamilyChatTheme { ScheduleDialog(onDismiss = {}, now = { morning }) { picked += it } } }
        compose.onNodeWithText("Send later").assertIsDisplayed()
        compose.onNodeWithText("In one hour").assertIsDisplayed()
        compose.onNodeWithText("This evening").assertIsDisplayed()
        compose.onNodeWithText("Pick date and time").assertIsDisplayed()
        compose.onNodeWithText("Tomorrow morning").performClick()
        assertEquals(listOf(ms(morning.plusDays(1).withHour(8).withMinute(0))), picked)
    }

    @Test fun aMomentTodayShowsItsTimeAndAnotherDayItsDateToo() {
        val today = scheduleText(ms(morning.withHour(20).withMinute(0)), morning)
        val tomorrow = scheduleText(ms(morning.plusDays(1).withHour(8).withMinute(0)), morning)
        assertTrue(today.length < tomorrow.length, "$today / $tomorrow")
        assertTrue("23" in tomorrow, tomorrow)
    }

    @Test fun whatWaitsIsListedAndCanGoNowOrBeRemoved() {
        val waiting = listOf(ScheduledMessage("a", "bob-id", "*Happy* birthday", ms(ZonedDateTime.now().plusDays(2))),
            ScheduledMessage("b", "bob-id", "left the group", 5, failed = true))
        val now = ArrayList<String>(); val gone = ArrayList<String>()
        compose.setContent { FamilyChatTheme { ScheduledListDialog(waiting, onDismiss = {}, onSendNow = { now += it }, onMove = { _, _ -> }, onDelete = { gone += it }) } }
        compose.onNodeWithText("Scheduled messages").assertIsDisplayed()
        compose.onNodeWithText("Happy birthday").assertIsDisplayed()   // shown as it will look, without its marks
        compose.onNodeWithText("Could not be sent").assertIsDisplayed()
        compose.onAllNodes(androidx.compose.ui.test.hasText("Send now"))[0].performClick()
        compose.onAllNodes(androidx.compose.ui.test.hasText("Delete"))[1].performClick()
        assertEquals(listOf("a") to listOf("b"), now to gone)
    }

    @Test fun theBarAboveTheInputSaysHowManyWaitAndOpensTheList() {
        var opened = 0
        val waiting = listOf(ScheduledMessage("a", "bob-id", "one", ms(ZonedDateTime.now().plusDays(2))), ScheduledMessage("b", "bob-id", "two", ms(ZonedDateTime.now().plusDays(3))))
        compose.setContent { FamilyChatTheme { ScheduledBar(waiting) { opened++ } } }
        compose.onNodeWithText("2 scheduled messages").assertIsDisplayed().performClick()
        assertEquals(1, opened)
    }
}
