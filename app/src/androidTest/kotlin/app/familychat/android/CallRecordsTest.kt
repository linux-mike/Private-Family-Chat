package app.familychat.android

import app.familychat.android.data.RoomMessageStore
import app.familychat.android.ui.calls.callDetail
import app.familychat.android.ui.calls.callPreview
import app.familychat.android.ui.calls.callTitle
import app.familychat.core.call.CallOutcome
import app.familychat.core.call.CallRecord
import app.familychat.core.msg.ChatMessage
import app.familychat.core.msg.MsgKind
import app.familychat.core.msg.MsgStatus
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Calls as they are kept: the line in the chat, the line under the chat's name, and the list of all calls. */
class CallRecordsTest {
    private val t = TestDb()
    private val db = t.open()
    private val store = RoomMessageStore(db)

    @After fun tearDown() { db.close(); t.delete() }

    private fun call(id: String, peer: String, outgoing: Boolean, r: CallRecord, at: Long) =
        ChatMessage(id, peer, outgoing, r.encode(), at, null, if (outgoing) MsgStatus.SENT else MsgStatus.RECEIVED_READ, MsgKind.CALL)

    @Test fun aMissedCallSaysSoAndOthersSayWhatBecameOfThem() {
        val c = ctx()
        assertEquals("Missed voice call", callTitle(c, CallRecord(false, CallOutcome.MISSED), outgoing = false))
        assertEquals("Missed video call", callTitle(c, CallRecord(true, CallOutcome.MISSED), outgoing = false))
        assertEquals("Voice call", callTitle(c, CallRecord(false, CallOutcome.ANSWERED, 75), outgoing = false))
        assertEquals("Video call", callTitle(c, CallRecord(true, CallOutcome.NO_ANSWER), outgoing = true))

        assertEquals("1:15", callDetail(c, CallRecord(false, CallOutcome.ANSWERED, 75), outgoing = true))
        assertEquals("1:02:03", callDetail(c, CallRecord(false, CallOutcome.ANSWERED, 3723), outgoing = true))
        assertEquals("No answer", callDetail(c, CallRecord(false, CallOutcome.NO_ANSWER), outgoing = true))
        assertEquals("Declined", callDetail(c, CallRecord(false, CallOutcome.DECLINED), outgoing = true))
        assertEquals("On another call", callDetail(c, CallRecord(false, CallOutcome.BUSY), outgoing = true))
        assertEquals("Cancelled", callDetail(c, CallRecord(false, CallOutcome.CANCELLED), outgoing = true))
        assertEquals("Couldn't connect", callDetail(c, CallRecord(false, CallOutcome.FAILED), outgoing = true))
        assertEquals("Tap to call back", callDetail(c, CallRecord(false, CallOutcome.MISSED), outgoing = false))
    }

    @Test fun theLineUnderAChatsNameNamesTheCall() {
        val c = ctx()
        assertTrue(callPreview(c, call("a", "bob", false, CallRecord(false, CallOutcome.MISSED), 1)).endsWith("Missed voice call"))
        assertTrue(callPreview(c, call("b", "bob", true, CallRecord(true, CallOutcome.ANSWERED, 61), 1)).endsWith("Video call (1:01)"))
        // something that cannot be read (written by a later version) still gives a line, not a crash
        assertEquals("Voice call", callPreview(c, ChatMessage("c", "bob", false, "??", 1, null, MsgStatus.RECEIVED_READ, MsgKind.CALL)))
    }

    @Test fun theCallsListHoldsOnlyCallsOfAllChatsNewestFirst() = runBlocking {
        store.insert(ChatMessage("t1", "bob", false, "hello", 10, null, MsgStatus.RECEIVED, MsgKind.TEXT))
        store.insert(call("c1", "bob", true, CallRecord(false, CallOutcome.NO_ANSWER), 20))
        store.insert(call("c2", "carol", false, CallRecord(true, CallOutcome.MISSED), 30))
        store.insert(call("c3", "bob", false, CallRecord(false, CallOutcome.ANSWERED, 12), 40))
        val calls = store.calls().first()
        assertEquals(listOf("c3", "c2", "c1"), calls.map { it.id })
        assertEquals(listOf("bob", "carol", "bob"), calls.map { it.peerUserId })
        assertEquals(CallRecord(true, CallOutcome.MISSED), CallRecord.parse(calls[1].body))
        // and a call is not counted as an unread message of its chat's text
        assertEquals(listOf("hello"), store.messages("bob").first().filter { it.kind == MsgKind.TEXT }.map { it.body })
    }
}
