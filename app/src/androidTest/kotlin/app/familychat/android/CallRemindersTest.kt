package app.familychat.android

import app.familychat.android.sync.PlannedCall
import app.familychat.android.sync.REMINDER_LATE_MS
import app.familychat.android.sync.dueCalls
import app.familychat.android.sync.nextCallAt
import app.familychat.android.sync.plannedCalls
import app.familychat.protocol.CallLink
import app.familychat.protocol.Content
import app.familychat.protocol.Event
import app.familychat.protocol.Share
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Calls set for a time: which of them this phone reminds of, and when. */
class CallRemindersTest {
    private val link = CallLink("3f2a9c1e-5b7d-4e8a-9f01-23456789abcd", video = true)
    private val T = 1_800_000_000_000
    private fun event(id: String, at: Long, call: Boolean = true, cancelled: Boolean = false, outgoing: Boolean = false, answers: Map<String, String> = emptyMap()) =
        msg(id, outgoing = outgoing).copy(share = Share(event = Event("Event $id", startsAt = at, cancelled = cancelled, call = if (call) link.code() else "")), answers = answers)

    @Test fun onlyEventsWithACallThatStillStandAndWereNotTurnedDownArePlannedCalls() {
        val planned = plannedCalls(listOf(
            event("late", T + 9000),
            event("mine", T + 1000, outgoing = true),
            event("no-call", T + 2000, call = false),
            event("off", T + 3000, cancelled = true),
            event("declined", T + 4000, answers = mapOf("me-id" to Content.Change.NOT_GOING)),
            event("going", T + 5000, answers = mapOf("me-id" to Content.Change.GOING, "bob-id" to Content.Change.NOT_GOING)),
            msg("words"),
        ), "me-id")
        assertEquals(listOf("mine", "going", "late"), planned.map { it.messageId })
        assertEquals(PlannedCall(planned[0].chat, "mine", "Event mine", T + 1000, link), planned[0])
        assertEquals(msg("x").peerUserId, planned[0].chat)
    }

    @Test fun aCallIsRemindedOfOnceWhenItBeginsAndNotLongAfterwards() {
        val planned = plannedCalls(listOf(event("a", T), event("b", T + 60_000), event("c", T + 3_600_000)), "me-id")
        assertEquals(emptyList(), dueCalls(planned, remindedUpTo = 0, now = T - 1))
        assertEquals(listOf("a"), dueCalls(planned, remindedUpTo = 0, now = T).map { it.messageId })
        assertEquals(emptyList(), dueCalls(planned, remindedUpTo = T, now = T + 59_999), "not a second time")
        assertEquals(listOf("b"), dueCalls(planned, remindedUpTo = T, now = T + 61_000).map { it.messageId })
        assertEquals(listOf("a", "b"), dueCalls(planned, remindedUpTo = 0, now = T + 61_000).map { it.messageId }, "both began while the phone slept")
        assertEquals(listOf("b"), dueCalls(planned, remindedUpTo = 0, now = T + REMINDER_LATE_MS + 1).map { it.messageId }, "the first began too long ago")
        assertEquals(emptyList(), dueCalls(planned, remindedUpTo = 0, now = T + 60_000 + REMINDER_LATE_MS + 1))
    }

    private class Fixture(list: List<PlannedCall>, var now: Long, var upTo: Long = 0) {
        val planned = kotlinx.coroutines.flow.MutableStateFlow(list)
        val reminded = java.util.concurrent.CopyOnWriteArrayList<String>()
        val alarms = java.util.concurrent.CopyOnWriteArrayList<Long?>()
        val reminders = app.familychat.android.sync.CallReminders(planned, { now }, { upTo }, { upTo = it }) { reminded += it.messageId }
        /** Runs it until it waits for the next call (or has none to wait for), then stops it. */
        fun runOnce() = kotlinx.coroutines.runBlocking {
            val waiting = kotlinx.coroutines.CompletableDeferred<Unit>()
            val job = launch(kotlinx.coroutines.Dispatchers.Default) {
                reminders.run(onNext = { alarms += it; if (it == null) waiting.complete(Unit) }, sleep = { waiting.complete(Unit); kotlinx.coroutines.awaitCancellation() })
            }
            kotlinx.coroutines.withTimeout(5000) { waiting.await() }
            job.cancel(); job.join()
        }
    }

    @Test fun aCallIsAnnouncedOnceHoweverOftenThePhoneLooks() {
        val f = Fixture(plannedCalls(listOf(event("a", T), event("b", T + 60_000)), "me-id"), now = T)
        f.runOnce()
        assertEquals(listOf("a"), f.reminded.toList())
        assertEquals(listOf<Long?>(T + 60_000), f.alarms.toList(), "the alarm is set for the next one")
        assertEquals(0, f.reminders.remindDue())
        f.runOnce()   // the app was restarted
        assertEquals(listOf("a"), f.reminded.toList())
        f.now = T + 60_500
        assertEquals(1, f.reminders.remindDue())   // the alarm went off
        assertEquals(listOf("a", "b"), f.reminded.toList())
    }

    @Test fun anAlarmThatGoesOffBeforeTheListIsReadLosesNoCall() {
        val f = Fixture(plannedCalls(listOf(event("a", T)), "me-id"), now = T + 1000)
        assertEquals(0, f.reminders.remindDue())   // the app was only just started by the alarm
        f.runOnce()
        assertEquals(listOf("a"), f.reminded.toList())
        assertEquals(listOf<Long?>(null), f.alarms.toList())
    }

    @Test fun anAlarmThatStartedTheAppWaitsUntilTheListIsReadSoThatTheCallIsAnnouncedWhileThePhoneIsAwake() = kotlinx.coroutines.runBlocking {
        val f = Fixture(plannedCalls(listOf(event("a", T)), "me-id"), now = T + 1000)
        val woken = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).async { f.reminders.remindDueWhenRead() }
        assertNull(kotlinx.coroutines.withTimeoutOrNull(300) { woken.await() }, "it does not go back to sleep before the list is read")
        f.runOnce()
        kotlinx.coroutines.withTimeout(5000) { woken.await() }
        assertEquals(listOf("a"), f.reminded.toList())
    }

    @Test fun theNextCallIsTheOneTheAlarmIsSetFor() {
        val planned = plannedCalls(listOf(event("a", T), event("b", T + 60_000)), "me-id")
        assertEquals(T, nextCallAt(planned, T - 5))
        assertEquals(T + 60_000, nextCallAt(planned, T))
        assertNull(nextCallAt(planned, T + 60_000))
        assertNull(nextCallAt(emptyList(), T))
    }
}
